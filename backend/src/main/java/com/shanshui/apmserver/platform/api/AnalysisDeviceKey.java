package com.shanshui.apmserver.platform.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/** 统一报告采集和设备摘要校验。 */
@Component
public class AnalysisDeviceKey {
    /** 部署级盐，仅用于内存计算。 */
    private final String salt;

    /** 绑定现有采集配置。 */
    public AnalysisDeviceKey(@Value("${apm.ingest.device-hash-salt:local-development-salt}") String salt) {
        this.salt = salt;
    }

    /** 与采集端保持相同的 UTF-8 摘要算法。 */
    public String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((salt + ":" + raw.trim()).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    /** 查询只接受已脱敏的摘要，不再执行哈希。 */
    public static String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        value = value.trim();
        if (!value.matches("[a-fA-F0-9]{64}")) throw invalid();
        return value.toLowerCase(Locale.ROOT);
    }

    /** 不回显身份原值。 */
    private static QueryValidationException invalid() {
        return new QueryValidationException("INVALID_DEVICE_ID", "设备 ID 须为 64 位十六进制", 400);
    }
}
