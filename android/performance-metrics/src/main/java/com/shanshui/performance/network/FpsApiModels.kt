package com.shanshui.performance.network

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.annotations.JsonAdapter
import java.lang.reflect.Type

/** FPS 指标批次请求；与 Crash 事件使用独立类型，避免 eventType 载荷混用。 */
internal data class FpsBatchRequest(
    val requestId: String,
    val events: List<FpsMetricEvent>,
)

/** 服务端 frame_scene_summary v2 的公共事件信封。 */
internal data class FpsMetricEvent(
    val schemaVersion: Int,
    val eventId: String,
    val eventType: String,
    val occurredAt: Long,
    val sessionId: String,
    /** 当前 Android 进程的稳定身份，服务端要求为 UUID v4。 */
    val processId: String,
    val anonymousDeviceId: String,
    val packageName: String,
    val appVersion: String,
    val versionCode: Int,
    val buildId: String,
    val environment: String,
    val channel: String,
    val osVersion: String,
    val deviceModel: String,
    val networkType: String? = null,
    val frameSceneSummary: FrameSceneSummaryPayload? = null,
    /** 挂起区间与场景帧互斥。 */
    val foregroundSuspensionSummary: SuspensionPayload? = null,
) {
    init { require(validPayload()) }

    /** Gson 可能绕过构造方法，恢复时再次核对。 */
    fun validPayload(): Boolean = when (eventType) {
        "frame_scene_summary" -> frameSceneSummary != null && foregroundSuspensionSummary == null
        "foreground_suspension_summary" -> frameSceneSummary == null && foregroundSuspensionSummary?.valid() == true
        else -> false
    }
}

/** 仅发送区间，服务端按设备日计算挂起率。 */
internal data class SuspensionPayload(
    /** 前台覆盖毫秒。 */ val foregroundDurationMs: Long,
    /** 封顶后的完整慢帧毫秒。 */ val suspensionDurationMs: Long,
    /** 保留全部慢帧次数。 */ val suspensionCount: Int,
    /** 固定阈值。 */ val thresholdMs: Int = 200,
    /** 区别于帧间隔算法。 */ val algorithmVersion: String = "frame-metrics-v1",
) {
    /** 防止损坏的队列数据被当作零样本。 */
    fun valid() = algorithmVersion == "frame-metrics-v1" && thresholdMs == 200 &&
        foregroundDurationMs in 1..86_400_000L && suspensionDurationMs in 0..foregroundDurationMs &&
        suspensionCount >= 0 && (suspensionCount == 0) == (suspensionDurationMs == 0L)
}

/** 服务端 frame_scene_summary v2 的专用载荷。 */
internal data class FrameSceneSummaryPayload(
    val scene: String,
    val algorithmVersion: String,
    val activeDurationMs: Long,
    val uiRefreshFrameCount: Long,
    val refreshRateHz: Double,
    val normalizedFps60: Double,
    val frameDurationHistogram: Map<String, Int>? = null,
)

/** FPS 批次响应；字段与服务端批量接收契约保持一致。 */
internal data class FpsBatchResponse(
    val requestId: String? = null,
    /** 新接收数，缺失时整批重试。 */ val accepted: Int? = null,
    /** 按原始索引去重的拒绝数，缺失时整批重试。 */ val rejected: Int? = null,
    /** 重复确认数，缺失时整批重试。 */ val duplicate: Int? = null,
    val retryable: Boolean = false,
    val retryAfterSeconds: Long? = null,
    val errors: List<FpsBatchError?>? = emptyList(),
)

/** FPS 批次中的单事件错误。 */
internal data class FpsBatchError(
    val index: Int? = null,
    val eventId: String? = null,
    val code: String? = null,
    val message: String? = null,
    /** 缺失时不能推定为永久拒绝。 */
    @field:JsonAdapter(MetricRetryFlag::class)
    val retryable: Boolean? = null,
)

/** Gson 默认会将任意非 true 的字符串转为 false。只有原生布尔值可决定是否永久隔离。 */
internal class MetricRetryFlag : JsonDeserializer<Boolean?> {
    /** 无法判定时交给回执完整性校验保留整批。 */
    override fun deserialize(json: JsonElement, type: Type, context: JsonDeserializationContext): Boolean? =
        if (json.isJsonPrimitive && json.asJsonPrimitive.isBoolean) json.asBoolean else null
}
