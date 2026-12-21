package com.shanshui.apmserver.memory.internal.domain;

import com.shanshui.apmserver.platform.api.AnalysisDeviceKey;
import java.util.UUID;

/** 匹配摘要只用于内部等值比较，展示始终使用原脱敏流程。 */
public record MemoryDimensions(String version, String model) {
    /** 在展示脱敏前计算，字段和应用域相互隔离。 */
    public static MemoryDimensions of(AnalysisDeviceKey key, UUID app, String version, String model) {
        return new MemoryDimensions(hash(key, app, "version", version), hash(key, app, "model", model));
    }

    /** 空值不生成摘要，禁止将缺失值当成真实维度。 */
    private static String hash(AnalysisDeviceKey key, UUID app, String field, String value) {
        // 末尾加固定分隔符，通用摘要函数内部的 trim 不会改变维度内容。
        String clean = normalized(value);
        return clean == null ? null : key.hash("memory:v1:" + app + ":" + field + ":" + clean + ":");
    }

    /** 历史行仅比较可辨识的展示值。 */
    public static boolean matches(String expected, String digest, String actual, String stored) {
        return expected == null || (stored == null ? actual != null && expected.equals(normalized(actual))
                : stored.equals(digest));
    }

    /** 避免调试输出包含内部摘要。 */
    @Override public String toString() { return "MemoryDimensions[hidden]"; }

    /** 限定 ASCII 空格、制表符及换行等六种首尾空白。 */
    public static String normalized(String value) {
        if (value == null) return null;
        // 按两端线性扫描，避免长报告维度触发正则回溯。
        int start = 0;
        int end = value.length();
        while (start < end && whitespace(value.charAt(start))) start++;
        while (end > start && whitespace(value.charAt(end - 1))) end--;
        return start == end ? null : value.substring(start, end);
    }

    /** 与 ClickHouse 显式指定的字符集合保持一致。 */
    private static boolean whitespace(char ch) {
        return ch == ' ' || ch >= 9 && ch <= 13;
    }
}
