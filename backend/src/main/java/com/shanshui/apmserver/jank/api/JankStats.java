package com.shanshui.apmserver.jank.api;

public record JankStats(
        long jankEvents,
        long affectedSessions,
        long affectedDevices,
        long groupableEvents,
        /** 非空指纹的精确去重数。 */
        long issueCount,
        JankDurationPercentiles exactMessageDuration,
        String status) {
}
