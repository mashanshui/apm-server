package com.shanshui.apmserver.issuetracking.internal.domain;

import com.shanshui.apmserver.platform.api.QueryValidationException;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** 经严格类型校验与规范化的全量提交。 */
public record IssueUpdate(long expectedVersion, String status, UUID assigneeUserId, String fixedAppVersion,
                          Long fixedVersionCode, String fixedBuildId, String note) {
    /** 只允许客户端提供业务字段，解决时间由服务端维护。 */
    private static final Set<String> FIELDS = Set.of("expectedVersion", "status", "assigneeUserId",
            "fixedAppVersion", "fixedVersionCode", "fixedBuildId", "note");

    /** 统一返回不包含原始输入的错误。 */
    public static QueryValidationException invalid() {
        return new QueryValidationException("INVALID_ISSUE_TRACKING", "问题归组、处理字段或负责人无效", 400);
    }

    /** 禁止 JSON 自动类型转换和未知字段。 */
    public static IssueUpdate parse(JsonNode body) {
        if (body == null || !body.isObject() || !FIELDS.containsAll(body.propertyNames())) {
            throw invalid();
        }
        // 版本与状态必须显式提供。
        Long expected = number(body.get("expectedVersion"));
        // 处理状态严格区分大小写。
        String status = text(body.get("status"));
        if (expected == null || expected < 0 || status == null
                || !Set.of("OPEN", "IN_PROGRESS", "RESOLVED", "IGNORED").contains(status)) {
            throw invalid();
        }
        // 拒绝 UUID.fromString 接受的缩写形式。
        String id = text(body.get("assigneeUserId"));
        if (id != null && !id.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw invalid();
        }
        // 版本码与构建共同定位修复版本。
        Long code = number(body.get("fixedVersionCode"));
        // 构建标识不能单独出现。
        String build = anchor(body.get("fixedBuildId"), 256);
        if ((code != null && code <= 0) || (build != null && code == null)) {
            throw invalid();
        }
        // 备注允许换行、回车和制表符。
        String note = text(body.get("note"));
        if (note != null) {
            if (note.codePoints().anyMatch(c -> Character.isISOControl(c) && c != 9 && c != 10 && c != 13)) {
                throw invalid();
            }
            note = note.replaceAll("(?U)^\\s+|\\s+\\z", "");
            if (note.codePointCount(0, note.length()) > 2000) {
                throw invalid();
            }
        }
        return new IssueUpdate(expected, status, id == null ? null : UUID.fromString(id),
                anchor(body.get("fixedAppVersion"), 128), code, build, "".equals(note) ? null : note);
    }

    /** 可选字符串仅接受原始文本。 */
    private static String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw invalid();
        }
        return node.stringValue();
    }

    /** 拒绝小数、字符串和溢出。 */
    private static Long number(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw invalid();
        }
        return node.longValue();
    }

    /** 保留精确匹配原文，空字符串清空。 */
    private static String anchor(JsonNode node, int max) {
        // 不悄悄裁剪构建标识。
        String value = text(node);
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (value.codePointCount(0, value.length()) > max || value.codePoints().anyMatch(Character::isISOControl)
                || value.matches("(?Us)\\s.*|.*\\s")) {
            throw invalid();
        }
        return value;
    }

    /** 仅首次进入解决态时设置时间，重复编辑保留原时间。 */
    public IssueState next(IssueState previous, Instant now) {
        // 离开解决态自动清空时间。
        Instant resolved = status.equals("RESOLVED") ? (previous.resolvedAt() == null ? now : previous.resolvedAt()) : null;
        return new IssueState(status, assigneeUserId, fixedAppVersion, fixedVersionCode, fixedBuildId, note, resolved);
    }
}
