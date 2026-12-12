package com.shanshui.performance.core

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * 基于持久化匿名设备标识与模块名的确定性采样器。
 * 保证同一设备在采样率不变时命中稳定，且调高采样率时满足单调扩量。
 */
object DeterministicSampler {

    /** 64 位无符号最大值 + 1，用于将哈希映射到 [0.0, 1.0)。 */
    private const val UNSIGNED_LONG_RANGE = 18446744073709551616.0

    /**
     * 计算当前设备与模块是否命中给定采样率。
     *
     * @param anonymousDeviceId 持久化匿名设备标识
     * @param moduleName 功能模块名（作为哈希盐，避免多模块永远命中同一批设备）
     * @param sampleRate 采样率，范围 [0.0, 1.0]
     * @return 是否命中采样
     */
    fun shouldSample(anonymousDeviceId: String, moduleName: String, sampleRate: Double): Boolean {
        require(anonymousDeviceId.isNotBlank()) { "anonymousDeviceId must not be blank" }
        require(moduleName.isNotBlank()) { "moduleName must not be blank" }
        require(!sampleRate.isNaN() && sampleRate in 0.0..1.0) {
            "sampleRate must be between 0.0 and 1.0"
        }
        if (sampleRate <= 0.0) return false
        if (sampleRate >= 1.0) return true
        return bucketOf(anonymousDeviceId, moduleName) < sampleRate
    }

    /**
     * 计算设备与模块组合的归一化哈希桶值，范围 [0.0, 1.0)。
     *
     * @param anonymousDeviceId 持久化匿名设备标识
     * @param moduleName 模块名
     * @return 归一化桶值
     */
    internal fun bucketOf(anonymousDeviceId: String, moduleName: String): Double {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$anonymousDeviceId:$moduleName".toByteArray(StandardCharsets.UTF_8))
        val rawLong = ByteBuffer.wrap(digest, 0, 8).long
        val unsignedDouble = if (rawLong >= 0L) {
            rawLong.toDouble()
        } else {
            (rawLong and Long.MAX_VALUE).toDouble() + (Long.MAX_VALUE.toDouble() + 1.0)
        }
        return unsignedDouble / UNSIGNED_LONG_RANGE
    }
}
