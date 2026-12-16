package com.campusflow;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:recommendation_metrics;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;QUERY_STATISTICS=TRUE;QUERY_STATISTICS_MAX_ENTRIES=1000")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class RecommendationMetricsTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;

    // 独立 H2 实例统计实际执行的查询，不把采集统计的语句计入请求。
    private long reads() {
        return jdbc.queryForObject("""
            SELECT COALESCE(SUM(execution_count),0) FROM information_schema.query_statistics
            WHERE UPPER(TRIM(sql_statement)) LIKE 'SELECT%'
            AND UPPER(sql_statement) NOT LIKE '%QUERY_STATISTICS%'
            """, Long.class);
    }

    @Test void measureRecommendationReadsAndLatency() throws Exception {
        var session = (MockHttpSession) mvc.perform(post("/api/auth/login").with(csrf())
            .param("username","student").param("password","Demo@123456"))
            .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
        long[] samples = new long[100];
        long before = 0;
        int total = 0;
        // 预热十次。记录本机基线，不用机器相关的耗时门槛判定功能是否通过。
        for (int i = -10; i < samples.length; i++) {
            if (i == 0) before = reads();
            var request = get("/api/spaces").session(session).param("latitude","31.2304")
                .param("longitude","121.4737").param("openOnly","false").param("pageSize","20");
            long start = System.nanoTime();
            var response = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
            if (i >= 0) samples[i] = System.nanoTime() - start;
            total = json.readTree(response.getContentAsByteArray()).get("total").asInt();
            assertTrue(total > 0);
        }
        long queries = reads() - before;
        Arrays.sort(samples);
        System.out.printf("Recommendation H2 total=%d requests=%d p95=%.3fms SELECTs=%d%n",
            total, samples.length, samples[94] / 1_000_000.0, queries);
        assertTrue(queries >= samples.length);
    }
}
