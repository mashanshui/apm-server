-- 旧事实保留空摘要，回填不改变替换版本与保留期限。
ALTER TABLE apm.apm_jank_event
    ADD COLUMN IF NOT EXISTS summary String DEFAULT '',
    ADD COLUMN IF NOT EXISTS summary_source LowCardinality(String) DEFAULT 'missing';
