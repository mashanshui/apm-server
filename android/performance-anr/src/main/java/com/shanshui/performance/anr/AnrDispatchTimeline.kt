package com.shanshui.performance.anr

import com.google.gson.annotations.SerializedName

/** 一次 ANR 采样所观察到的主线程消息调度。 */
data class AnrDispatchTimeline(
    /** 调度现场的采集状态。 */ @SerializedName("status") val status: String,
    /** 已知缺口或不可用的受控原因。 */ @SerializedName("reasons") val reasons: List<String> = emptyList(),
    /** 历史是否因条数或字节预算被裁剪。 */ @SerializedName("truncated") val truncated: Boolean = false,
    /** 现场采样时的 Unix 毫秒。 */ @SerializedName("capturedAt") val capturedAt: Long? = null,
    /** 采样前已完成的调度记录。 */ @SerializedName("history") val history: List<AnrDispatchRecord> = emptyList(),
    /** 采样时正在执行的消息。 */ @SerializedName("running") val running: AnrDispatchRecord? = null,
)

/** 一条调度记录的相对采样点时间与计量结果。 */
data class AnrDispatchRecord(
    /** 记录类型。 */ @SerializedName("type") val type: String,
    /** 开始时间相对采样点的微秒数。 */ @SerializedName("startOffsetUs") val startOffsetUs: Long,
    /** 已完成记录的结束时间相对采样点的微秒数。 */ @SerializedName("endOffsetUs") val endOffsetUs: Long? = null,
    /** 消息执行或无调度间隔的实际耗时，单位微秒。 */ @SerializedName("wallTimeUs") val wallTimeUs: Long,
    /** 已完成消息的主线程 CPU 耗时，无法读取时为空。 */ @SerializedName("cpuTimeMs") val cpuTimeMs: Long? = null,
    /** 记录包含的消息数。 */ @SerializedName("count") val count: Int,
    /** 可识别的 Handler 类名。 */ @SerializedName("handler") val handler: String? = null,
    /** 可识别的 Callback 类名。 */ @SerializedName("callback") val callback: String? = null,
)
