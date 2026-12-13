-- 仅用于跨模块关联，保留报告原值与原筛选契约。
ALTER TABLE apm.apm_memory_report ADD COLUMN IF NOT EXISTS analysis_device_id String DEFAULT '';
