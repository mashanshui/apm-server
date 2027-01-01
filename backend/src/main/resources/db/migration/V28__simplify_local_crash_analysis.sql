-- Flyway 在同一事务内删除旧任务和全部旧报告，不导入新版表。
LOCK TABLE crash_analysis_task, crash_analysis_run, analysis_worker_credential IN ACCESS EXCLUSIVE MODE;
CREATE TABLE crash_analysis_report (
    report_id UUID PRIMARY KEY,
    app_id UUID NOT NULL REFERENCES apm_app(app_id) ON DELETE CASCADE,
    event_id VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(256) NOT NULL,
    token_id UUID REFERENCES app_query_token(id) ON DELETE SET NULL,
    idempotency_key UUID NOT NULL,
    evidence_id UUID NOT NULL,
    evidence_sha256 VARCHAR(64) NOT NULL CHECK (evidence_sha256 ~ '^[a-f0-9]{64}$'),
    schema_version INTEGER NOT NULL CHECK (schema_version = 5),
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
            AND (result->'schemaVersion') IS NOT DISTINCT FROM '5'::jsonb))
);

CREATE INDEX crash_analysis_report_event_page_idx ON crash_analysis_report(app_id,event_id,created_at DESC,report_id DESC);
CREATE INDEX crash_analysis_report_expiry_idx ON crash_analysis_report(created_at,report_id) WHERE content_expired=false;
ALTER TABLE crash_analysis_task DROP COLUMN current_run_id;
DROP TABLE crash_analysis_run, crash_analysis_task, analysis_worker_credential;
