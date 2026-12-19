package com.shanshui.apmserver.jank.internal.application;

import com.shanshui.apmserver.jank.api.*;
import com.shanshui.apmserver.telemetry.api.StackFrame;
import java.util.*;

/** 仅在单事件读取时按完整父路径匹配字典，原始时间片及树权重不变。 */
public final class JankEvidence {
    /** 路径中的一层，避免分隔符冲突。 */
    private record Method(String owner, String name) {}
    /** 当前节点的所有匹配栈。 */
    private final Map<String, Boolean> marks = new LinkedHashMap<>();
    /** 同一父节点下按类和方法区分递归层级。 */
    private final Map<Method, JankEvidence> children = new HashMap<>();

    /** 匹配完整路径，方向歧义时放弃推断。 */
    public static JankAnalysis enrich(JankAnalysis raw) {
        // 仅索引当前事件。
        var root = new JankEvidence();
        root.index(raw.callTree());
        // 每条不同的栈只匹配一次。
        var visited = new HashSet<String>();
        for (var slice : raw.sampleSlices()) {
            if (!slice.covered() || slice.durationNs() <= 0 || raw.stackDictionary() == null
                    || slice.stackId() == null || !visited.add(slice.stackId())) continue;
            // 原始帧顺序与处理器版本有关。
            var frames = raw.stackDictionary().get(slice.stackId());
            if (frames == null || frames.isEmpty()) continue;
            // 尝试正向与反向。
            var forward = root.match(frames);
            var reverse = root.match(frames.reversed());
            if (forward != null && reverse != null && !frames.equals(frames.reversed())) continue;
            if (forward == null && reverse == null) continue;
            if (forward == null) frames = frames.reversed();
            // 单个栈每层只归属一次。
            var nodes = forward == null ? reverse : forward;
            for (int i = 0; i < nodes.size(); i++) {
                nodes.get(i).marks.put(slice.stackId(), frames.get(i).applicationFrame());
            }
        }
        return new JankAnalysis(raw.exactMessageDurationNs(), raw.estimatedDurationNs(),
                raw.estimatedUnattributedDurationNs(), raw.coveredDurationNs(), raw.uncoveredDurationNs(),
                raw.sampleSlices(), root.annotate(raw.callTree()), raw.stackDictionary(), raw.expectedSampleCount(),
                raw.parsedSampleCount(), raw.missingSampleCount(), raw.algorithmVersion(), raw.warnings());
    }

    /** 建立调用树索引，重复兄弟标记为不可定位。 */
    private void index(List<JankCallTreeNode> tree) {
        for (var node : tree) {
            // 当前层身份。
            var key = new Method(node.className(), node.methodName());
            // 重复的兄弟节点不能可靠区分。
            var entry = new JankEvidence();
            entry.index(node.children());
            children.put(key, children.containsKey(key) ? null : entry);
        }
    }

    /** 全栈匹配失败时不保留部分命中。 */
    private List<JankEvidence> match(List<StackFrame> frames) {
        // 跟随当前父路径。
        var current = this;
        // 保留所有递归层。
        var result = new ArrayList<JankEvidence>();
        for (var frame : frames) {
            current = current.children.get(new Method(frame.className(), frame.methodName()));
            if (current == null) return null;
            result.add(current);
        }
        return result;
    }

    /** 一致才显示推断值，缺失或冲突保持未知。 */
    private List<JankCallTreeNode> annotate(List<JankCallTreeNode> tree) {
        return tree.stream().map(node -> {
            // 当前路径证据。
            var entry = children.get(new Method(node.className(), node.methodName()));
            if (entry == null) return node;
            // 可空三态。
            var values = new HashSet<>(entry.marks.values());
            return new JankCallTreeNode(node.className(), node.methodName(), node.estimatedDurationNs(),
                    node.estimatedUnattributedDurationNs(), entry.annotate(node.children()),
                    values.size() == 1 ? values.iterator().next() : null, List.copyOf(entry.marks.keySet()));
        }).toList();
    }
}
