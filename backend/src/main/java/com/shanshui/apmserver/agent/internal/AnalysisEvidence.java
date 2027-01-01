package com.shanshui.apmserver.agent.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** 仅选取必要单事件信息，形成有界且脱敏的不可变 JSON 材料。 */
public final class AnalysisEvidence {
    /** 消息中明确标记的凭据值。 */
    private static final Pattern SECRET = Pattern.compile("(?i)((?:api|app)[_-]?key|token|password|secret|authorization)\\s*[:=]\\s*(?:Bearer\\s+)?[^\\s,;]+");
    /** 日志中未显式标记的应用凭据。 */
    private static final Pattern TOKEN = Pattern.compile("(?i)apm_(?:qt|aw|ak)_[a-z0-9_-]+|Bearer\\s+[^\\s,;]+");
    /** 从词边界识别常见邮箱；占有量词避免长非邮箱文本引发平方级回溯。 */
    private static final Pattern EMAIL = Pattern.compile("(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]++@[A-Za-z0-9-]++(?:\\.[A-Za-z0-9-]++)++");

    /** 工具类不接受实例化。 */
    private AnalysisEvidence() {}

    /** 用发送原文的 UTF-8 字节计算 SHA-256；JSONB 另保存原文以避免重排影响摘要。 */
    public static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 不可用", failure);
        }
    }

    /** 尽量减少明确凭据与邮箱外发，不声称能识别任意自然语言秘密。 */
    static String redact(String text) {
        if (text == null) return null;
        return EMAIL.matcher(SECRET.matcher(TOKEN.matcher(text).replaceAll("[REDACTED]")).replaceAll("$1=[REDACTED]")).replaceAll("[EMAIL_REDACTED]");
    }
}
