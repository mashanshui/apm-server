package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.platform.api.QueryValidationException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 负责读取内置的 Crash 分析 Skill 基础 ZIP，并按当前访问站点安全预填 platformUrl 后生成下载包。
 */
@Service
public class CrashAnalyzeSkillService {
    /** 类路径中的基础 Skill 压缩包位置。 */
    static final String DEFAULT_TEMPLATE_LOCATION = "agent-skills/apm-crash-analyze.zip";
    /** 压缩包内待重写本地配置文件的条目路径。 */
    static final String CONFIG_ENTRY_NAME = "apm-crash-analyze/config.local.json";
    /** 压缩包内声明 Skill 工具版本的 pyproject.toml 条目路径。 */
    private static final String PYPROJECT_ENTRY_NAME = "apm-crash-analyze/worker/pyproject.toml";
    /** 下载文件名前缀。 */
    private static final String FILE_NAME_PREFIX = "apm-crash-analyze";
    /** 本地配置文件允许的最大平台地址长度，与 Python 端保持一致。 */
    private static final int MAX_PLATFORM_URL_LENGTH = 2048;
    /** 配置文件的严格 POSIX 权限（普通文件 0600），与 Skill 权限检查一致。 */
    private static final int CONFIG_UNIX_MODE = 0100600;
    /** 允许的 platformUrl 路径正则，与 Python platform.base_url 保持一致。 */
    private static final Pattern VALID_PATH_PATTERN = Pattern.compile("(?:/[\\w~-][\\w.~-]*)*/?");
    /** 从 pyproject.toml 提取版本号的正则。 */
    private static final Pattern PYPROJECT_VERSION_PATTERN = Pattern.compile("(?m)^version\\s*=\\s*\"([^\"]+)\"\\s*$");
    /** 服务日志记录器。 */
    private static final Logger log = LoggerFactory.getLogger(CrashAnalyzeSkillService.class);

    /** 基础模板 ZIP 的不可变字节内容。 */
    private final byte[] templateZipBytes;
    /** 解析得到的下载文件名（包含版本号，例如 apm-crash-analyze-0.6.0.zip）。 */
    private final String downloadFileName;
    /** Jackson 编解码器，用于生成标准缩进 JSON。 */
    private final ObjectMapper objectMapper;

    /**
     * 使用默认类路径资源构造下载服务。
     *
     * @param objectMapper 平台 JSON 编解码器
     */
    @Autowired
    public CrashAnalyzeSkillService(ObjectMapper objectMapper) {
        this(new ClassPathResource(DEFAULT_TEMPLATE_LOCATION), objectMapper);
    }

    /**
     * 使用指定模板资源构造下载服务，便于单元测试注入受控压缩包。
     *
     * @param templateResource 基础 Skill ZIP 资源
     * @param objectMapper 平台 JSON 编解码器
     */
    CrashAnalyzeSkillService(Resource templateResource, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.templateZipBytes = loadTemplateBytes(templateResource);
        String version = extractSkillVersion(this.templateZipBytes);
        this.downloadFileName = version != null ? FILE_NAME_PREFIX + "-" + version + ".zip" : FILE_NAME_PREFIX + ".zip";
        log.info("Crash 分析 Skill 模板包加载完成，文件名={}，模板大小={} 字节", this.downloadFileName, this.templateZipBytes.length);
    }

    /**
     * 生成预填了当前站点 platformUrl 的 Crash 分析 Skill 安装包。
     *
     * @param requestedPlatformUrl 前端传入的可选平台根地址
     * @param requestScheme 当前 HTTP 请求协议
     * @param requestServerName 当前 HTTP 请求主机名
     * @param requestServerPort 当前 HTTP 请求端口
     * @return 生成后的压缩包字节、下载文件名及实际写入的平台地址
     */
    public SkillDownloadPackage buildDownloadPackage(
            String requestedPlatformUrl,
            String requestScheme,
            String requestServerName,
            int requestServerPort) {
        // 先确定并严格校验即将写入 config.local.json 的平台根地址。
        String resolvedPlatformUrl = resolvePlatformUrl(
                requestedPlatformUrl, requestScheme, requestServerName, requestServerPort);
        // 基于内存只读模板重写配置条目，不落盘临时文件。
        byte[] content = repackageWithPlatformUrl(resolvedPlatformUrl);
        log.info("已生成 Crash 分析 Skill 下载包，文件名={}，platformUrl={}，大小={} 字节",
                this.downloadFileName, resolvedPlatformUrl, content.length);
        return new SkillDownloadPackage(content, this.downloadFileName, resolvedPlatformUrl);
    }

    /**
     * 返回当前加载的下载文件名。
     *
     * @return 下载文件名
     */
    String getDownloadFileName() {
        return this.downloadFileName;
    }

    /**
     * 校验并解析最终写入配置的 platformUrl；当调用方未提供时按当前请求来源构造默认值。
     *
     * @param requestedPlatformUrl 前端传入的可选平台地址
     * @param requestScheme 当前请求协议
     * @param requestServerName 当前请求主机名
     * @param requestServerPort 当前请求端口
     * @return 规范化后的无尾斜杠平台根地址
     */
    String resolvePlatformUrl(
            String requestedPlatformUrl,
            String requestScheme,
            String requestServerName,
            int requestServerPort) {
        // 未传入时由服务端基于当前请求头构造同源默认地址。
        if (requestedPlatformUrl == null || requestedPlatformUrl.isBlank()) {
            String derived = deriveRequestOrigin(requestScheme, requestServerName, requestServerPort);
            return validateAndNormalizeUrl(derived, requestScheme, requestServerName, requestServerPort);
        }
        return validateAndNormalizeUrl(requestedPlatformUrl.trim(), requestScheme, requestServerName, requestServerPort);
    }

    /**
     * 基于当前请求协议、主机与端口拼装默认站点根地址。
     *
     * @param requestScheme 请求协议
     * @param requestServerName 请求主机名
     * @param requestServerPort 请求端口
     * @return 默认站点根地址
     */
    private String deriveRequestOrigin(String requestScheme, String requestServerName, int requestServerPort) {
        // 规范化协议并处理 IPv6 主机字面量方括号。
        String scheme = requestScheme == null ? "http" : requestScheme.trim().toLowerCase(Locale.ROOT);
        String host = requestServerName == null ? "" : requestServerName.trim();
        boolean isIpv6Literal = host.contains(":") && !host.startsWith("[");
        String formattedHost = isIpv6Literal ? "[" + host + "]" : host;
        boolean isDefaultPort = ("http".equals(scheme) && requestServerPort == 80)
                || ("https".equals(scheme) && requestServerPort == 443)
                || requestServerPort <= 0;
        if (isDefaultPort) {
            return scheme + "://" + formattedHost;
        }
        return scheme + "://" + formattedHost + ":" + requestServerPort;
    }

    /**
     * 按 Skill 端同口径校验 platformUrl 格式，并核对当前访问站点的完整来源。
     *
     * @param candidate 待校验地址
     * @param requestScheme 入口协议
     * @param requestServerPort 入口有效端口
     * @param requestServerName 当前请求主机名
     * @return 规范化后的平台根地址（移除末尾斜杠）
     */
    private String validateAndNormalizeUrl(
            String candidate, String requestScheme, String requestServerName, int requestServerPort) {
        if (candidate.isEmpty() || candidate.length() > MAX_PLATFORM_URL_LENGTH) {
            log.warn("拒绝非法 platformUrl：长度越界，length={}", candidate.length());
            throw invalidPlatformUrl("platformUrl 长度无效");
        }
        // 拒绝控制字符、空白字符与反斜杠，与 Python 端校验完全对齐。
        for (int index = 0; index < candidate.length(); index++) {
            char ch = candidate.charAt(index);
            if (ch < 32 || Character.isWhitespace(ch) || ch == '\\') {
                log.warn("拒绝非法 platformUrl：包含非法字符");
                throw invalidPlatformUrl("platformUrl 包含非法字符");
            }
        }
        URI uri;
        try {
            uri = new URI(candidate);
        } catch (URISyntaxException ex) {
            log.warn("拒绝非法 platformUrl：URI 语法错误");
            throw invalidPlatformUrl("platformUrl 格式无效");
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        String rawAuthority = uri.getRawAuthority();
        int port = uri.getPort();
        String rawPath = uri.getRawPath() == null ? "" : uri.getRawPath();
        // 仅允许 http/https、有效主机名、无用户信息、无空端口冒号、无查询与片段且路径合法。
        boolean invalidScheme = !("http".equals(scheme) || "https".equals(scheme));
        boolean invalidAuthority = host == null || host.isBlank() || rawAuthority == null
                || rawAuthority.contains("@") || rawAuthority.endsWith(":");
        boolean invalidPort = port == 0 || port > 65535;
        boolean hasQueryOrFragment = uri.getRawQuery() != null || uri.getRawFragment() != null;
        boolean invalidPath = !VALID_PATH_PATTERN.matcher(rawPath).matches();
        if (invalidScheme || invalidAuthority || invalidPort || hasQueryOrFragment || invalidPath) {
            log.warn("拒绝非法 platformUrl：协议、主机、端口或路径不合法，长度={}", candidate.length());
            throw invalidPlatformUrl("platformUrl 必须是合法的 HTTP/HTTPS 平台根地址，不能包含凭据、查询参数或非法路径");
        }
        // 显式默认端口与省略端口等价。不同回环地址或端口可能由不同服务监听。
        int effectivePort = port == -1 ? ("https".equals(scheme) ? 443 : 80) : port;
        if (!scheme.equalsIgnoreCase(requestScheme) || effectivePort != requestServerPort
                || requestServerName == null || !normalizeHost(host).equals(normalizeHost(requestServerName))) {
            log.warn("拒绝非同源的 Crash 分析 Skill 平台地址");
            throw invalidPlatformUrl("platformUrl 协议、主机和端口必须与当前访问站点一致");
        }
        // 去除所有末尾斜杠，与 Python platform.base_url 保持一致。
        int end = candidate.length();
        while (end > 0 && candidate.charAt(end - 1) == '/') {
            end--;
        }
        return candidate.substring(0, end);
    }

    /**
     * 规范化主机名（转小写并剥离 IPv6 字面量方括号）。
     *
     * @param host 原始主机名
     * @return 规范化后的主机名
     */
    private String normalizeHost(String host) {
        String lowered = host.trim().toLowerCase(Locale.ROOT);
        if (lowered.startsWith("[") && lowered.endsWith("]") && lowered.length() > 2) {
            return lowered.substring(1, lowered.length() - 1);
        }
        return lowered;
    }

    /**
     * 基于内存模板 ZIP 重写 config.local.json，并完整保留其余条目及其 Unix 权限。
     *
     * @param platformUrl 已校验的平台根地址
     * @return 生成的 ZIP 字节数组
     */
    private byte[] repackageWithPlatformUrl(String platformUrl) {
        // 仅写入固定的两个字符串字段，agentToken 始终留空。
        Map<String, String> configPayload = new LinkedHashMap<>();
        configPayload.put("platformUrl", platformUrl);
        configPayload.put("agentToken", "");
        String configJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(configPayload) + "\n";
        byte[] configBytes = configJson.getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream buffer = new ByteArrayOutputStream(this.templateZipBytes.length + 512);
        try (SeekableInMemoryByteChannel channel = new SeekableInMemoryByteChannel(this.templateZipBytes);
             ZipFile sourceZip = ZipFile.builder().setSeekableByteChannel(channel).get();
             ZipArchiveOutputStream targetZip = new ZipArchiveOutputStream(buffer)) {
            targetZip.setEncoding(StandardCharsets.UTF_8.name());
            // 记录是否已完成配置条目替换，防止模板损坏导致漏写配置文件。
            boolean configReplaced = false;
            Enumeration<ZipArchiveEntry> entries = sourceZip.getEntries();
            while (entries.hasMoreElements()) {
                ZipArchiveEntry sourceEntry = entries.nextElement();
                String entryName = sourceEntry.getName();
                if (CONFIG_ENTRY_NAME.equals(entryName)) {
                    writeConfigEntry(targetZip, configBytes);
                    configReplaced = true;
                    continue;
                }
                // 复制公开文件并保留原 Unix 权限与时间戳。
                ZipArchiveEntry copy = new ZipArchiveEntry(entryName);
                copy.setTime(sourceEntry.getTime());
                if (sourceEntry.getPlatform() == ZipArchiveEntry.PLATFORM_UNIX && sourceEntry.getUnixMode() != 0) {
                    copy.setUnixMode(sourceEntry.getUnixMode());
                } else {
                    copy.setExternalAttributes(sourceEntry.getExternalAttributes());
                }
                copy.setMethod(ZipArchiveEntry.DEFLATED);
                targetZip.putArchiveEntry(copy);
                if (!sourceEntry.isDirectory()) {
                    try (InputStream entryStream = sourceZip.getInputStream(sourceEntry)) {
                        entryStream.transferTo(targetZip);
                    }
                }
                targetZip.closeArchiveEntry();
            }
            if (!configReplaced) {
                log.error("Skill 模板包缺少预期配置条目：{}", CONFIG_ENTRY_NAME);
                throw new IllegalStateException("Skill 模板包缺少配置文件条目");
            }
            targetZip.finish();
        } catch (IOException ex) {
            log.error("生成 Crash 分析 Skill 下载包失败", ex);
            throw new IllegalStateException("生成 Crash 分析 Skill 安装包失败", ex);
        }
        return buffer.toByteArray();
    }

    /**
     * 向目标 ZIP 写入权限固定为 0600 的本地配置文件。
     *
     * @param targetZip 目标 ZIP 输出流
     * @param configBytes 配置文件 UTF-8 字节内容
     * @throws IOException 写入失败时抛出
     */
    private void writeConfigEntry(ZipArchiveOutputStream targetZip, byte[] configBytes) throws IOException {
        ZipArchiveEntry configEntry = new ZipArchiveEntry(CONFIG_ENTRY_NAME);
        // setUnixMode 会同时将条目标记为 PLATFORM_UNIX 并写入 0600 权限位。
        configEntry.setUnixMode(CONFIG_UNIX_MODE);
        configEntry.setMethod(ZipArchiveEntry.DEFLATED);
        configEntry.setSize(configBytes.length);
        targetZip.putArchiveEntry(configEntry);
        targetZip.write(configBytes);
        targetZip.closeArchiveEntry();
    }

    /**
     * 读取模板 ZIP 全部字节，缺失或为空时快速失败以便在构建/启动期暴露问题。
     *
     * @param resource 模板 ZIP 资源
     * @return 模板字节数组
     */
    private byte[] loadTemplateBytes(Resource resource) {
        if (resource == null || !resource.exists()) {
            log.error("缺少内置 Crash 分析 Skill 模板包：{}", resource);
            throw new IllegalStateException("缺少内置 Crash 分析 Skill 模板包，请确认后端构建已生成该资源");
        }
        try (InputStream stream = resource.getInputStream()) {
            byte[] bytes = stream.readAllBytes();
            if (bytes.length == 0) {
                log.error("内置 Crash 分析 Skill 模板包为空：{}", resource);
                throw new IllegalStateException("内置 Crash 分析 Skill 模板包为空");
            }
            return bytes;
        } catch (IOException ex) {
            log.error("读取内置 Crash 分析 Skill 模板包失败：{}", resource, ex);
            throw new IllegalStateException("无法读取内置 Crash 分析 Skill 模板包", ex);
        }
    }

    /**
     * 从模板 ZIP 内的 pyproject.toml 提取工具版本号，用于组装规范下载文件名。
     *
     * @param zipBytes 模板 ZIP 字节
     * @return 版本号字符串，提取不到时返回 null
     */
    private String extractSkillVersion(byte[] zipBytes) {
        try (SeekableInMemoryByteChannel channel = new SeekableInMemoryByteChannel(zipBytes);
             ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(channel).get()) {
            ZipArchiveEntry entry = zipFile.getEntry(PYPROJECT_ENTRY_NAME);
            if (entry == null) {
                log.warn("Skill 模板包未找到 {}，将使用默认文件名", PYPROJECT_ENTRY_NAME);
                return null;
            }
            try (InputStream stream = zipFile.getInputStream(entry)) {
                String content = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                Matcher matcher = PYPROJECT_VERSION_PATTERN.matcher(content);
                if (matcher.find()) {
                    String version = matcher.group(1).trim();
                    if (version.matches("[0-9A-Za-z._-]{1,32}")) {
                        return version;
                    }
                }
            }
        } catch (IOException ex) {
            log.warn("解析 Skill 模板包版本号失败，将使用默认文件名", ex);
        }
        return null;
    }

    /**
     * 构造统一的 platformUrl 参数校验异常。
     *
     * @param message 中文错误提示
     * @return 400 参数校验异常
     */
    private QueryValidationException invalidPlatformUrl(String message) {
        return new QueryValidationException("INVALID_PLATFORM_URL", message, 400);
    }

    /**
     * Skill 下载结果载体。
     *
     * @param content 生成后的 ZIP 字节内容
     * @param fileName 建议保存的压缩包文件名
     * @param platformUrl 实际写入 config.local.json 的平台地址
     */
    public record SkillDownloadPackage(byte[] content, String fileName, String platformUrl) {
    }
}
