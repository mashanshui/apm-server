package com.shanshui.apmserver.memory.internal.domain;

import com.shanshui.apmserver.memory.api.MemoryLeakPathNode;
import java.util.List;
import java.util.Set;

public record MemoryLeakPath(String signature, String gcRoot, String leakReason,
                             long instanceCount, List<MemoryLeakPathNode> path,
                             String contentHash) {
    /** 参与问题统计的 KOOM 组件泄漏原因，按原文精确匹配。 */
    public static final Set<String> TRACKED_REASONS = Set.of("Activity Leak", "Fragment Leak");

    /** 判断当前路径是否计入泄漏问题。 */
    public boolean tracksIssue() {
        return leakReason != null && TRACKED_REASONS.contains(leakReason);
    }
}
