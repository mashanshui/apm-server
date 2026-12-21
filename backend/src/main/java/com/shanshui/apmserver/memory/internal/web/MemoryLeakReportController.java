package com.shanshui.apmserver.memory.internal.web;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.identity.api.AppKeyAuthentication;
import com.shanshui.apmserver.identity.api.AuthenticatedApp;
import com.shanshui.apmserver.memory.api.MemoryLeakIssuesResponse;
import com.shanshui.apmserver.memory.api.MemoryLeakReportResponse;
import com.shanshui.apmserver.memory.api.MemoryLeakReportsResponse;
import com.shanshui.apmserver.memory.api.MemoryLeakTrendResponse;
import com.shanshui.apmserver.memory.api.MemoryLeakQueries;
import com.shanshui.apmserver.memory.api.MemoryLeakReportValidationException;
import com.shanshui.apmserver.memory.api.MemoryLeakAttachmentStoreException;
import com.shanshui.apmserver.memory.api.MemoryLeakEventConflictException;
import com.shanshui.apmserver.memory.internal.application.MemoryLeakReportIngestService;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakQueryFilter;
import com.shanshui.apmserver.platform.api.LimitedInputStream;
import com.shanshui.apmserver.platform.api.PayloadTooLargeException;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import com.shanshui.apmserver.platform.api.UnsupportedMediaTypeException;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.identity.api.PackageNameMismatchException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping
public class MemoryLeakReportController {
    /** 最终 JSON 与数据库响应使用相同预算。 */
    private final com.shanshui.apmserver.platform.api.QueryProperties budgets;
    private final AppKeyAuthentication authenticator;
    private final AppAccessControl accessControl;
    private final MemoryLeakReportIngestService ingestService;
    private final MemoryLeakQueries queryService;
    private final ObjectMapper objectMapper;
    private final com.shanshui.apmserver.memory.api.MemoryLeakReportConfiguration config;

    /** 分别注入上传配置和查询预算。 */
    public MemoryLeakReportController(AppKeyAuthentication authenticator, AppAccessControl accessControl,
                                      MemoryLeakReportIngestService ingestService, MemoryLeakQueries queryService,
                                      ObjectMapper objectMapper, com.shanshui.apmserver.memory.api.MemoryLeakReportConfiguration config,
                                      com.shanshui.apmserver.platform.api.QueryProperties budgets) {
        this.budgets = budgets;
        this.authenticator = authenticator; this.accessControl = accessControl; this.ingestService = ingestService; this.queryService = queryService; this.objectMapper = objectMapper; this.config = config;
    }

    @PostMapping(value = "/ingest/v1/memory-reports", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MemoryLeakReportResponse> rejectJsonUpload() {
        throw new UnsupportedMediaTypeException("内存报告必须使用 multipart/form-data 文件上传");
    }

    @PostMapping(value = "/ingest/v1/memory-reports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<MemoryLeakReportResponse> ingestMultipart(@RequestHeader(value = "X-App-Key", required = false) String appKey,
                                                                      @RequestPart(value = "metadata", required = false) MultipartFile metadata,
                                                                      @RequestPart(value = "report", required = false) MultipartFile report,
                                                                      @RequestPart(value = "hprof", required = false) MultipartFile hprof,
                                                                      HttpServletRequest request) {
        AuthenticatedApp app = authenticator.authenticate(appKey); rejectEncoding(request); checkLength(request.getContentLengthLong(), config.getMaxRequestBytes());
        requirePart(metadata, "metadata");
        requirePart(report, "report");
        requireJsonPart(metadata, "metadata");
        requireJsonPart(report, "report");
        if (metadata.getSize() > config.getMaxMetadataBytes()) throw new PayloadTooLargeException("报告 metadata 超过大小上限");
        if (report.getSize() > config.getMaxReportBytes()) throw new PayloadTooLargeException("report 文件超过大小上限");
        if (hprof != null && hprof.getSize() > config.getMaxAttachmentBytes()) throw new PayloadTooLargeException("HPROF 附件超过大小上限");
        try (InputStream metadataInput = new LimitedInputStream(metadata.getInputStream(), config.getMaxMetadataBytes(), "报告 metadata 超过大小上限");
             InputStream reportInput = new LimitedInputStream(report.getInputStream(), config.getMaxReportBytes(), "report 文件超过大小上限");
             InputStream attachment = hprof == null ? null : hprof.getInputStream()) {
            JsonNode metadataNode = readJson(metadataInput, "metadata");
            JsonNode reportNode = readJson(reportInput, "report");
            return ResponseEntity.ok(ingestService.ingest(app.appId(), app.packageName(), metadataNode, reportNode, attachment));
        } catch (PayloadTooLargeException | UnsupportedMediaTypeException | MemoryLeakReportValidationException |
                 MemoryLeakAttachmentStoreException | MemoryLeakEventConflictException | EventStoreUnavailableException |
                 PackageNameMismatchException ex) { throw ex;
        } catch (Exception ex) { throw new MemoryLeakReportValidationException("metadata 或 report JSON 无法解析", ex); }
    }

    @GetMapping("/api/v1/apps/{appId}/memory-leaks/issues")
    public MemoryLeakIssuesResponse issues(@PathVariable UUID appId, @RequestParam java.util.Map<String,String> query, Authentication authentication) {
        accessControl.requireView(appId, authentication);
        return queryService.issues(appId, query);
    }

    @GetMapping("/api/v1/apps/{appId}/memory-leaks/trend")
    public MemoryLeakTrendResponse trend(@PathVariable UUID appId, @RequestParam java.util.Map<String,String> query, Authentication authentication) {
        accessControl.requireView(appId, authentication);
        return queryService.trend(appId, query);
    }

    /** 查询当前应用某个疑似问题下的报告分页。 */
    @GetMapping("/api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports")
    public MemoryLeakReportsResponse reports(@PathVariable UUID appId, @PathVariable String signature,
                                             @RequestParam java.util.Map<String, String> query, Authentication authentication,
                                             HttpServletRequest request) {
        accessControl.requireView(appId, authentication);
        // 专用过滤器已将路径段解码为普通字符串；未经该过滤器的请求沿用 MVC 参数。
        Object original = request.getAttribute(MemoryLeakSignaturePathConfiguration.SIGNATURE_ATTRIBUTE);
        return queryService.reports(appId, original instanceof String value ? value : signature, query);
    }

    /** 查询当前应用下的全部报告分页。 */
    @GetMapping("/api/v1/apps/{appId}/memory-leaks/reports")
    public MemoryLeakReportsResponse allReports(@PathVariable UUID appId,
                                                @RequestParam java.util.Map<String, String> query,
                                                Authentication authentication) {
        accessControl.requireView(appId, authentication);
        return queryService.reports(appId, query);
    }

    /** 按应用和事件标识读取报告公开详情。 */
    @GetMapping("/api/v1/apps/{appId}/memory-leaks/reports/{eventId}")
    public ResponseEntity<byte[]> report(@PathVariable UUID appId, @PathVariable String eventId,
                                         Authentication authentication) {
        accessControl.requireView(appId, authentication);
        // 在提交响应前完成序列化，避免超限时客户端收到半份正文。
        var detail = queryService.report(appId, eventId);
        var output = new LimitedJson(budgets.getMaxResponseBytes());
        try {
            objectMapper.writeValue(output, detail);
        } catch (RuntimeException failure) {
            if (!output.exceeded) throw failure;
            throw new com.shanshui.apmserver.platform.api.QueryValidationException(
                    "QUERY_RESOURCE_LIMIT", "报告详情超过响应上限", 422);
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .cacheControl(org.springframework.http.CacheControl.noStore()).body(output.toByteArray());
    }

    private void rejectEncoding(HttpServletRequest request) { if (request.getHeader("Content-Encoding") != null) throw new UnsupportedMediaTypeException("不支持压缩请求"); }
    private void checkLength(long length, long limit) { if (length > limit) throw new PayloadTooLargeException("报告请求超过大小上限"); }

    private void requirePart(MultipartFile part, String name) {
        if (part == null || part.isEmpty()) throw new MemoryLeakReportValidationException(name + " 文件不能为空");
    }

    private void requireJsonPart(MultipartFile part, String name) {
        String contentType = part.getContentType();
        if (contentType == null || !isJson(contentType)) {
            throw new UnsupportedMediaTypeException(name + " part 必须使用 application/json");
        }
    }

    private boolean isJson(String contentType) {
        try {
            return MediaType.APPLICATION_JSON.isCompatibleWith(MediaType.parseMediaType(contentType));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private JsonNode readJson(InputStream input, String name) {
        try {
            JsonNode value = objectMapper.readTree(input);
            if (value == null) throw new MemoryLeakReportValidationException(name + " JSON 不能为空");
            return value;
        } catch (MemoryLeakReportValidationException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new MemoryLeakReportValidationException(name + " JSON 无法解析", ex);
        }
    }

    /** 写入前检查 UTF-8 编码后的实际字节数。 */
    private static final class LimitedJson extends java.io.ByteArrayOutputStream {
        /** 配置上限。 */
        private final int maximum;
        /** 区分编码异常与超限。 */
        private boolean exceeded;

        /** 使用本次请求的资源上限。 */
        LimitedJson(int maximum) { this.maximum = maximum; }

        /** 追加一段编码后的内容。 */
        @Override public void write(byte[] bytes, int offset, int length) {
            check(length);
            super.write(bytes, offset, length);
        }

        /** 追加单个字节。 */
        @Override public void write(int value) {
            check(1);
            super.write(value);
        }

        /** 通过剩余空间比较避免整数溢出。 */
        private void check(int length) {
            if (length > maximum - count) {
                exceeded = true;
                throw new IllegalStateException("报告响应超限");
            }
        }
    }
}
