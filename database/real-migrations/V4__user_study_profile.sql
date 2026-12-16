CREATE TABLE user_study_profile (
    user_id BIGINT PRIMARY KEY,
    revision BIGINT NOT NULL DEFAULT 1,
    profile_json TEXT,
    generated_at DATETIME(6),
    next_attempt_at DATETIME(6),
    lease_token VARCHAR(36),
    lease_until DATETIME(6),
    FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);

CREATE INDEX idx_study_profile_pending ON user_study_profile(next_attempt_at, user_id);

-- 已有评价进入首轮队列。固定到期时间使首次生成不受数据库会话时区影响。
INSERT INTO user_study_profile (user_id, next_attempt_at)
SELECT DISTINCT user_id, '2000-01-01 00:00:00' FROM space_review WHERE status <> 'WITHDRAWN';
