package com.shanshui.apmserver.agent.internal;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 挂接在分析报告下的追加修复记录视图，过期后仅保留元数据。 */
public record AnalysisRepairView(
        /** 唯一修复记录标识。 */ UUID repairId,
        /** 所挂接的主报告标识。 */ UUID reportId,
        /** 所属应用标识。 */ UUID appId,
        /** 事件类型。 */ String eventType,
        /** 所属事件标识。 */ String eventId,
        /** 提交来源 Token 名称。 */ String tokenName,
        /** 修复提交时间。 */ Instant createdAt,
        /** 正文协议版本。 */ int schemaVersion,
        /** 正文摘要哈希。 */ String resultSha256,
        /** 修改状态。 */ String repairStatus,
        /** 验证状态。 */ String verificationStatus,
        /** 正文是否已超过保留期。 */ boolean contentExpired,
        /** 网页可读的未过期修复正文。 */ JsonNode result) {}
