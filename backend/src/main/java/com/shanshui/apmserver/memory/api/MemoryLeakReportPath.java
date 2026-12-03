package com.shanshui.apmserver.memory.api;

import java.util.List;

/**
 * 报告中的一条疑似泄漏引用链。
 * @param signature 问题签名
 * @param gcRoot 根类型
 * @param leakReason SDK 报告原因
 * @param instanceCount 实例数
 * @param path 顺序引用链
 */
public record MemoryLeakReportPath(String signature, String gcRoot, String leakReason,
                                   long instanceCount, List<MemoryLeakPathNode> path) {
}
