package com.shanshui.apmserver.sdkconfig.internal.domain;

/**
 * Android 客户端拉取 SDK 远程配置接口的响应载荷。
 */
public record ClientSdkConfigResponse(
        /** 当前配置版本号，同时用于 ETag 协商。 */
        long version,
        /** 是否存在应用自定义配置；为 false 时 config 为空，客户端回落本地配置。 */
        boolean customized,
        /** 自定义配置内容；未自定义时为 null。 */
        SdkRemoteConfigPayload config
) {
}
