package com.shanshui.apmserver.jank.internal.application;

import com.shanshui.apmserver.jank.api.JankAnalysis;
import com.shanshui.apmserver.jank.api.JankCallTreeNode;
import com.shanshui.apmserver.jank.api.JankPayload;
import com.shanshui.apmserver.jank.api.JankSampleSlice;
import com.shanshui.apmserver.telemetry.api.StackFrame;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** 服务端生成的卡顿 Issue 指纹；版本值固定为 jank-v1。 */
@Service
public class JankFingerprintService {

    public static final String VERSION = "jank-v1";
    private static final int MAX_FRAMES = 8;
    private static final Pattern UUID = Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern HEX_ADDRESS = Pattern.compile("(?i)0x[0-9a-f]+");
    private static final Pattern NUMBER = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b");

    /** 维持已发布的指纹入口。 */
    public String fingerprint(java.util.UUID appId, String packageName, JankPayload payload, JankAnalysis analysis) {
        return identify(appId, packageName, payload, analysis).fingerprint();
    }

    /** 完整路径参与散列，展示字段单独限制长度。 */
    public record Identity(String fingerprint, List<String> criticalPath, String summary, String summarySource) {}

    /** 从同一条胜出路径派生稳定指纹和可安全展示的方法名。 */
    public Identity identify(java.util.UUID appId, String packageName, JankPayload payload, JankAnalysis analysis) {
        // 保留 v1 权重与并列规则，禁止展示截断进入散列。
        var winner = criticalPath(payload, analysis);
        // 原始路径仅用于散列。
        String hash = sha256(appId + "|" + packageName + "|" + normalize(payload.scene()) + "|" + winner.path());
        // 仅允许结构化标识符，拒绝动态占位符、堆栈文本和长数字串。
        var methods = displayMethods(winner.methods());
        // 展示来源按最终选中的候选确定。
        boolean application = winner.application();
        if (methods.isEmpty() && application) {
            // 只回看胜出样本中的其他帧，禁止把其他路径或展示值带入指纹。
            var others = payload.stackDictionary().get(winner.stackId()).stream()
                    .filter(frame -> frame != null && !Boolean.TRUE.equals(frame.applicationFrame()))
                    .map(frame -> normalize(frame.className()) + "#" + normalize(frame.methodName()))
                    .toList();
            methods = displayMethods(others);
            application = false;
        }
        return new Identity(hash, methods, methods.isEmpty() ? null : methods.getFirst(),
                methods.isEmpty() ? "missing" : application ? "application" : "other");
    }

    /** 展示路径只保留有界、安全的方法名。 */
    private List<String> displayMethods(List<String> names) {
        return names.stream()
                .filter(name -> name.matches("[a-z_$][a-z0-9_$.]*#[a-z_$][a-z0-9_$]*"))
                .filter(name -> !name.matches(".*(?:[0-9]{6}|[a-f0-9]{16}).*"))
                .limit(MAX_FRAMES)
                .map(name -> name.substring(0, Math.min(256, name.length()))).toList();
    }

    public String version() {
        return VERSION;
    }

    /** 按累计覆盖时长和字典序确定归组路径。 */
    private WeightedPath criticalPath(JankPayload payload, JankAnalysis analysis) {
        List<WeightedPath> paths = new ArrayList<>();
        for (JankSampleSlice slice : analysis.sampleSlices()) {
            if (!slice.covered() || slice.durationNs() <= 0) {
                continue;
            }
            if (payload.stackDictionary() == null || slice.stackId() == null) continue;
            List<StackFrame> frames = payload.stackDictionary().get(slice.stackId());
            if (frames == null || frames.isEmpty()) {
                continue;
            }
            List<String> normalized = frames.stream()
                    .filter(frame -> frame != null)
                    .filter(frame -> Boolean.TRUE.equals(frame.applicationFrame()))
                    .map(frame -> normalize(frame.className()) + "#" + normalize(frame.methodName()))
                    .limit(MAX_FRAMES)
                    .toList();
            // 业务标记沿用接收时的包名前缀推断。
            boolean application = !normalized.isEmpty();
            if (normalized.isEmpty()) {
                normalized = frames.stream().filter(frame -> frame != null)
                        .map(frame -> normalize(frame.className()) + "#" + normalize(frame.methodName()))
                        .limit(MAX_FRAMES).toList();
            }
            paths.add(new WeightedPath(String.join(";", normalized), slice.durationNs(), normalized, application, slice.stackId()));
        }
        // 先按原逻辑聚合，再取对应的结构化方法列表。
        String key = paths.stream().collect(java.util.stream.Collectors.groupingBy(WeightedPath::path,
                        java.util.stream.Collectors.summingLong(WeightedPath::durationNs))).entrySet().stream()
                .sorted(MapEntryComparator.INSTANCE)
                .map(java.util.Map.Entry::getKey)
                .findFirst().orElse(null);
        if (key == null) {
            // 树回退没有可验证的帧标记。
            var methods = treePath(analysis.callTree());
            return new WeightedPath(methods.isEmpty() ? "missing" : String.join(";", methods), 0, methods, false, null);
        }
        return paths.stream().filter(path -> path.path().equals(key))
                .min(Comparator.comparing(WeightedPath::application)).orElseThrow();
    }

    /** 无有效采样路径时沿用原树回退规则。 */
    private List<String> treePath(List<JankCallTreeNode> nodes) {
        JankCallTreeNode current = nodes.stream()
                .max(Comparator.comparingLong(JankCallTreeNode::estimatedDurationNs)
                        .thenComparing(node -> normalize(node.className()) + "#" + normalize(node.methodName())))
                .orElse(null);
        if (current == null) {
            return List.of();
        }
        List<String> path = new ArrayList<>();
        while (current != null && path.size() < MAX_FRAMES) {
            path.add(normalize(current.className()) + "#" + normalize(current.methodName()));
            current = current.children().stream()
                    .max(Comparator.comparingLong(JankCallTreeNode::estimatedDurationNs)
                            .thenComparing(node -> normalize(node.className()) + "#" + normalize(node.methodName())))
                    .orElse(null);
        }
        return path;
    }

    private String normalize(String value) {
        if (value == null) {
            return "";
        }
        String normalized = UUID.matcher(value).replaceAll("<id>");
        normalized = HEX_ADDRESS.matcher(normalized).replaceAll("<address>");
        normalized = NUMBER.matcher(normalized).replaceAll("<number>");
        return normalized.replaceAll("\\s+", " ").trim().toLowerCase();
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                result.append(String.format("%02x", item));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 必须支持 SHA-256", ex);
        }
    }

    /** 样本键只供摘要回退使用，不参与路径权重或排序。 */
    private record WeightedPath(String path, long durationNs, List<String> methods, boolean application, String stackId) {
    }

    private enum MapEntryComparator implements Comparator<java.util.Map.Entry<String, Long>> {
        INSTANCE;

        @Override
        public int compare(java.util.Map.Entry<String, Long> left, java.util.Map.Entry<String, Long> right) {
            int weight = Long.compare(right.getValue(), left.getValue());
            return weight != 0 ? weight : left.getKey().compareTo(right.getKey());
        }
    }
}
