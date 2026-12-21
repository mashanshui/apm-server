package com.shanshui.apmserver.memory.internal.domain;

import java.time.Instant;
import java.util.UUID;

/** 已完成范围和筛选校验的内存查询条件。 */
public record MemoryQueryFilter(
        UUID appId,
        Instant from,
        Instant to,
        String appVersion,
        String osVersion,
        String deviceModel,
        String processName,
        String scene,
        Boolean foreground,
        int limit,
        long timeoutMs,
        /** 仅供内部精确匹配使用。 */ MemoryDimensions dimensions) {
    /** 兼容没有摘要的历史记录和直接构造的查询。 */
    public MemoryQueryFilter(
        UUID appId,
        Instant from,
        Instant to,
        String appVersion,
        String osVersion,
        String deviceModel,
        String processName,
        String scene,
        Boolean foreground,
        int limit,
        long timeoutMs) {
        this(appId, from, to, appVersion, osVersion, deviceModel, processName, scene, foreground, limit, timeoutMs, new MemoryDimensions(null, null));
    }
}
