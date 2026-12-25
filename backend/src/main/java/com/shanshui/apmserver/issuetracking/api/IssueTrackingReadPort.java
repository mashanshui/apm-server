package com.shanshui.apmserver.issuetracking.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 仅供已授权的应用查询使用。 */
public interface IssueTrackingReadPort {
    /** 外部表允许的最大键数。 */
    int MAX_KEYS = 20_000;

    /** 按模块读取有界的已解决快照。 */
    List<ResolvedIssueAnchor> findResolvedAnchors(UUID appId, String module, int maxKeys);

    /** 一次读取当前页已建档的正式组。 */
    Map<TrackedIssueKey, TrackedIssueSummary> findSummaries(UUID appId, Collection<TrackedIssueKey> keys);

    /** 依据应用、状态和模块索引读取键，超限时拒绝整个查询。 */
    List<TrackedIssueKey> findKeysByStatuses(UUID appId, String module, Set<String> statuses, int maxKeys);
}
