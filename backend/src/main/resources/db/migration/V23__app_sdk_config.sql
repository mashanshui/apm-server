CREATE TABLE app_sdk_config (
    app_id UUID PRIMARY KEY REFERENCES apm_app (app_id) ON DELETE CASCADE,
    version BIGINT NOT NULL DEFAULT 0,
    customized BOOLEAN NOT NULL DEFAULT FALSE,
    config_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    updated_by UUID REFERENCES apm_user (id) ON DELETE SET NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT app_sdk_config_version_ck CHECK (version >= 0)
);
