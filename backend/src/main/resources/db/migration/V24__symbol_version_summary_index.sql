-- 支撑按应用版本聚合总览与稳定键集分页，通过覆盖列避免回表与外排，限定单应用有版本活动行。
CREATE INDEX app_symbol_file_version_summary_idx
    ON app_symbol_file (app_id, app_version, updated_at DESC)
    INCLUDE (symbol_type, build_id, native_abi)
    WHERE deleted_at IS NULL AND app_version IS NOT NULL;

-- 支撑旧无版本 mapping 的计数统计与独立分页清理。
CREATE INDEX app_symbol_file_legacy_unversioned_idx
    ON app_symbol_file (app_id, updated_at DESC, symbol_id DESC)
    WHERE deleted_at IS NULL AND app_version IS NULL;
