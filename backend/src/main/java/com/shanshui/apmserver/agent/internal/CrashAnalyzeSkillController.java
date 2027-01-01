package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.platform.api.QueryValidationException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 网页端 Crash 分析 Skill 安装包受鉴权下载入口。
 */
@RestController
public class CrashAnalyzeSkillController {
    /** 下载响应的 ZIP 媒体类型。 */
    private static final MediaType APPLICATION_ZIP = MediaType.parseMediaType("application/zip");
    /** 控制器日志记录器。 */
    private static final Logger log = LoggerFactory.getLogger(CrashAnalyzeSkillController.class);

    /** Skill 下载包构建服务。 */
    private final CrashAnalyzeSkillService skillService;

    /**
     * 注入 Skill 下载包服务。
     *
     * @param skillService Skill 打包服务
     */
    public CrashAnalyzeSkillController(CrashAnalyzeSkillService skillService) {
        this.skillService = skillService;
    }

    /**
     * 向已登录控制台用户提供预填当前平台地址的 Crash 分析 Skill 安装包下载。
     *
     * @param params 仅允许可选的单个 platformUrl 参数
     * @param request 当前 HTTP 请求（用于完整来源校验与默认来源推导）
     * @param authentication 当前已登录会话认证主体
     * @return 带附件响应头与禁止缓存头的 ZIP 二进制响应
     */
    @GetMapping("/api/v1/agent-skills/apm-crash-analyze/download")
    public ResponseEntity<byte[]> download(
            @RequestParam MultiValueMap<String, String> params,
            HttpServletRequest request,
            Authentication authentication) {
        // 拒绝未知查询参数或重复的 platformUrl 参数，保持接口语义明确。
        if (!params.isEmpty() && (params.size() != 1 || !params.containsKey("platformUrl")
                || params.get("platformUrl").size() != 1)) {
            log.warn("拒绝 Crash 分析 Skill 下载请求：查询参数不合法，参数数量={}", params.size());
            throw new QueryValidationException("INVALID_PARAMETER", "仅允许可选的单个 platformUrl 参数", 400);
        }
        // 提取可选的浏览器站点地址参数。
        String requestedPlatformUrl = params.getFirst("platformUrl");
        // 生成含预填 platformUrl 的自包含 ZIP 包。
        CrashAnalyzeSkillService.SkillDownloadPackage pkg = skillService.buildDownloadPackage(
                requestedPlatformUrl, request.getScheme(), request.getServerName(), request.getServerPort());
        // 仅记录认证主体名称与下载元信息，不输出任何凭据或 Cookie。
        String actor = authentication != null ? authentication.getName() : "unknown";
        log.info("已向登录用户分发 Crash 分析 Skill 安装包，user={}，fileName={}，platformUrl={}，bytes={}",
                actor, pkg.fileName(), pkg.platformUrl(), pkg.content().length);

        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(pkg.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(APPLICATION_ZIP)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentLength(pkg.content().length)
                .body(pkg.content());
    }
}
