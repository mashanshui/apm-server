package com.shanshui.apmserver.crash.internal.domain;

import com.shanshui.apmserver.crash.api.CrashIssueSummary;
import java.util.List;

/** 当前页和同一查询范围的全局总数，空页也保留分母。 */
public record CrashIssuePage(List<CrashIssueSummary> items, long totalIssues, long totalEvents,
                             long totalAffectedDevices) {
}
