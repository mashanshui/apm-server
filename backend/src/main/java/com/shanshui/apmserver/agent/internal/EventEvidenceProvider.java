package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.anr.api.AnrQueries;
import com.shanshui.apmserver.crash.api.CrashQueries;
import com.shanshui.apmserver.jank.api.JankQueries;
import com.shanshui.apmserver.memory.api.MemoryLeakQueries;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.JsonNode;

/** 每次只读一次公开详情，从同一快照拆分主证据和可选分区。 */
@Component
record EventEvidenceProvider(CrashQueries crashes, AnrQueries anrs, JankQueries janks,
                             MemoryLeakQueries memory, ObjectMapper mapper) {
    /** 一次请求独享的可变投影，不修改领域对象。 */
    static final class Snapshot {
        /** 不含大分区的主事件。 */
        final ObjectNode event;
        /** 当前存在的片段，键用于提交校验。 */
        final Map<String, Object> fragments = new LinkedHashMap<>();
        /** 合法分区，空值表示未采集。 */
        final Map<String, JsonNode> sections = new LinkedHashMap<>();
        /** 可选符号来源。 */
        final Map<String, Object> mapping = new LinkedHashMap<>();

        /** 保存本次请求的独立元数据。 */
        Snapshot(ObjectNode event) {
            this.event = event;
        }

        /** 保存一份原始或还原材料。 */
        void add(String id, String format, Object content) {
            fragments.put(id, Map.of("id", id, "kind", id, "format", format, "content", content));
        }

        /** 通用现场分区采用相同的协议名称。 */
        void diagnostics(JsonNode data) {
            sections.put("threads", data.path("otherThreads"));
            sections.put("fd", data.path("openFiles"));
            for (String key : List.of("logcat", "memory", "process")) sections.put(key, data.path(key));
        }

        /** 无内容的分区不向宿主提示。 */
        private boolean available(JsonNode node) {
            return node != null && !node.isMissingNode() && !node.isNull()
                    && (!node.isContainer() || !node.isEmpty()) && (!node.isString() || !node.asString().isBlank());
        }

        /** 仅序列化请求的分区或主证据。 */
        Map<String, Object> payload(String type, String section) {
            if (section != null) {
                if (!sections.containsKey(section))
                    throw new QueryValidationException("INVALID_PARAMETER", "无效诊断分区", 400);
                // 白名单内没有现场与非法名称分别处理。
                var part = sections.get(section);
                if (!available(part)) throw new QueryValidationException("SECTION_UNAVAILABLE", "没有此诊断分区", 404);
                return Map.of("schemaVersion", 4, "eventType", type, "appId", event.path("appId"),
                        "eventId", event.path("eventId"), "section", section, "content", part);
            }
            return Map.of("schemaVersion", 4, "eventType", type, "evidenceId", UUID.randomUUID(),
                    "event", event, "mapping", mapping, "fragments", fragments.values(), "availableSections",
                    sections.keySet().stream().filter(key -> available(sections.get(key))).toList());
        }
    }

    /** 按 Token 的应用范围查询并核对返回的事件身份。 */
    Snapshot read(UUID appId, AnalysisEventType type, String id) {
        // 只对外暴露统一的不存在语义。
        try {
            var snapshot = switch (type) {
                case CRASH -> crash(appId, id);
                case ANR -> anr(appId, id);
                case JANK -> jank(appId, id);
                case MEMORY -> memoryReport(appId, id);
            };
            if (!appId.toString().equals(snapshot.event.path("appId").asString(""))
                    || !id.equals(snapshot.event.path("eventId").asString(""))) throw missing();
            return snapshot;
        } catch (QueryValidationException failure) {
            if (failure.getStatus() == 404) throw missing();
            throw failure;
        }
    }

    /** 统一隐藏跨应用查询结果。 */
    private QueryValidationException missing() {
        return new QueryValidationException("EVENT_NOT_FOUND", "事件不存在", 404);
    }

    /** 主栈保留格式和处理来源，关联 Java 栈单独引用。 */
    private Snapshot crash(UUID appId, String id) {
        // 读取已发布材料。
        var source = crashes.analysisSnapshot(appId, id);
        if (source == null || source.detail() == null) throw missing();
        var detail = source.detail(); // 同一版本的主辅栈。
        if (!appId.equals(detail.appId()) || !id.equals(detail.eventId())) throw missing();
        boolean nativeCrash = "native".equals(detail.crashKind()); // 只接受匹配的主栈格式。
        if (!detail.fatal() || detail.stack() == null || (!nativeCrash && !"jvm".equals(detail.crashKind()))
                || nativeCrash != "native_stack".equals(detail.stack().format()))
            throw new QueryValidationException("UNSUPPORTED_ANALYSIS_EVENT", "需要致命崩溃及有效主栈", 400);
        ObjectNode event = mapper.valueToTree(detail); // 独立响应副本。
        var snapshot = new Snapshot(event); // 证据分区。
        var diagnostics = event.path("diagnostics"); // 同版本线程信息。
        event.remove(List.of("diagnostics", "stack"));
        snapshot.diagnostics(diagnostics);
        snapshot.mapping.put("symbolId", detail.symbolFileId());
        snapshot.mapping.put("revision", detail.symbolFileRevision());
        snapshot.mapping.put("sha256", detail.symbolFileSha256());
        snapshot.mapping.put("status", detail.symbolicationStatus());
        snapshot.mapping.put("reason", detail.symbolicationReason());
        snapshot.mapping.put("processedAt", detail.processedAt());
        if (nativeCrash) {
            ObjectNode stack = mapper.valueToTree(detail.stack().content()); // 物理帧和逐帧来源。
            var java = stack.remove("javaStack"); // 可选关联栈。
            snapshot.add("native-stack", "native_stack", stack);
            if (snapshot.available(java)) snapshot.add("native-java-stack", "java_stack", java);
            snapshot.sections.put("aux-threads", diagnostics.path("nativeThreads"));
        } else {
            snapshot.add("crash-stack", detail.stack().format(), detail.stack().content());
        }
        return snapshot;
    }

    /** 主线程与系统 trace 分开保留各自的原始和还原材料。 */
    private Snapshot anr(UUID appId, String id) {
        var detail = anrs.event(appId, id); // 已发布 ANR。
        if (detail == null) throw missing();
        ObjectNode event = mapper.valueToTree(detail.metadata()); // 仅保留事件元数据。
        event.remove(List.of("attributes", "measurements", "schemaVersion", "eventType"));
        event.set("group", mapper.valueToTree(detail.group()));
        if (detail.group() != null) event.put("fingerprint", detail.group().fingerprint());
        var snapshot = new Snapshot(event); // 主线程和可选信息。
        ObjectNode main = mapper.valueToTree(detail.anr()); // 单独移除大分区。
        snapshot.diagnostics(main.path("diagnostics"));
        main.remove(List.of("diagnostics", "anrInfo", "trace"));
        snapshot.sections.put("dispatch-timeline", main.remove("dispatchTimeline"));
        main.set("mainThreadJava", mapper.valueToTree(detail.mainThreadJava()));
        snapshot.add("anr-main-stack", "anr", main);
        var info = detail.anr().anrInfo(); // 仅真实文本可引用。
        if (info != null && info.text() != null && !info.text().isBlank()) snapshot.add("anr-info", "text", info);
        var trace = detail.anr().trace(); // 系统现场。
        snapshot.sections.put("trace", trace == null || trace.text() == null || trace.text().isBlank() ? null :
                mapper.createObjectNode().set("trace", mapper.valueToTree(trace)).set("traceJava", mapper.valueToTree(detail.traceJava())));
        return snapshot;
    }

    /** 使用已解码的调用树和栈字典，切片按需读取。 */
    private Snapshot jank(UUID appId, String id) {
        var detail = janks.event(appId, id); // 已归组的卡顿。
        if (detail == null) throw missing();
        ObjectNode event = mapper.valueToTree(detail); // 元数据副本。
        var snapshot = new Snapshot(event); // 卡顿投影。
        ObjectNode tree = (ObjectNode) event.remove("analysis"); // 调用树及覆盖率。
        tree.set("criticalPath", event.remove("criticalPath"));
        event.remove("jank");
        snapshot.sections.put("sample-slices", tree.remove("sampleSlices"));
        snapshot.add("jank-call-tree", "call_tree", tree);
        return snapshot;
    }

    /** 一份报告允许零条或多条路径，不推断单一指纹。 */
    private Snapshot memoryReport(UUID appId, String id) {
        var detail = memory.report(appId, id); // 查询接口按应用隔离。
        if (detail == null) throw missing();
        ObjectNode event = mapper.valueToTree(detail); // 报告不自带应用 ID。
        event.put("appId", appId.toString());
        var snapshot = new Snapshot(event); // 内存投影。
        var raw = event.path("report"); // 保留原文供按需脱敏。
        event.remove("report");
        var paths = mapper.createObjectNode(); // 全部解析路径和触发信息。
        for (String key : List.of("paths", "scene", "dumpReason", "processName")) paths.set(key, event.remove(key));
        snapshot.add("memory-leak-paths", "paths", paths);
        snapshot.sections.put("running-info", raw.path("runningInfo"));
        snapshot.sections.put("threads", raw.path("runningInfo").path("threadList"));
        snapshot.sections.put("leak-objects", raw.path("leakObjects"));
        snapshot.sections.put("class-infos", raw.path("classInfos"));
        snapshot.sections.put("raw-report", raw);
        return snapshot;
    }
}
