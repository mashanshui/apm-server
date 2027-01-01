-- 在同一事务内清除旧测试报告和挂接记录，保留应用和查询凭据。
LOCK TABLE crash_analysis_report, crash_analysis_report_repair IN ACCESS EXCLUSIVE MODE;
DROP TABLE crash_analysis_report_repair, crash_analysis_report;

CREATE TABLE analysis_report (
    report_id UUID PRIMARY KEY,
    app_id UUID NOT NULL REFERENCES apm_app(app_id) ON DELETE CASCADE,
    event_type VARCHAR(32) NOT NULL CHECK (event_type IN ('crash','anr','jank','memory-leak')),
    event_id VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(256),
    token_id UUID REFERENCES app_query_token(id) ON DELETE SET NULL,
    idempotency_key UUID NOT NULL,
    evidence_id UUID NOT NULL,
    evidence_sha256 VARCHAR(64) NOT NULL CHECK (evidence_sha256 ~ '^[a-f0-9]{64}$'),
    schema_version INTEGER NOT NULL CHECK (schema_version = 6),
    conclusion VARCHAR(32) NOT NULL CHECK (conclusion IN ('ROOT_CAUSE_CANDIDATE','INSUFFICIENT_EVIDENCE')),
    repair_status VARCHAR(24) NOT NULL,
    verification_status VARCHAR(16) NOT NULL,
    result JSONB,
    result_text TEXT,
    result_sha256 VARCHAR(64) NOT NULL,
    content_expired BOOLEAN NOT NULL DEFAULT false,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (app_id,idempotency_key),
    CHECK (octet_length(result::text)<=1048576 AND octet_length(result_text)<=1048576),
    CHECK ((content_expired AND result IS NULL AND result_text IS NULL) OR
           (NOT content_expired AND result IS NOT NULL AND result_text IS NOT NULL AND result=result_text::jsonb
            AND (result->'schemaVersion') IS NOT DISTINCT FROM '6'::jsonb
            AND (result->>'eventType') IS NOT DISTINCT FROM event_type))
);

CREATE INDEX analysis_report_event_page_idx ON analysis_report(app_id,event_type,event_id,created_at DESC,report_id DESC);
CREATE INDEX analysis_report_expiry_idx ON analysis_report(created_at,report_id) WHERE content_expired=false;
-- 新增分析报告追加修复记录子表，支持先分析后修复并保持原分析报告不可变。
CREATE TABLE analysis_report_repair (
    repair_id UUID PRIMARY KEY,
    report_id UUID NOT NULL REFERENCES analysis_report(report_id) ON DELETE CASCADE,
    app_id UUID NOT NULL REFERENCES apm_app(app_id) ON DELETE CASCADE,
    event_type VARCHAR(32) NOT NULL CHECK (event_type IN ('crash','anr','jank','memory-leak')),
    event_id VARCHAR(128) NOT NULL,
    token_id UUID REFERENCES app_query_token(id) ON DELETE SET NULL,
    idempotency_key UUID NOT NULL,
    schema_version INTEGER NOT NULL CHECK (schema_version = 6),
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
            AND (result->'schemaVersion') IS NOT DISTINCT FROM '6'::jsonb
            AND (result->>'eventType') IS NOT DISTINCT FROM event_type))
);

CREATE INDEX analysis_report_repair_report_idx
    ON analysis_report_repair(report_id, created_at DESC, repair_id DESC);
CREATE INDEX analysis_report_repair_expiry_idx
    ON analysis_report_repair(created_at, repair_id) WHERE content_expired = false;
