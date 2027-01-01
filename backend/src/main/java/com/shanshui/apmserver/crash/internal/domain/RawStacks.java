package com.shanshui.apmserver.crash.internal.domain;

import com.shanshui.apmserver.telemetry.api.StackFrame;
import java.util.List;

/** 脱敏原始栈只随事实写入和单事件详情读取。 */
public record RawStacks(
        /** JVM 异常链或 Native 关联 Java 帧。 */ String main,
        /** 按 Java ID 保存的线程帧。 */ String threads) {
    /** 历史事件和启动事件没有副本。 */
    public static final RawStacks EMPTY = new RawStacks("", "");

    /** 同名线程按身份区分。 */
    public record ThreadFrames(/** 线程身份。 */ String javaId, /** 原始帧。 */ List<StackFrame> frames) { }
}
