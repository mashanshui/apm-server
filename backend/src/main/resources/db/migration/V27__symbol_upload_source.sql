-- 放宽符号表上传者与审计操作者为可空，以区分网页用户操作（WEB）与构建插件自动上传（BUILD_PLUGIN）。
ALTER TABLE app_symbol_file ALTER COLUMN uploaded_by DROP NOT NULL;
ALTER TABLE app_symbol_file ADD COLUMN upload_source VARCHAR(16) NOT NULL DEFAULT 'WEB';
ALTER TABLE app_symbol_file ADD CONSTRAINT app_symbol_file_upload_source_ck CHECK (
    (upload_source = 'WEB' AND uploaded_by IS NOT NULL)
    OR (upload_source = 'BUILD_PLUGIN' AND uploaded_by IS NULL)
);

ALTER TABLE app_symbol_file_audit ALTER COLUMN changed_by DROP NOT NULL;
ALTER TABLE app_symbol_file_audit ADD COLUMN actor_source VARCHAR(16) NOT NULL DEFAULT 'WEB';
ALTER TABLE app_symbol_file_audit ADD CONSTRAINT app_symbol_file_audit_actor_source_ck CHECK (
    (actor_source = 'WEB' AND changed_by IS NOT NULL)
    OR (actor_source = 'BUILD_PLUGIN' AND changed_by IS NULL)
);
