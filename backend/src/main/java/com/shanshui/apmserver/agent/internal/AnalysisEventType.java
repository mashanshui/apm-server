package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.platform.api.QueryValidationException;

/** 分析协议使用固定的小写路径值。 */
enum AnalysisEventType {
    CRASH("crash"), ANR("anr"), JANK("jank"), MEMORY("memory-leak");

    /** 请求路径和数据库中的稳定类型。 */
    final String value;

    /** 绑定协议取值。 */
    AnalysisEventType(String value) {
        this.value = value;
    }

    /** 旧路径与未知类型均拒绝。 */
    static AnalysisEventType parse(String value) {
        for (var type : values()) if (type.value.equals(value)) return type;
        throw new QueryValidationException("INVALID_PARAMETER", "未知分析事件类型", 400);
    }
}
