package com.shanshui.apmserver.sdkconfig.internal.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Web 控制台读取或更新 SDK 配置后的视图响应。
 */
public record AppSdkConfigView(
        /** 应用标识。 */
        UUID appId,
        /** 单调递增的配置版本号；未配置过时为 0。 */
        long version,
        /** 是否为自定义配置（false 表示默认态）。 */
        boolean customized,
        /** 完整参数视图（默认态返回 SDK 默认值视图）。 */
        SdkRemoteConfigPayload config,
        /** 最后修改人用户标识。 */
        UUID updatedBy,
        /** 最后修改时间。 */
        Instant updatedAt,
        /** 当前登录用户是否具备编辑权限。 */
        boolean canEdit
) {
}
