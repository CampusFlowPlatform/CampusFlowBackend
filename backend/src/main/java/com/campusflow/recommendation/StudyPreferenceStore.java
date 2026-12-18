package com.campusflow.recommendation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Repository
public class StudyPreferenceStore {
    private static final int REVIEW_LIMIT = 30;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public StudyPreferenceStore(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    public void markChanged(long userId) {
        // 和评价写入使用同一事务，修改或撤回后立即撤掉由旧内容生成的偏好。
        var now = now();
        jdbc.update("""
            INSERT INTO user_study_profile(user_id, next_attempt_at) VALUES (?, ?)
            ON DUPLICATE KEY UPDATE revision = revision + 1, next_attempt_at = ?,
                profile_json = NULL, generated_at = NULL
            """, userId, now, now);
    }

    StudyPreferenceProfile current(long userId) {
        return jdbc.query("SELECT profile_json FROM user_study_profile WHERE user_id = ?",
            rows -> rows.next() && rows.getString(1) != null ? decode(rows.getString(1)) : StudyPreferenceProfile.EMPTY,
            userId);
    }

    List<Job> pending(int limit) {
        return pending(limit, null);
    }

    List<Job> pending(int limit, java.util.Set<Long> allowed) {
        if (allowed != null && allowed.isEmpty()) return List.of();
        var now = now();
        var filter = allowed == null ? "" : " AND p.user_id IN (" +
            allowed.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")) + ")";
        return jdbc.query("""
            SELECT p.user_id, p.revision FROM user_study_profile p JOIN sys_user u ON u.id = p.user_id
            WHERE p.next_attempt_at <= ? AND (p.lease_until IS NULL OR p.lease_until <= ?)
                AND u.enabled = TRUE AND u.role = 'USER'
            """ + filter + " ORDER BY p.next_attempt_at, p.user_id LIMIT ?", (row, index) -> new Job(row.getLong(1), row.getLong(2)), now, now, limit);
    }

    boolean claim(Job job, String token, Duration lease) {
        var now = now();
        return jdbc.update("""
            UPDATE user_study_profile SET lease_token = ?, lease_until = ?
            WHERE user_id = ? AND revision = ? AND next_attempt_at <= ?
                AND (lease_until IS NULL OR lease_until <= ?)
            """, token, now.plus(lease), job.userId(), job.revision(), now, now) == 1;
    }

    List<InputReview> history(long userId) {
        var reviews = jdbc.query("""
            SELECT r.id, r.environment_score, r.facility_score, r.content
            FROM space_review r JOIN sys_user u ON u.id = r.user_id
            WHERE r.user_id = ? AND r.status <> 'WITHDRAWN' AND TRIM(r.content) <> ''
                AND u.enabled = TRUE AND u.role = 'USER'
            ORDER BY r.updated_at DESC, r.id DESC LIMIT ?
            """, (row, index) -> new InputReview(row.getLong(1), row.getInt(2), row.getInt(3), row.getString(4)),
            userId, REVIEW_LIMIT);
        var seen = new java.util.HashSet<List<Object>>();
        return reviews.stream().filter(row -> seen.add(List.of(row.environmentScore(), row.facilityScore(),
            row.content().strip()))).toList();
    }

    void complete(Job job, String token, StudyPreferenceProfile profile) throws JsonProcessingException {
        // 模型可能在用户再次编辑后才返回。版本与租约都匹配时才允许写回。
        jdbc.update("""
            UPDATE user_study_profile SET profile_json = ?, generated_at = ?, next_attempt_at = NULL
            WHERE user_id = ? AND revision = ? AND lease_token = ?
            """, json.writeValueAsString(profile), now(), job.userId(), job.revision(), token);
    }

    void retry(Job job, String token, Duration delay) {
        jdbc.update("""
            UPDATE user_study_profile SET next_attempt_at = ? WHERE user_id = ? AND revision = ? AND lease_token = ?
            """, now().plus(delay), job.userId(), job.revision(), token);
    }

    void release(long userId, String token) {
        jdbc.update("UPDATE user_study_profile SET lease_token = NULL, lease_until = NULL WHERE user_id = ? AND lease_token = ?",
            userId, token);
    }

    private StudyPreferenceProfile decode(String value) {
        try {
            return json.readValue(value, StudyPreferenceProfile.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法读取推荐偏好", failure);
        }
    }

    private LocalDateTime now() {
        // 与 DATETIME(6) 保持同一精度，避免数据库舍入使刚入队的任务在当前时刻不可见。
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    record Job(long userId, long revision) { }

    record InputReview(long id, int environmentScore, int facilityScore, String content) { }
}
