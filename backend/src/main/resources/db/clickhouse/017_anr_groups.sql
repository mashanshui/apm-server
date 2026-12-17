-- 旧库暂停写入与后台发布后执行，补算完成再开放问题查询。
ALTER TABLE apm.apm_anr_events
    ADD COLUMN IF NOT EXISTS os_version LowCardinality(String),
    ADD COLUMN IF NOT EXISTS build_id String,
    ADD COLUMN IF NOT EXISTS fingerprint String,
    ADD COLUMN IF NOT EXISTS fingerprint_version LowCardinality(String),
    ADD COLUMN IF NOT EXISTS summary String;

ALTER TABLE apm.apm_anr_symbolication
    ADD COLUMN IF NOT EXISTS fingerprint String,
    ADD COLUMN IF NOT EXISTS fingerprint_version LowCardinality(String),
    ADD COLUMN IF NOT EXISTS summary String;
