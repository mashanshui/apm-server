package com.shanshui.apmserver.memory.internal.persistence;

/** 峰值历史列与报告标量列共用的匹配规则。 */
final class MemoryDimensionSql {
    /** 工具类不允许实例化。 */
    private MemoryDimensionSql() { }

    /** 只传入内部固定列名。ClickHouse 默认 trimBoth 仅移除空格。 */
    static String normalized(String column) {
        return "trimBoth(" + column + ", ' \\t\\n\\r\\x0B\\x0C')";
    }
}
