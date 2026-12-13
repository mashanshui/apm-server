-- 停止旧写入后执行。首次升级要求 015 的历史摘要已补齐，缺失时停止，不能猜测原值。
-- 重跑时临时列默认引用已迁移的摘要，不再次哈希。
ALTER TABLE apm.apm_memory_report ADD COLUMN IF NOT EXISTS analysis_device_id String DEFAULT anonymous_device_id;

SELECT throwIf(countIf(NOT match(analysis_device_id, '^[0-9a-f]{64}$')) > 0,
               'Missing report device digest, complete 015 backfill before upgrading')
FROM apm.apm_memory_report;

ALTER TABLE apm.apm_memory_report UPDATE anonymous_device_id = analysis_device_id
WHERE anonymous_device_id != analysis_device_id SETTINGS mutations_sync = 1;

SELECT throwIf(countIf(anonymous_device_id != analysis_device_id) > 0, 'Report digest verification failed')
FROM apm.apm_memory_report;

ALTER TABLE apm.apm_memory_report DROP COLUMN IF EXISTS analysis_device_id;
