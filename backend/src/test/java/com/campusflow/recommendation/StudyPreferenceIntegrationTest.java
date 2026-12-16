package com.campusflow.recommendation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:study_profiles;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@Transactional
class StudyPreferenceIntegrationTest {
    @Autowired StudyPreferenceStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @Test void workerPersistsOneProfileAndReusesItUntilTheSourceChanges() throws Exception {
        long user = addReview();
        var requests = new AtomicInteger();
        var posted = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                posted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                var modelContent = """
                    {"preferences":[{"aspect":"QUIET","direction":"AVOID","strength":5,"evidence":[1]}]}
                    """;
                var body = json.writeValueAsBytes(Map.of("choices", List.of(Map.of("message", Map.of("content", modelContent)))));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var model = new StudyPreferenceModel(json, true,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions", "test-model", "");
            var worker = new StudyPreferenceScheduler(store, model);
            worker.refresh();
            worker.refresh();

            assertEquals(1, requests.get());
            var request = json.readTree(posted.get());
            var requestReview = json.readTree(request.at("/messages/1/content").asText()).at("/reviews/0");
            var fields = new java.util.HashSet<String>();
            requestReview.fieldNames().forEachRemaining(fields::add);
            assertEquals(Set.of("index", "environment_score", "facility_score", "content"), fields);
            assertEquals("太吵，电脑也找不到插座", requestReview.path("content").asText());

            var profile = store.current(user);
            var preference = profile.preferences().getFirst();
            assertEquals(StudyPreferenceProfile.Aspect.QUIET, preference.aspect());
            assertEquals(StudyPreferenceProfile.Direction.AVOID, preference.direction());
            assertEquals(5, preference.strength());
            assertEquals(store.history(user).getFirst().id(), preference.evidenceReviewIds().getFirst());
            assertTrue(store.current(otherUser()).preferences().isEmpty());
            assertTrue(store.pending(12).isEmpty());

            jdbc.update("UPDATE space_review SET status = 'WITHDRAWN' WHERE user_id = ?", user);
            store.markChanged(user);
            assertTrue(store.current(user).preferences().isEmpty());
            worker.refresh();
            assertEquals(1, requests.get());
            assertTrue(store.pending(12).isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test void revisionAndLeasePreventLateResultsFromReplacingAnEditedProfile() throws Exception {
        long user = addReview();
        var first = store.pending(12).getFirst();
        assertTrue(store.claim(first, "worker-one", Duration.ofMinutes(2)));
        assertFalse(store.claim(first, "worker-two", Duration.ofMinutes(2)));

        var model = new StudyPreferenceModel(json, false, "", "", "");
        var profile = model.decode("""
            {"preferences":[{"aspect":"QUIET","direction":"AVOID","strength":4,"evidence":[1]}]}
            """, store.history(user));
        store.markChanged(user);
        store.complete(first, "worker-one", profile);
        store.release(user, "worker-one");

        assertTrue(store.current(user).preferences().isEmpty());
        var revised = store.pending(12).getFirst();
        assertEquals(first.revision() + 1, revised.revision());
        assertTrue(store.claim(revised, "worker-two", Duration.ofMinutes(2)));
        store.retry(revised, "worker-two", Duration.ofMinutes(30));
        store.release(user, "worker-two");
        assertTrue(store.pending(12).isEmpty());
    }

    @Test void inventedEvidenceAndExtraOutputAreRejected() {
        long user = addReview();
        var model = new StudyPreferenceModel(json, false, "", "", "");
        var history = store.history(user);
        assertThrows(IOException.class, () -> model.decode("""
            {"preferences":[{"aspect":"QUIET","direction":"AVOID","strength":5,"evidence":[99]}]}
            """, history));
        assertThrows(IOException.class, () -> model.decode("{\"preferences\":[]} extra", history));
    }

    private long addReview() {
        long user = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'student'", Long.class);
        jdbc.update("""
            INSERT INTO space_review(user_id, space_id, environment_score, facility_score, content, status, updated_at)
            VALUES (?, 6, 1, 2, '太吵，电脑也找不到插座', 'APPROVED', CURRENT_TIMESTAMP)
            """, user);
        store.markChanged(user);
        return user;
    }

    private long otherUser() {
        jdbc.update("""
            INSERT INTO sys_user(username, password_hash, role, enabled, created_at)
            VALUES ('preference_other', 'test-hash', 'USER', TRUE, CURRENT_TIMESTAMP)
            """);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'preference_other'", Long.class);
    }
}
