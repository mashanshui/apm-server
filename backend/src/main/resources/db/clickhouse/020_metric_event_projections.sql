-- 按应用与事件 ID 查重，替换合并后同步重建投影。逐表等待历史物化完成。

ALTER TABLE apm.apm_event_raw MODIFY SETTING deduplicate_merge_projection_mode = 'rebuild';
ALTER TABLE apm.apm_event_raw ADD PROJECTION IF NOT EXISTS by_app_event
    (SELECT app_id, event_id, event_time, event_type, schema_version, package_name, session_id, process_id, anonymous_device_id, app_version, version_code, build_id, channel, environment, os_version, device_model, network_type, measurements, attributes ORDER BY (app_id, event_id));
ALTER TABLE apm.apm_event_raw MATERIALIZE PROJECTION by_app_event SETTINGS mutations_sync = 1;

ALTER TABLE apm.apm_frame_scene_summary MODIFY SETTING deduplicate_merge_projection_mode = 'rebuild';
ALTER TABLE apm.apm_frame_scene_summary ADD PROJECTION IF NOT EXISTS by_app_event
    (SELECT * ORDER BY (app_id, event_id));
ALTER TABLE apm.apm_frame_scene_summary MATERIALIZE PROJECTION by_app_event SETTINGS mutations_sync = 1;

ALTER TABLE apm.apm_device_suspension_segment MODIFY SETTING deduplicate_merge_projection_mode = 'rebuild';
ALTER TABLE apm.apm_device_suspension_segment ADD PROJECTION IF NOT EXISTS by_app_event
    (SELECT * ORDER BY (app_id, event_id));
ALTER TABLE apm.apm_device_suspension_segment MATERIALIZE PROJECTION by_app_event SETTINGS mutations_sync = 1;
