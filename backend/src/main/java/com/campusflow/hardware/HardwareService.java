package com.campusflow.hardware;

import com.campusflow.common.BusinessException;
import com.campusflow.space.*;
import com.campusflow.status.*;
import com.campusflow.system.ConfigService;
import com.campusflow.system.RuntimeConfig;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import jakarta.validation.Validator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.util.*;
import static com.campusflow.hardware.HardwarePayload.*;

@Service
public class HardwareService {
    private final JdbcTemplate jdbc;
    private final HardwareBindings bindings;
    private final SpaceMapper spaces;
    private final Clock clock;
    private final Validator validator;
    private final ConfigService configs;
    private final HardwareDiscovery discovery;
    public HardwareService(JdbcTemplate jdbc, HardwareBindings bindings, SpaceMapper spaces, Clock clock, Validator validator, ConfigService configs,HardwareDiscovery discovery) {
        this.jdbc=jdbc; this.bindings=bindings; this.spaces=spaces; this.clock=clock; this.validator=validator; this.configs=configs;
        this.discovery=discovery;
    }
    private void validate(Object input, long timestamp) {
        if (!validator.validate(input).isEmpty()) throw new BusinessException(400,"INVALID_INPUT","设备数据格式不正确");
        // 允许离线历史补传，但不接收明显未来时间，以免长期占据最新记录位置。
        if (timestamp > clock.instant().getEpochSecond()+60) throw new BusinessException(400,"FUTURE_TIMESTAMP","设备时间超过服务器时间60秒");
    }
    private long lock(String device) {
        Long id=bindings.space(device);
        if(id==null) {
            // 只有通过完整载荷校验（MQTT 还须主题一致）的设备才进入发现列表。
            discovery.observe(device);
            throw new BusinessException(404,"DEVICE_NOT_BOUND","已发现设备，请在设备管理中选择并绑定学习空间");
        }
        var space=spaces.lock(id);
        if(space==null) throw new BusinessException(404,"SPACE_NOT_FOUND","绑定的空间不存在");
        bindings.requireEnabled(device,id);
        // 锁与空间维护共用；接收历史事实不受营业时间或当前启停状态影响。
        return id;
    }
    @Transactional public Receipt event(Event input) {
        if (!validator.validate(input).isEmpty()) throw new BusinessException(400,"INVALID_INPUT","签到签退数据格式不正确");
        validate(input,input.timestamp());
        var sequence=new BigDecimal(input.eventId());
        if(sequence.compareTo(new BigDecimal("18446744073709551615"))>0)
            throw new BusinessException(400,"INVALID_EVENT_ID","事件编号超过uint64范围");
        long space=lock(input.deviceId());
        var previous=jdbc.queryForList("SELECT * FROM hardware_record WHERE device_id=? AND event_id=?",input.deviceId(),input.eventId());
        if(!previous.isEmpty()) {
            var row=previous.getFirst();
            if(((Number)row.get("space_id")).longValue()!=space || !input.eventType().name().equals(row.get("event_type"))
                || ((Number)row.get("headcount")).longValue()!=input.headcount()
                || !time(row.get("sampled_at")).equals(Instant.ofEpochSecond(input.timestamp())))
                throw new BusinessException(409,"EVENT_CONFLICT","同一设备事件编号已对应其他内容");
            return new Receipt(((Number)row.get("id")).longValue(),space,input.deviceId(),true);
        }
        // 使用设备上报的绝对人数，不再加减一次；空人数签退和离线缺段因此不会导致负数。
        return insert(space,input.deviceId(),Kind.EVENT,input.eventId(),sequence,input.eventType().name(),input.timestamp(),input.headcount(),null,null);
    }
    @Transactional public Receipt telemetry(Telemetry input) {
        if (!validator.validate(input).isEmpty()) throw new BusinessException(400,"INVALID_INPUT","环境数据格式不正确");
        validate(input,input.timestamp());
        if(Boolean.TRUE.equals(input.soundValid()) != (input.decibel()!=null)
            || (input.decibel()!=null && !Double.isFinite(input.decibel())))
            throw new BusinessException(400,"INVALID_SOUND","声音有效时必须有分贝，无效时分贝必须为null");
        long space=lock(input.deviceId());
        return insert(space,input.deviceId(),Kind.TELEMETRY,null,null,null,input.timestamp(),input.headcount(),input.decibel(),input.soundValid());
    }
    private Receipt insert(long space,String device,Kind kind,String eventId,BigDecimal sequence,String eventType,long timestamp,long count,Double db,Boolean valid) {
        var key=new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement=connection.prepareStatement("INSERT INTO hardware_record(device_id,space_id,kind,event_id,event_sequence,event_type,headcount,decibel,sound_valid,sampled_at,received_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS);
            Object[] values={device,space,kind.name(),eventId,sequence,eventType,count,db,valid,LocalDateTime.ofInstant(Instant.ofEpochSecond(timestamp),ZoneOffset.UTC),LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC)};
            for(int i=0;i<values.length;i++) statement.setObject(i+1,values[i]);
            return statement;
        },key);
        return new Receipt(Objects.requireNonNull(key.getKey()).longValue(),space,device,false);
    }
    @Transactional public void reject(String topic,String payload,String code) {
        jdbc.update("INSERT INTO hardware_rejection(topic,payload,error_code,received_at) VALUES(?,?,?,?)",topic.substring(0,Math.min(topic.length(),200)),payload.substring(0,Math.min(payload.length(),8192)),code,LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC));
    }
    private static Instant time(Object value) {
        return (value instanceof LocalDateTime local ? local : ((Timestamp)value).toLocalDateTime()).toInstant(ZoneOffset.UTC);
    }
    public boolean bound(long space) { return bindings.containsSpace(space); }
    public record CapacityPeople(Long count,Instant sampledAt,String state) {}
    public CapacityPeople capacityPeople(StudySpace space) {
        // 停用设备的历史读数不能作为降低容量的依据，与实时状态保持一致。
        String device=bindings.device(space.id);
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT enabled FROM hardware_device WHERE device_id=?",Boolean.class,device)))
            return new CapacityPeople(null,null,"OFFLINE");
        var rows=jdbc.queryForList("SELECT headcount,sampled_at,people_valid FROM hardware_record WHERE space_id=? AND device_id=? ORDER BY sampled_at DESC,CASE WHEN kind='EVENT' THEN 1 ELSE 0 END DESC,event_sequence DESC,id DESC LIMIT 1",space.id,device);
        if(rows.isEmpty()) return new CapacityPeople(null,null,"MISSING");
        long count=((Number)rows.getFirst().get("headcount")).longValue();
        Instant sampledAt=time(rows.getFirst().get("sampled_at"));
        String state=StatusService.state(sampledAt,clock.instant(),configs.current().validitySeconds());
        if(count>space.capacity || !Boolean.TRUE.equals(rows.getFirst().get("people_valid"))) state="INVALID";
        // 原始读数保留供检查，但无效/过期人数不能冒充可用于降低容量的在场人数。
        return new CapacityPeople(count,sampledAt,state);
    }
    public long currentPeople(long space) {
        var counts=jdbc.queryForList("SELECT headcount FROM hardware_record WHERE space_id=? AND device_id=? ORDER BY sampled_at DESC,CASE WHEN kind='EVENT' THEN 1 ELSE 0 END DESC,event_sequence DESC,id DESC LIMIT 1",Long.class,space,bindings.device(space));
        return counts.isEmpty()?0:counts.getFirst();
    }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public SpaceStatus current(StudySpace space,Instant now,long run) {
        return snapshots(List.of(space), now, configs.current(), run).get(space.id);
    }

    // 一次取出候选空间的最新快照，再批量读取有效时间窗，避免每个空间往返数据库。
    public Map<Long, SpaceStatus> snapshots(List<StudySpace> spaces, Instant now, RuntimeConfig config, long run) {
        var result = new HashMap<Long, SpaceStatus>();
        if (spaces.isEmpty()) return result;
        var db = new NamedParameterJdbcTemplate(jdbc);
        var args = Map.of("ids", spaces.stream().map(s -> s.id).toList(),
            "start", LocalDateTime.ofInstant(now.minusSeconds(config.noiseWindowSeconds()), ZoneOffset.UTC),
            "end", LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        var devices = db.queryForList("""
            SELECT d.space_id,d.enabled,
              (SELECT MAX(received_at) FROM hardware_record WHERE space_id=d.space_id AND device_id=d.device_id) AS receipt,
              (SELECT id FROM hardware_record WHERE space_id=d.space_id AND device_id=d.device_id
               ORDER BY sampled_at DESC,CASE WHEN kind='EVENT' THEN 1 ELSE 0 END DESC,event_sequence DESC,id DESC LIMIT 1) AS people_id,
              (SELECT id FROM hardware_record WHERE space_id=d.space_id AND device_id=d.device_id AND kind='TELEMETRY'
               ORDER BY sampled_at DESC,id DESC LIMIT 1) AS noise_id
            FROM hardware_device d WHERE d.space_id IN (:ids)
            """, args);
        var ids = new HashSet<Long>();
        var bySpace = new HashMap<Long, StudySpace>();
        spaces.forEach(s -> bySpace.put(s.id,s));
        for (var d : devices) {
            for (String key : List.of("people_id","noise_id"))
                if (d.get(key) instanceof Number id) ids.add(id.longValue());
        }
        var records = new HashMap<Long,Map<String,Object>>();
        var windows = new HashMap<Long,List<Double>>();
        if (!ids.isEmpty()) {
            for (var row : db.queryForList("SELECT id,sampled_at,headcount,people_valid,sound_valid,noise_valid,decibel FROM hardware_record WHERE id IN (:ids)",Map.of("ids",ids)))
                records.put(((Number)row.get("id")).longValue(),row);
            db.query("""
                SELECT r.space_id,r.decibel FROM hardware_record r JOIN hardware_device d
                ON r.space_id=d.space_id AND r.device_id=d.device_id
                WHERE r.space_id IN (:ids) AND r.kind='TELEMETRY' AND r.sound_valid=TRUE AND r.noise_valid=TRUE
                  AND r.sampled_at BETWEEN :start AND :end ORDER BY r.space_id,r.decibel
                """,args,(org.springframework.jdbc.core.RowCallbackHandler) rs ->
                    windows.computeIfAbsent(rs.getLong(1), key -> new ArrayList<>()).add(rs.getDouble(2)));
        }
        for (var d : devices) {
            long id = ((Number)d.get("space_id")).longValue();
            var people = d.get("people_id") instanceof Number n ? records.get(n.longValue()) : null;
            var noise = d.get("noise_id") instanceof Number n ? records.get(n.longValue()) : null;
            result.put(id, status(bySpace.get(id), now, run, config, Boolean.TRUE.equals(d.get("enabled")),
                d.get("receipt")==null ? null : time(d.get("receipt")), people, noise, windows.getOrDefault(id,List.of())));
        }
        return result;
    }

    private SpaceStatus status(StudySpace space, Instant now, long run, RuntimeConfig config, boolean enabled,
                               Instant lastReceipt, Map<String,Object> peopleRow, Map<String,Object> noiseRow, List<Double> window) {
        String online=enabled && lastReceipt!=null && "VALID".equals(StatusService.state(lastReceipt,now,config.validitySeconds())) ? "ONLINE" : "OFFLINE";
        Instant peopleAt=peopleRow==null?null:time(peopleRow.get("sampled_at"));
        Instant noiseAt=noiseRow==null?null:time(noiseRow.get("sampled_at"));
        String peopleState=StatusService.state(peopleAt,now,config.validitySeconds());
        String noiseState=StatusService.state(noiseAt,now,config.validitySeconds());
        long count=peopleRow==null?0:((Number)peopleRow.get("headcount")).longValue();
        if(count>space.capacity || (peopleRow!=null && !Boolean.TRUE.equals(peopleRow.get("people_valid")))) peopleState="INVALID";
        if(noiseRow!=null && (!Boolean.TRUE.equals(noiseRow.get("sound_valid")) || !Boolean.TRUE.equals(noiseRow.get("noise_valid")))) noiseState="INVALID";
        if("OFFLINE".equals(online)) {
            noiseState="OFFLINE";
            if(!enabled) peopleState="OFFLINE";
        }
        Integer people="VALID".equals(peopleState)?(int)count:null;
        Double db="VALID".equals(noiseState)?((Number)noiseRow.get("decibel")).doubleValue():null;
        Double typical=null;
        if(db!=null) {
            if(!window.isEmpty()) typical=StatusService.median(window);
        }
        return new SpaceStatus(space.id,run,peopleRow==null?null:((Number)peopleRow.get("id")).longValue(),people,space.capacity,people==null?null:(double)people/space.capacity,db,typical,typical==null?null:StatusService.quietLevel(typical),peopleState,noiseState,online,peopleAt,noiseAt,now,config.validitySeconds(),"HARDWARE");
    }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> records(Long space,String device,Kind kind,int page,int size) {
        String where=" WHERE 1=1"; var params=new ArrayList<Object>();
        if(space!=null) { where+=" AND space_id=?";params.add(space); }
        if(device!=null) { where+=" AND device_id=?";params.add(device); }
        if(kind!=null) { where+=" AND kind=?";params.add(kind.name()); }
        long total=Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) FROM hardware_record"+where,Long.class,params.toArray()));
        params.add(size);params.add((long)(page-1)*size);
        var items=jdbc.query("SELECT * FROM hardware_record"+where+" ORDER BY id DESC LIMIT ? OFFSET ?",(rs,index)-> {
            var row=new LinkedHashMap<String,Object>();
            row.put("id",rs.getLong("id"));row.put("deviceId",rs.getString("device_id"));row.put("spaceId",rs.getLong("space_id"));
            row.put("kind",rs.getString("kind"));row.put("eventId",rs.getString("event_id"));row.put("eventType",rs.getString("event_type"));
            row.put("headcount",rs.getLong("headcount"));row.put("decibel",rs.getObject("decibel"));row.put("soundValid",rs.getObject("sound_valid"));
            row.put("sampledAt",rs.getObject("sampled_at",LocalDateTime.class).toInstant(ZoneOffset.UTC));row.put("receivedAt",rs.getObject("received_at",LocalDateTime.class).toInstant(ZoneOffset.UTC));return row;
        },params.toArray());
        return Map.of("items",items,"total",total,"page",page,"pageSize",size,"calculatedAt",clock.instant(),"warnings",List.of());
    }
}
