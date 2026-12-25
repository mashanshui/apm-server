package com.shanshui.apmserver.issuetracking.api;

import java.time.Instant;
import java.util.List;

/** 只统计最高优先级命中，窗口为左闭右开。 */
public record FixVerification(FixVerificationStatus status, List<String> reasons, long matchedEvents,
                              long affectedDevices, long ignoredOlderEvents, Instant firstMatchedAt,
                              Instant lastMatchedAt, FixVerificationSample sample, Instant windowFrom, Instant windowTo) {
    /** 非已解决问题没有核验窗口。 */
    public static final FixVerification NOT_APPLICABLE = new FixVerification(
            FixVerificationStatus.NOT_APPLICABLE, List.of(), 0, 0, 0, null, null, null, null, null);
}
