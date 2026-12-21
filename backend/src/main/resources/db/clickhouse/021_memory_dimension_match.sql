-- 保留历史展示值，旧写入省略匹配摘要时仍为 NULL。
ALTER TABLE apm.apm_memory_peak_summary
    ADD COLUMN IF NOT EXISTS app_version_match Nullable(FixedString(64)),
    ADD COLUMN IF NOT EXISTS device_model_match Nullable(FixedString(64));
