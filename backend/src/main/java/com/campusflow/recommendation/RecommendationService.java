package com.campusflow.recommendation;

import com.campusflow.common.BusinessException;
import com.campusflow.space.*;
import com.campusflow.status.StatusService;
import com.campusflow.review.*;
import com.campusflow.system.ConfigService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;

@Service
public class RecommendationService {
    private final SpaceService spaces;
    private final StatusService statuses;
    private final Clock clock;
    private final ReviewService reviews;
    private final ConfigService configs;
    public RecommendationService(SpaceService spaces, StatusService statuses, Clock clock,ReviewService reviews,ConfigService configs) {
        this.spaces = spaces; this.statuses = statuses; this.clock = clock;this.reviews=reviews;this.configs=configs;
    }
    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ) public Map<String,Object> list(SpaceQuery query) {
        if (query.latitude() == null || query.longitude() == null)
            throw new BusinessException(400,"LOCATION_REQUIRED","请提供真实 GCJ-02 起点坐标");
        double latitude = query.latitude();
        double longitude = query.longitude();
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude) || (query.maxDistance() != null && !Double.isFinite(query.maxDistance()))
            || (query.maxOccupancy() != null && !Double.isFinite(query.maxOccupancy())))
            throw new BusinessException(400,"INVALID_INPUT","查询参数必须为有限数值");
        var required = query.facilities() == null ? List.<String>of() : query.facilities();
        if (!Set.of("AC","SEAT","POWER","WIFI").containsAll(required)) throw new BusinessException(400,"INVALID_FACILITY","设施类型无效");
        Instant now = clock.instant();
        Instant start = query.startAt() == null ? now : query.startAt();
        int duration = query.durationMinutes() == null ? 0 : query.durationMinutes();
        boolean checkOpen = query.startAt() != null || duration > 0 || !Boolean.FALSE.equals(query.openOnly());
        List<SpaceCard> cards = new ArrayList<>();
        var candidates = new ArrayList<StudySpace>();
        for (var space : spaces.recommendationCandidates(query.name(), query.type())) {
            // MySQL 排序规则可能忽略大小写，保留原有精确匹配语义。
            if (!"GCJ02".equals(space.coordinateSystem)) continue;
            if (query.name() != null && !space.name.contains(query.name().trim())) continue;
            if (query.type() != null && !query.type().isEmpty() && !space.type.equals(query.type())) continue;
            if (!facilities(space).containsAll(required)) continue;
            if (checkOpen && !OpeningHours.covers(space, start, duration)) continue;
            if (distance(latitude, longitude, space.latitude, space.longitude) > (query.maxDistance() == null ? 3000 : query.maxDistance())) continue;
            candidates.add(space);
        }
        var config = configs.current();
        var snapshots = statuses.snapshots(candidates,now,config);
        var summaries = reviews.summaries(candidates.stream().map(space -> space.id).toList());
        for (var space : candidates) {
            var card = card(space, latitude, longitude, now,summaries.getOrDefault(space.id,ReviewSummary.empty()), snapshots.get(space.id),config);
            if (query.minQuiet() != null && (card.status().quietLevel() == null || card.status().quietLevel() < query.minQuiet())) continue;
            if (query.maxOccupancy() != null && (card.status().occupancyRate() == null || card.status().occupancyRate() > query.maxOccupancy())) continue;
            cards.add(card);
        }
        String sort = query.sort() == null ? "SCORE" : query.sort();
        Comparator<SpaceCard> order = switch (sort) {
            case "SCORE" -> Comparator.comparingDouble(SpaceCard::score).reversed().thenComparingDouble(SpaceCard::distanceMeters);
            case "DISTANCE" -> Comparator.comparingDouble(SpaceCard::distanceMeters);
            case "QUIET" -> Comparator.comparing(c -> c.status().typicalNoiseDb(), Comparator.nullsLast(Comparator.naturalOrder()));
            case "OCCUPANCY" -> Comparator.comparing(c -> c.status().occupancyRate(), Comparator.nullsLast(Comparator.naturalOrder()));
            case "FACILITY" -> Comparator.<SpaceCard>comparingInt(c -> facilities(c.space()).size()).reversed();
            default -> throw new BusinessException(400,"INVALID_SORT","排序方式无效");
        };
        cards.sort(order.thenComparingLong(c -> c.space().id));
        int page = query.page() == null ? 1 : query.page();
        int size = query.pageSize() == null ? 20 : query.pageSize();
        int from = (int)Math.min(cards.size(), (long)(page - 1) * size);
        var warnings = new ArrayList<String>();
        if (start.isAfter(now.plusSeconds(60))) warnings.add("人数和噪声反映当前状态，不代表预计到达时的状态");
        if (cards.isEmpty()) warnings.add("没有空间满足全部条件；可扩大距离、放宽安静或拥挤要求、取消部分设施。缺失实时数据不能证明满足实时条件。");
        return Map.of("items", cards.subList(from, Math.min(cards.size(), from + size)), "total", cards.size(),
            "page", page, "pageSize", size, "calculatedAt", now, "warnings", warnings,
            "rankingVersion", rankingVersion(cards));
    }
    // 对分页前的完整有序 ID 序列计算摘要。时间变化不影响版本，成员替换或换位会改变版本。
    private static String rankingVersion(List<SpaceCard> cards) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var buffer = ByteBuffer.allocate(Long.BYTES);
            for (var card : cards) {
                buffer.putLong(0, card.space().id);
                digest.update(buffer.array());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法生成空间排序版本", failure);
        }
    }

    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ) public SpaceCard detail(long id, double latitude, double longitude) {
        var space = spaces.get(id);
        if (!space.enabled) throw new BusinessException(409,"SPACE_DISABLED","空间已停用，暂不可查询或提交新评价");
        if (!"GCJ02".equals(space.coordinateSystem))
            throw new BusinessException(409,"COORDINATES_UNCONFIRMED","空间坐标尚未由管理员确认");
        var now = clock.instant();
        return card(space, latitude, longitude, now,reviews.summary(id),statuses.current(space,now),configs.current());
    }
    private SpaceCard card(StudySpace space, double latitude, double longitude, Instant now,ReviewSummary summary,
                           com.campusflow.status.SpaceStatus status, com.campusflow.system.RuntimeConfig config) {
        double distance = distance(latitude, longitude, space.latitude, space.longitude);
        double quiet = status.quietLevel() == null ? 0 : (status.quietLevel() - 1) / 4.0;
        double free = status.occupancyRate() == null ? 0 : 1 - status.occupancyRate();
        double score = (Math.max(0, 1 - distance / 3000) * config.distanceWeight() + quiet * config.quietWeight()
            + free * config.freeWeight() + facilities(space).size() / 4.0 * config.facilityWeight()) * 100;
        var reasons = new ArrayList<String>();
        reasons.add("直线距离 " + Math.round(distance) + " 米");
        reasons.add(status.quietLevel() == null ? "暂无近期噪声数据" : "安静等级 " + status.quietLevel() + "/5");
        reasons.add(status.occupancyRate() == null ? "暂无近期人数数据" : "拥挤率 " + Math.round(status.occupancyRate() * 100) + "%");
        if (facilities(space).contains("POWER")) reasons.add("具备插座");
        return new SpaceCard(space, status, distance, score, OpeningHours.covers(space, now, 0), reasons,summary);
    }
    static Set<String> facilities(StudySpace space) {
        return space.facilities.isBlank() ? Set.of() : new HashSet<>(Arrays.asList(space.facilities.split(",")));
    }
    public static double distance(double lat1, double lon1, double lat2, double lon2) {
        double lat = Math.toRadians(lat2 - lat1), lon = Math.toRadians(lon2 - lon1);
        double a = Math.pow(Math.sin(lat/2),2) + Math.cos(Math.toRadians(lat1))*Math.cos(Math.toRadians(lat2))*Math.pow(Math.sin(lon/2),2);
        return 6371000 * 2 * Math.asin(Math.sqrt(Math.min(1, a)));
    }
}
