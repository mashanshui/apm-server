-- 主进程观测按事件身份固定分区，优先保留首次接收快照。
CREATE TABLE IF NOT EXISTS apm.apm_health_observation
(
    app_id UUID, event_id String,
    event_time DateTime64(3,'UTC'), received_time DateTime64(3,'UTC'),
    first_seen_version UInt64, anonymous_device_id String,
    session_id String, process_id String, build_id String,
    app_version LowCardinality(String), version_code Int64,
    kind LowCardinality(String), jvm LowCardinality(String),
    native LowCardinality(String), anr LowCardinality(String),
    INDEX event_time_bounds event_time TYPE minmax GRANULARITY 1
)
ENGINE = ReplacingMergeTree(first_seen_version)
PARTITION BY cityHash64(app_id,event_id) % 32
ORDER BY (app_id,event_id)
TTL event_time + INTERVAL 30 DAY
SETTINGS non_replicated_deduplication_window = 1000000;
