package com.shanshui.apmserver.crash.internal.domain;

import com.shanshui.apmserver.telemetry.api.EventMetadata;

/** 当前事实关联的一份完整逻辑状态，详情额外携带事实层原始栈。 */
public record CrashEvent(
        /** 不变事件事实。 */ EventMetadata metadata,
        /** 不变 Crash 类型。 */ String crashKind,
        /** 不变致命资格。 */ boolean fatal,
        /** 同版本堆栈、归组和来源。 */ CrashState state,
        /** 不可变的非堆栈诊断上下文。 */ String diagnosticsPayload,
        /** 事实层原始栈。 */ RawStacks rawStacks) implements CrashStoredSignal {
    /** 列表和历史事件无需加载原始栈。 */
    public CrashEvent(EventMetadata metadata, String crashKind, boolean fatal, CrashState state, String diagnosticsPayload) {
        this(metadata, crashKind, fatal, state, diagnosticsPayload, RawStacks.EMPTY);
    }

    /** 构造不含诊断的既有事件。 */
    public CrashEvent(EventMetadata metadata, String crashKind, boolean fatal, CrashState state) {
        this(metadata, crashKind, fatal, state, "");
    }
    /** 空诊断使用数据库默认语义。 */
    public CrashEvent { diagnosticsPayload = diagnosticsPayload == null ? "" : diagnosticsPayload; }
    /** 当前异常类型。 */
    public String exceptionType() { return state.exceptionType(); }
    /** 当前归组。 */
    public String fingerprint() { return state.fingerprint(); }
    /** 当前指纹算法。 */
    public String fingerprintVersion() { return state.fingerprintVersion(); }
    /** 持久化处理状态。 */
    public String symbolicationStatus() { return state.status(); }
}
