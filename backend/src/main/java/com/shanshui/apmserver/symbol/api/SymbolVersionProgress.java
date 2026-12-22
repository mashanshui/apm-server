package com.shanshui.apmserver.symbol.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.shanshui.apmserver.crash.api.CrashSymbolicationWork;

/** 单个应用版本的 JVM 与 Native 后台符号化进展汇总。 */
public record SymbolVersionProgress(
        /** 应用版本原值。 */ String appVersion,
        /** 同版本 JVM 本轮还原进展。 */ CrashSymbolicationWork.Progress jvm,
        /** 同版本 Native 本轮还原进展。 */ @JsonProperty("native") CrashSymbolicationWork.NativeProgress nativeProgress) {
}
