package com.shanshui.apmserver.jank.api;

import java.time.Instant;

public record JankIssueSummary(
        String fingerprint,
        String fingerprintVersion,
        String scene,
        String algorithmVersion,
        /** 最早代表事件的方法及其来源。 */
        String summary,
        /** application 表示按包名前缀推断。 */
        String summarySource,
        long eventCount,
        long affectedSessionCount,
        long affectedDeviceCount,
        Instant firstSeenAt,
        Instant lastSeenAt,
        JankDurationPercentiles exactMessageDuration,
        JankDurationPercentiles estimatedStackDuration) {
}
