package com.shanshui.apmserver.memory.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 按单项观测值排序的运行，时间窗以最后采样为准。 */
public record MemoryRunsResponse(UUID appId, Instant from, Instant to, String metric,
                                 String dataSource, String status, List<Item> items) {
    /** 仅返回界面所需的展示字段和已授权的关联身份。 */
    public record Item(
            /** 运行事件。 */ String eventId,
            /** 脱敏版本。 */ String appVersion,
            /** 脱敏机型。 */ String deviceModel,
            /** 进程名。 */ String processName,
            /** 安装摘要。 */ String anonymousDeviceId,
            /** 进程实例。 */ String processId,
            /** 最后采样时刻，用于窗口归属。 */ Instant lastSampledAt,
            /** 首次观测到峰值的时刻。 */ Instant peakAt,
            /** 单指标峰值字节数。 */ long bytes,
            /** 峰值场景。 */ String scene,
            /** 峰值前后台状态。 */ Boolean foreground) {
        /** 历史无效身份不能参与时间线查询。 */
        public Item {
            if (anonymousDeviceId != null && !anonymousDeviceId.matches("(?i)[0-9a-f]{64}")) anonymousDeviceId = null;
            if (processId != null && !processId.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) {
                processId = null;
            }
        }
    }
}
