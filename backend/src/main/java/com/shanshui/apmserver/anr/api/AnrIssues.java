package com.shanshui.apmserver.anr.api;

import java.time.Instant;
import java.util.List;

/** 当前页问题及不受分页影响的全局分母。 */
public record AnrIssues(long issueCount, long eventCount, long deviceCount, List<Issue> issues) {
    /** 临时问题同时展示构建信息。 */
    public record Issue(AnrGrouping group, Instant lastSeenAt, long eventCount, long affectedDeviceCount,
                        String appVersion, Integer versionCode, String buildId) { }
}
