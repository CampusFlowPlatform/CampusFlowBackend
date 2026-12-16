package com.campusflow;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:real_only;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "spring.datasource.username=sa", "spring.datasource.password=", "campusflow.checkin.mqtt.enabled=false", "spring.flyway.locations=classpath:db/real-migration"})
@AutoConfigureMockMvc
class RealDatabaseIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired org.mybatis.spring.SqlSessionTemplate session;
    @Autowired com.campusflow.space.SpaceService spaces;
    @Autowired com.campusflow.recommendation.RecommendationService recommendations;

    @Test @org.springframework.transaction.annotation.Transactional
    void confirmedClassroomCanBeFoundFromCampusOrigin() {
        var room = spaces.all().getFirst();
        assertTrue(room.openDays.isEmpty());
        var input = new com.campusflow.space.SpaceInput(room.name,room.type,room.address,room.latitude,room.longitude,
            room.capacity,"08:00","22:00",java.util.List.of(1,2,3,4,5,6,7),true,java.util.List.of("SEAT"),
            "开放时间已核实",true,"GCJ02",room.version);
        var updated = spaces.save(room.id,input,"data_admin");
        assertEquals(2L,updated.version);
        var query = new com.campusflow.recommendation.SpaceQuery(room.name,null,27.895403,112.923703,3000d,
            null,null,null,true,null,0,"SCORE",1,20);
        assertEquals(1,recommendations.list(query).get("total"));
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void rankingVersionCoversUnpagedMembersAndOrder() {
        // JDBC 直接写入不会清理 MyBatis 一级缓存，模拟下一次独立分页请求前显式清空。
        var ids = spaces.all().stream().map(room -> room.id).sorted().limit(3).toList();
        jdbc.update("UPDATE study_space SET enabled=TRUE WHERE id IN (?,?)", ids.get(0), ids.get(1));
        session.clearCache();
        var first = new com.campusflow.recommendation.SpaceQuery(null,null,27.895403,112.923703,3000d,
            null,null,null,false,null,0,"DISTANCE",1,1);
        var second = new com.campusflow.recommendation.SpaceQuery(null,null,27.895403,112.923703,3000d,
            null,null,null,false,null,0,"DISTANCE",2,10);
        var result = recommendations.list(first);
        assertEquals(2, result.get("total"));
        var version = result.get("rankingVersion");
        assertNotNull(version);
        assertEquals(version, recommendations.list(second).get("rankingVersion"));
        jdbc.update("UPDATE study_space SET enabled=FALSE WHERE id=?", ids.get(1));
        jdbc.update("UPDATE study_space SET enabled=TRUE WHERE id=?", ids.get(2));
        session.clearCache();
        var replaced = recommendations.list(first);
        assertEquals(2, replaced.get("total"));
        assertNotEquals(version, replaced.get("rankingVersion"));
        jdbc.update("UPDATE study_space SET latitude=27.896403 WHERE id=?", ids.get(0));
        session.clearCache();
        assertNotEquals(replaced.get("rankingVersion"), recommendations.list(first).get("rankingVersion"));
    }

    @Autowired MockMvc mvc;
    @Test void freshRealDatabaseContainsClassroomCatalogWithoutSampleAccountsOrHardware() {
        for(String table:new String[]{"sys_user","hardware_device","hardware_record"})
            assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Long.class));
        assertEquals(48L, jdbc.queryForObject("SELECT COUNT(*) FROM study_space", Long.class));
        assertEquals(7620L, jdbc.queryForObject("SELECT SUM(capacity) FROM study_space", Long.class));
        for (int floor = 1; floor <= 6; floor++) {
            for (int room = 1; room <= 8; room++) {
                int expected = room == 1 ? 70 : room == 4 ? 300 : 150;
                String name = "湖南科技大学第一教学楼" + (floor * 100 + room) + "教室";
                assertEquals(expected, jdbc.queryForObject("""
                    SELECT capacity FROM study_space
                    WHERE name = ? AND type = 'CLASSROOM' AND data_origin = 'REAL'
                      AND enabled = FALSE AND coordinate_system = 'GCJ02' AND latitude = 27.895403 AND longitude = 112.923703
                    """, Integer.class, name));
            }
        }
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_name IN ('simulation_run','sim_visit','space_snapshot','noise_sample','noise_device')",Long.class));
    }
    @Test void anonymousSessionCanGetCsrfButCannotReadBusinessData() throws Exception {
        mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andExpect(jsonPath("token").isNotEmpty());
        mvc.perform(get("/api/spaces").param("latitude","31.2304").param("longitude","121.4737")).andExpect(status().isUnauthorized());
    }
}
