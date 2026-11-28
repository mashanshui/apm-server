package com.shanshui.performance.anr

import com.google.gson.GsonBuilder
import com.shanshui.performance.diagnostics.DiagnosticSanitizer

/** 在报告线程清理标识，并按实际 JSON 字节控制调度分区。 */
internal object AnrDispatchBudget {
    /** 与 ANR 上传载荷一致的 JSON 编码方式。 */
    private val gson = GsonBuilder().disableHtmlEscaping().create()
    /** 服务端允许的调度分区字节上限。 */
    private const val MAX_BYTES = 16 * 1024
    /** 单个消息类名的最大字符数。 */
    private const val MAX_IDENTIFIER_CHARS = 256

    /** 先清理所有标识，再从最早记录开始裁剪，保留执行中消息。 */
    fun sanitizeAndFit(timeline: AnrDispatchTimeline): AnrDispatchTimeline {
        /** 标识长度限制导致信息缺失时需要展示截断状态。 */
        var identifiersTruncated = false
        /** 清理一条记录中的可识别标识。 */
        fun clean(record: AnrDispatchRecord): AnrDispatchRecord {
            val handler = record.handler?.let { DiagnosticSanitizer.sanitizeWithStatus(it, MAX_IDENTIFIER_CHARS) }
            val callback = record.callback?.let { DiagnosticSanitizer.sanitizeWithStatus(it, MAX_IDENTIFIER_CHARS) }
            identifiersTruncated = identifiersTruncated || handler?.truncated == true || callback?.truncated == true
            return record.copy(handler = handler?.value, callback = callback?.value)
        }
        /** 报告中只保留清理后的新对象。 */
        var bounded = timeline.copy(history = timeline.history.map(::clean), running = timeline.running?.let(::clean))
        if (identifiersTruncated) bounded = markSizeLimit(bounded)
        while (jsonBytes(bounded) > MAX_BYTES) {
            bounded = trimOldest(bounded) ?: error("ANR dispatch core exceeds partition budget")
        }
        return bounded
    }

    /** 为整体事件预算移除最旧历史，最后才移除执行中消息的可选标识。 */
    fun trimOldest(timeline: AnrDispatchTimeline): AnrDispatchTimeline? {
        if (timeline.history.isNotEmpty()) return markSizeLimit(timeline.copy(history = timeline.history.drop(1)))
        val running = timeline.running ?: return null
        if (running.handler == null && running.callback == null) return null
        return markSizeLimit(timeline.copy(running = running.copy(handler = null, callback = null)))
    }

    /** 保留已有缺口原因并标识因字节预算导致的裁剪。 */
    private fun markSizeLimit(timeline: AnrDispatchTimeline): AnrDispatchTimeline = timeline.copy(
        status = "partial",
        reasons = (timeline.reasons + "size_limit").distinct(),
        truncated = true,
    )

    /** 统计序列化后的 UTF-8 字节，包括字符转义。 */
    private fun jsonBytes(value: Any): Int = gson.toJson(value).toByteArray(Charsets.UTF_8).size
}
