package com.shanshui.apmserver.agent.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;

/** 挂接到既有分析报告下的本地修复与验证记录，固定协议版本 6。 */
public record AnalysisRepairResult(
        /** 当前唯一写入版本。 */ @Min(6) @Max(6) int schemaVersion,
        /** 所挂接的主分析报告标识。 */ @NotNull UUID reportId,
        /** 事件类型。 */ @NotBlank String eventType,
        /** 所属事件标识。 */ @NotBlank @Size(max = 128) String eventId,
        /** 本次本地修复与验证的简短概述。 */ @NotBlank @Size(max = 4000) String summary,
        /** 工具执行来源，宿主名称只作自报。 */ @NotNull @Valid AnalysisResult.Execution execution,
        /** 宿主自报修改事实，不允许为未请求状态。 */ @NotNull @Valid AnalysisResult.Repair repair,
        /** 宿主实际命令的有限自报结果。 */ @NotNull @Valid AnalysisResult.Verification verification) {}
