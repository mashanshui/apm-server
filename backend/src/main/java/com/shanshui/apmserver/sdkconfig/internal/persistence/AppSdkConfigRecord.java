package com.shanshui.apmserver.sdkconfig.internal.persistence;

import java.time.Instant;
import java.util.UUID;

/**
 * 数据库表 {@code app_sdk_config} 的持久化记录映射。
 */
public record AppSdkConfigRecord(
        /** 应用标识。 */
        UUID appId,
        /** 单调递增的配置版本号。 */
        long version,
        /** 是否为已保存的自定义覆盖配置。 */
        boolean customized,
        /** 序列化后的配置 JSON 文本。 */
        String configJson,
        /** 最后修改人用户标识。 */
        UUID updatedBy,
        /** 最后修改时间。 */
        Instant updatedAt
) {
}
