-- 仅单事件详情读取，历史分区无需回填。
ALTER TABLE apm.apm_crash_fact
    ADD COLUMN IF NOT EXISTS raw_stack_payload String DEFAULT '' CODEC(ZSTD),
    ADD COLUMN IF NOT EXISTS raw_thread_stacks_payload String DEFAULT '' CODEC(ZSTD);
