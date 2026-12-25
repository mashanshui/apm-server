package com.shanshui.apmserver.identity.internal.security;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** 长密码先转成定长输入，再用独立盐的 BCrypt，避免截断或拒绝多字节密码。 */
public final class AccountPasswordEncoder implements PasswordEncoder {
    /** 区分长密码和直接输入的摘要文本。 */
    private static final String PREFIX = "{bcrypt-sha384}";
    /** 现有账号使用的编码器。 */
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();

    /** 保留原有短密码格式。 */
    @Override
    public String encode(CharSequence raw) {
        // 长度按 UTF-8 字节计算。
        byte[] bytes = raw.toString().getBytes(StandardCharsets.UTF_8);
        return bytes.length > 72 ? PREFIX + bcrypt.encode(digest(bytes)) : bcrypt.encode(raw);
    }

    /** 格式必须和输入长度一致。 */
    @Override
    public boolean matches(CharSequence raw, String encoded) {
        if (raw == null || encoded == null) return false;
        // 仅对带标记的摘要执行预处理。
        byte[] bytes = raw.toString().getBytes(StandardCharsets.UTF_8);
        if (encoded.startsWith(PREFIX)) {
            return bytes.length > 72 && bcrypt.matches(digest(bytes), encoded.substring(PREFIX.length()));
        }
        return bytes.length <= 72 && bcrypt.matches(raw, encoded);
    }

    /** 转为 64 个 ASCII 字符。 */
    private String digest(byte[] bytes) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-384").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
