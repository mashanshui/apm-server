package com.shanshui.apmserver.anr.internal.domain;

import com.shanshui.apmserver.anr.api.AnrGrouping;
import com.shanshui.apmserver.anr.api.AnrJavaView;
import tools.jackson.databind.json.JsonMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/** 只保留主线程关键调用的不可逆指纹和安全展示名。 */
public record AnrGroup(String fingerprint, String fingerprintVersion, String summary) {
    /** 公开状态由版本唯一决定。 */
    public AnrGrouping response() {
        // 未补算数据不能作为合法问题公开。
        String status = switch (fingerprintVersion) {
            case "anr-v1" -> "formal";
            case "anr-tmp-v1" -> "temporary";
            case "anr-single-v1" -> "single";
            default -> throw new IllegalStateException("ANR 归组未完成");
        };
        return new AnrGrouping(fingerprint, fingerprintVersion, status, summary);
    }

    /** 固定数组编码，不受应用序列化选项影响。 */
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** 完整帧，使用占有量词限制深栈回溯。 */
    private static final Pattern FRAME = Pattern.compile(
            "(?:at\\s+)?([\\p{L}\\p{N}_$]++(?:\\.[\\p{L}\\p{N}_$<>]++)++)\\([^()\\r\\n]++\\)");
    /** 系统调用不参与归组。 */
    private static final List<String> SYSTEM = List.of("android.", "com.android.", "java.", "javax.", "dalvik.", "sun.");

    /** 同步填充在线写入与离线补算的归组列。 */
    public void project(Map<String, Object> row) {
        row.put("fingerprint", fingerprint);
        row.put("fingerprint_version", fingerprintVersion);
        row.put("summary", summary);
    }

    /** 无关键帧时只使用事件身份。 */
    public static AnrGroup base(UUID app, String id, String version, Integer code, String build, String stack) {
        // 原始残行可跳过。
        var frames = extract(stack, false);
        return frames.isEmpty() ? create("anr-single-v1", app, frames, id)
                : create("anr-tmp-v1", app, frames, version, code, build);
    }

    /** 仅允许无歧义、完整成功的主线程视图覆盖基础归组。 */
    public static Optional<AnrGroup> restored(UUID app, String section, AnrJavaView view) {
        if (!"main".equals(section) || view == null || !"symbolicated".equals(view.status())) return Optional.empty();
        // 不认识的候选格式同样拒绝，避免误合并。
        var frames = extract(view.text(), true);
        return frames.isEmpty() ? Optional.empty() : Optional.of(create("anr-v1", app, frames));
    }

    /** 按栈顶顺序保留五帧，仍检查后续候选标记。 */
    private static List<String> extract(String stack, boolean strict) {
        // 有序关键帧。
        var frames = new ArrayList<String>(5);
        if (stack == null) return frames;
        for (String line : stack.lines().toList()) {
            if (line.isBlank()) continue;
            // 只捕获类与方法。
            var match = FRAME.matcher(line.strip());
            if (!match.matches()) {
                if (strict) return List.of();
                continue;
            }
            // 不带源文件的调用名。
            String call = match.group(1);
            if (frames.size() < 5 && SYSTEM.stream().noneMatch(call::startsWith)) frames.add(call);
        }
        return frames;
    }

    /** 用 UTF-8 数组编码消除分隔符歧义。 */
    private static AnrGroup create(String version, UUID app, List<String> frames, Object... scope) {
        try {
            // 摘要不包含文件或任意现场文本。
            String title = frames.isEmpty() ? "缺少有效主线程关键帧" : frames.getFirst();
            // 明确区分空值与空字符串。
            byte[] bytes = JSON.writeValueAsBytes(List.of(version, app, Arrays.asList(scope), frames));
            return new AnrGroup(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
                    version, title.substring(0, title.offsetByCodePoints(0, Math.min(256, title.codePointCount(0, title.length())))));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("无法计算 ANR 指纹", unavailable);
        }
    }
}
