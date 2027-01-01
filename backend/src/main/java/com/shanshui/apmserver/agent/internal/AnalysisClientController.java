package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.identity.api.AuthenticatedQueryToken;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

/** 应用身份只能来自独立分析安全链。 */
@RestController
@RequestMapping("/api/analysis/v1/{eventType}/events/{eventId}")
public class AnalysisClientController {
    /** 证据与报告服务。 */
    private final AnalysisReportService reports;

    /** 注入服务。 */
    public AnalysisClientController(AnalysisReportService reports) { this.reports = reports; }

    /** 主证据和可选诊断均按响应原字节计算摘要。 */
    @GetMapping("/evidence")
    public ResponseEntity<byte[]> evidence(@AuthenticationPrincipal AuthenticatedQueryToken token,
            @PathVariable String eventType, @PathVariable String eventId, @RequestParam MultiValueMap<String,String> params) {
        if (!params.isEmpty() && (params.size()!=1 || !params.containsKey("section") || params.get("section").size()!=1))
            throw new QueryValidationException("INVALID_PARAMETER","只允许单个诊断分区",400);
        // 避免响应转换器重排 JSON。
        String text = reports.evidence(token.appId(),eventType,eventId,params.getFirst("section"));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .header("X-Analysis-Evidence-Sha256", AnalysisEvidence.digest(text)).body(text.getBytes(StandardCharsets.UTF_8));
    }

    /** 单次主报告提交的稳定信封。 */
    public record Submission(/** 重传键。 */ @NotNull UUID idempotencyKey,
            /** 原证据标识。 */ @NotNull UUID evidenceId,
            /** 原证据摘要。 */ @NotNull @Pattern(regexp="[0-9a-f]{64}") String evidenceSha256,
            /** 紧凑原文。 */ @NotBlank String resultJson,
            /** 原文摘要。 */ @NotNull @Pattern(regexp="[0-9a-f]{64}") String resultSha256) {
        /** 禁止额外字段覆盖应用或引入旧协议信息。 */
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectExtra(String key, Object value) {
            throw new IllegalArgumentException("不能指定额外字段");
        }
    }

    /** 单次追加修复记录提交的稳定信封。 */
    public record RepairSubmission(/** 重传键。 */ @NotNull UUID idempotencyKey,
            /** 紧凑原文。 */ @NotBlank String resultJson,
            /** 原文摘要。 */ @NotNull @Pattern(regexp="[0-9a-f]{64}") String resultSha256) {
        /** 禁止额外字段覆盖应用或绕过报告归属校验。 */
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectExtra(String key, Object value) {
            throw new IllegalArgumentException("不能指定额外字段");
        }
    }

    /** 禁止通过参数覆盖应用身份。 */
    @PostMapping("/reports")
    public AnalysisReportView submit(@AuthenticationPrincipal AuthenticatedQueryToken token, @PathVariable String eventType, @PathVariable String eventId,
            @RequestParam MultiValueMap<String,String> params, @Valid @RequestBody Submission input) {
        if (!params.isEmpty()) throw new QueryValidationException("INVALID_PARAMETER","不接受查询参数",400);
        return reports.submit(token,eventType,eventId,input);
    }

    /**
     * 向已存在的未过期主报告幂等追加本地修复与验证记录。
     *
     * @param token 已认证应用 Agent Token
     * @param eventId 事件标识
     * @param reportId 目标主报告标识
     * @param params 必须为空的查询参数
     * @param input 修复记录提交信封
     * @return 已确认的修复记录回执
     */
    @PostMapping("/reports/{reportId}/repairs")
    public AnalysisRepairView submitRepair(@AuthenticationPrincipal AuthenticatedQueryToken token,
            @PathVariable String eventType, @PathVariable String eventId, @PathVariable UUID reportId,
            @RequestParam MultiValueMap<String,String> params, @Valid @RequestBody RepairSubmission input) {
        if (!params.isEmpty()) throw new QueryValidationException("INVALID_PARAMETER","不接受查询参数",400);
        return reports.submitRepair(token, eventType, eventId, reportId, input);
    }
}
