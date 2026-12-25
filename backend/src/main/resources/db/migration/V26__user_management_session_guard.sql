-- 会话索引覆盖完整邮箱，已有账号从版本零开始。
ALTER TABLE spring_session ALTER COLUMN principal_name TYPE VARCHAR(320);
ALTER TABLE apm_user ADD COLUMN session_version BIGINT NOT NULL DEFAULT 0;
CREATE INDEX apm_user_status_created_idx ON apm_user(status, created_at DESC, id);
CREATE INDEX app_member_role_created_idx ON app_member(app_id, role, created_at ASC, user_id);
