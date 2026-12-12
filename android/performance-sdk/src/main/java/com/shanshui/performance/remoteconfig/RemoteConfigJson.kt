package com.shanshui.performance.remoteconfig

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.shanshui.performance.memory.leak.MemoryLeakConfig
import java.io.StringReader
import java.math.BigDecimal

/** 对远程配置响应和缓存执行相同的严格 JSON 字段、类型与范围校验。 */
internal object RemoteConfigJson {
    /** 远程配置最大字节数，防止异常响应或缓存占用无限内存。 */
    const val MAX_BYTES = 64 * 1024L

    /** 仅在校验成功后用于构造现有 DTO。 */
    private val gson = Gson()

    /** 允许的六个配置模块。 */
    private val sections = setOf("crash", "anr", "jank", "fps", "memory", "memoryLeak")

    /** 每个布尔字段的完整路径。 */
    private val booleanFields = setOf(
        "crash.enabled", "crash.nativeEnabled", "anr.enabled", "anr.uploadEnabled",
        "jank.enabled", "jank.foregroundOnly", "jank.enableSyncSampling", "jank.enableAsyncSampling",
        "jank.enableJniHook", "jank.enableObjectAllocation", "jank.enableWakeup", "jank.enableRusage",
        "jank.enableStackCaptureStats", "fps.enabled", "memory.enabled", "memoryLeak.enabled",
        "memoryLeak.enableHprofDumpAnalysis",
    )

    /** 整数字段及其与服务端一致的闭区间。 */
    private val integerRanges = mapOf(
        "crash.uploadIntervalMillis" to 1_000L..3_600_000L,
        "crash.batchSize" to 1L..50L,
        "anr.uploadIntervalMillis" to 1_000L..3_600_000L,
        "jank.minSampleIntervalMillis" to 5L..60_000L,
        "jank.asyncSampleIntervalMillis" to 10L..60_000L,
        "jank.uploadIntervalMillis" to 1_000L..3_600_000L,
        "fps.snapshotIntervalMillis" to 1_000L..300_000L,
        "fps.uploadIntervalMillis" to 1_000L..3_600_000L,
        "fps.batchSize" to 1L..50L,
        "memory.foregroundSamplingIntervalMillis" to 1_000L..300_000L,
        "memory.backgroundSamplingIntervalMillis" to 5_000L..600_000L,
        "memory.uploadIntervalMillis" to 1_000L..3_600_000L,
        "memory.batchSize" to 1L..50L,
        "memoryLeak.threadThreshold" to 10L..2_000L,
        "memoryLeak.fdThreshold" to 50L..4_096L,
        "memoryLeak.maxOverThresholdCount" to 1L..20L,
        "memoryLeak.analysisMaxTimesPerVersion" to 1L..100L,
        "memoryLeak.analysisPeriodPerVersionMillis" to 3_600_000L..MemoryLeakConfig.MAX_ANALYSIS_PERIOD_MILLIS,
        "memoryLeak.loopIntervalMillis" to 1_000L..300_000L,
    )

    /** 浮点字段及其与服务端一致的闭区间。 */
    private val decimalRanges = mapOf(
        "anr.sampleRate" to 0.0..1.0,
        "jank.sampleRate" to 0.0..1.0,
        "fps.sampleRate" to 0.0..1.0,
        "memory.sampleRate" to 0.0..1.0,
        "memoryLeak.sampleRate" to 0.0..1.0,
        "memoryLeak.heapThreshold" to 0.5..0.98,
    )

    /** 校验服务端响应后构造 DTO。 */
    fun parseResponse(raw: String): ClientRemoteConfigDto {
        /** 按原始类型读取的响应对象。 */
        val root = parseObject(raw)
        validateEnvelope(root, cached = false)
        return gson.fromJson(root, ClientRemoteConfigDto::class.java)
    }

    /** 校验缓存格式和内容后构造 DTO。 */
    fun parseCache(raw: String): CachedRemoteConfig {
        /** 按原始类型读取的缓存对象。 */
        val root = parseObject(raw)
        validateEnvelope(root, cached = true)
        return gson.fromJson(root, CachedRemoteConfig::class.java)
    }

    /** 使用严格 JSON 读取器保留数值类型，并拒绝重复键和过深的对象。 */
    private fun parseObject(raw: String): JsonObject {
        JsonReader(StringReader(raw)).use { reader ->
            @Suppress("DEPRECATION")
            reader.isLenient = false
            /** 解析后的根对象。 */
            val root = readObject(reader, depth = 1)
            require(reader.peek() == JsonToken.END_DOCUMENT) { "JSON 包含多余内容" }
            return root
        }
    }

    /** 读取单个 JSON 对象；配置协议不包含数组。 */
    private fun readObject(reader: JsonReader, depth: Int): JsonObject {
        require(depth <= 3) { "JSON 嵌套层级过深" }
        /** 当前层级的字段集合。 */
        val result = JsonObject()
        reader.beginObject()
        while (reader.hasNext()) {
            /** 保留原始字段名，用于检查重复键。 */
            val name = reader.nextName()
            require(!result.has(name)) { "JSON 包含重复字段" }
            /** 根据 JSON 原始类型读取的字段值。 */
            val value: JsonElement = when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> readObject(reader, depth + 1)
                JsonToken.STRING -> JsonPrimitive(reader.nextString())
                JsonToken.NUMBER -> JsonPrimitive(JsonNumber(reader.nextString()))
                JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
                else -> throw IllegalArgumentException("JSON 字段类型不受支持")
            }
            result.add(name, value)
        }
        reader.endObject()
        return result
    }

    /** 校验版本、默认态与自定义配置结构。 */
    private fun validateEnvelope(root: JsonObject, cached: Boolean) {
        /** 服务端响应与本地缓存分别允许的包装字段。 */
        val allowed = if (cached) setOf("schemaFormat", "version", "customized", "config")
        else setOf("version", "customized", "config")
        require(root.keySet().all { it in allowed }) { "配置响应包含未知字段" }
        if (cached) {
            require(integerValue(root.get("schemaFormat")) == CachedRemoteConfig.CURRENT_SCHEMA_FORMAT.toLong()) {
                "缓存格式版本无效"
            }
        }
        /** 单调递增的服务端配置版本。 */
        val version = integerValue(root.get("version"))
        require(version != null && version >= 0L) { "配置版本无效" }
        /** 服务端声明的默认态或自定义态。 */
        val customized = root.get("customized")
        require(customized != null && customized.isJsonPrimitive && customized.asJsonPrimitive.isBoolean) {
            "配置状态必须为布尔值"
        }
        /** 仅自定义态携带的模块覆盖字段。 */
        val config = root.get("config")
        if (customized.asBoolean) {
            require(version > 0L && config != null && config.isJsonObject) { "自定义配置无效" }
            validateSections(config.asJsonObject)
        } else {
            require(config == null || config.isJsonNull || (config.isJsonObject && config.asJsonObject.size() == 0)) {
                "默认态不能包含覆盖字段"
            }
        }
    }

    /** 校验所有出现的模块和字段，未提供的字段继续沿用宿主配置。 */
    private fun validateSections(config: JsonObject) {
        // 模块名和字段名必须均在协议声明中。
        for ((section, sectionValue) in config.entrySet()) {
            require(section in sections && sectionValue.isJsonObject) { "配置模块无效" }
            for ((field, value) in sectionValue.asJsonObject.entrySet()) {
                /** 对应服务端校验规则的完整路径。 */
                val path = "$section.$field"
                when {
                    path in booleanFields -> require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) {
                        "$path 必须为布尔值"
                    }
                    path in integerRanges -> {
                        /** 只接受整数字面量并验证数值范围。 */
                        val number = integerValue(value)
                        require(number != null && number in integerRanges.getValue(path)) { "$path 必须为范围内的整数" }
                    }
                    path in decimalRanges -> {
                        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "$path 必须为数值" }
                        /** 用于范围与有限性检查的浮点值。 */
                        val number = value.asDouble
                        require(number.isFinite() && number in decimalRanges.getValue(path)) { "$path 超出范围" }
                    }
                    else -> throw IllegalArgumentException("配置包含未知字段：$path")
                }
            }
        }
    }

    /** 只接受 JSON 整数，不将字符串、小数或指数形式静默转换为整数。 */
    private fun integerValue(value: JsonElement?): Long? {
        if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
        /** 未经数值转换的 JSON 原始字面量。 */
        val text = value.asString
        if (!INTEGER_PATTERN.matches(text)) return null
        return text.toLongOrNull()
    }

    /** 保留 JSON 数值原文，使整数校验能够识别小数和指数写法。 */
    private class JsonNumber(
        /** 未经数值转换的 JSON 原文。 */
        private val text: String,
    ) : Number() {
        /** 使用十进制解析，避免中间浮点转换丢失整数精度。 */
        private val value = BigDecimal(text)

        /** 返回字节形式。 */
        override fun toByte(): Byte = value.toByte()
        /** 返回字符形式。 */
        @Suppress("OVERRIDE_DEPRECATION")
        override fun toChar(): Char = value.toInt().toChar()
        /** 返回双精度形式。 */
        override fun toDouble(): Double = value.toDouble()
        /** 返回单精度形式。 */
        override fun toFloat(): Float = value.toFloat()
        /** 返回整数形式。 */
        override fun toInt(): Int = value.toInt()
        /** 返回长整数形式。 */
        override fun toLong(): Long = value.toLong()
        /** 返回短整数形式。 */
        override fun toShort(): Short = value.toShort()
        /** 返回原始数值字面量。 */
        override fun toString(): String = text
    }

    /** JSON 整数格式。 */
    private val INTEGER_PATTERN = Regex("-?(0|[1-9][0-9]*)")
}
