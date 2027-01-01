package com.shanshui.apmserver.agent.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 版本 6 报告过期后仅展示元数据，可挂接多条后续修复记录。 */
public record AnalysisReportView(
        /** 唯一报告。 */ UUID reportId,
        /** 所属应用。 */ UUID appId,
        /** 事件类型。 */ String eventType,
        /** 所属事件。 */ String eventId,
        /** 来源名称。 */ String tokenName,
        /** 原始提交时间。 */ Instant createdAt,
        /** 正文版本。 */ int schemaVersion,
        /** 证据标识。 */ UUID evidenceId,
        /** 证据摘要。 */ String evidenceSha256,
        /** 结果摘要。 */ String resultSha256,
        /** 结论类型。 */ String conclusion,
        /** 修改状态。 */ String repairStatus,
        /** 验证状态。 */ String verificationStatus,
        /** 是否超过保留期。 */ boolean contentExpired,
        /** 网页可读的未过期报告。 */ JsonNode result,
        /** 按时间倒序挂接的后续修复与验证记录。 */ List<AnalysisRepairView> repairs) {

    /**
     * 构造附带挂接修复列表的新报告视图，保持主记录字段不变。
     *
     * @param attachedRepairs 已按时间倒序排列的修复记录
     * @return 带修复记录列表的报告视图
     */
    public AnalysisReportView withRepairs(List<AnalysisRepairView> attachedRepairs) {
        return new AnalysisReportView(reportId, appId, eventType, eventId, tokenName, createdAt, schemaVersion,
                evidenceId, evidenceSha256, resultSha256, conclusion, repairStatus, verificationStatus,
                contentExpired, result, attachedRepairs == null ? List.of() : List.copyOf(attachedRepairs));
    }
}
