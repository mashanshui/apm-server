-- 新增分析报告追加修复记录子表，支持先分析后修复并保持原分析报告不可变。
CREATE TABLE crash_analysis_report_repair (
    repair_id UUID PRIMARY KEY,
    report_id UUID NOT NULL REFERENCES crash_analysis_report(report_id) ON DELETE CASCADE,
    app_id UUID NOT NULL REFERENCES apm_app(app_id) ON DELETE CASCADE,
    event_id VARCHAR(128) NOT NULL,
    token_id UUID REFERENCES app_query_token(id) ON DELETE SET NULL,
    idempotency_key UUID NOT NULL,
    schema_version INTEGER NOT NULL CHECK (schema_version = 5),
    repair_status VARCHAR(24) NOT NULL,
    verification_status VARCHAR(16) NOT NULL,
    result JSONB,
    result_text TEXT,
    result_sha256 VARCHAR(64) NOT NULL,
    content_expired BOOLEAN NOT NULL DEFAULT false,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (app_id, idempotency_key),
    CHECK (octet_length(result::text) <= 262144 AND octet_length(result_text) <= 262144),
    CHECK ((content_expired AND result IS NULL AND result_text IS NULL) OR
           (NOT content_expired AND result IS NOT NULL AND result_text IS NOT NULL AND result = result_text::jsonb
            AND (result->'schemaVersion') IS NOT DISTINCT FROM '5'::jsonb))
);

CREATE INDEX crash_analysis_report_repair_report_idx
    ON crash_analysis_report_repair(report_id, created_at DESC, repair_id DESC);
CREATE INDEX crash_analysis_report_repair_expiry_idx
    ON crash_analysis_report_repair(created_at, repair_id) WHERE content_expired = false;
