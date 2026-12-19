package com.shanshui.apmserver.jank.api;

import java.util.List;

/** 由采样路径重建的估算调用树。estimatedUnattributedDurationNs 不是 CPU self time。 */
public record JankCallTreeNode(
        String className,
        String methodName,
        long estimatedDurationNs,
        long estimatedUnattributedDurationNs,
        List<JankCallTreeNode> children,
        /** 业务归属为包名前缀推断，空表示未知。 */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Boolean applicationFrame,
        /** 能可靠定位到的采样栈。 */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        List<String> stackIds) {
    /** 存储层仍使用原始证据。 */
    public JankCallTreeNode(String owner, String method, long duration, long unattributed, List<JankCallTreeNode> children) {
        this(owner, method, duration, unattributed, children, null, null);
    }
}
