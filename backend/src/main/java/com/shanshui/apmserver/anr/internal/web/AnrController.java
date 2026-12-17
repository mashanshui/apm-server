package com.shanshui.apmserver.anr.internal.web;

import com.shanshui.apmserver.anr.api.AnrEventDetailResponse;
import com.shanshui.apmserver.anr.internal.application.AnrQueryService;
import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** 应用成员可访问的 ANR 查询入口。 */
@RestController
@RequestMapping("/api/v1/apps/{appId}/anrs")
public class AnrController {
    /** ANR 查询服务。 */
    private final AnrQueryService query;
    /** 应用成员查看权限。 */
    private final AppAccessControl access;

    /** 绑定查询和授权服务。 */
    public AnrController(AnrQueryService query, AppAccessControl access) {
        this.query = query;
        this.access = access;
    }

    /** 四种查询统一校验授权、重复参数和分页方式。 */
    @GetMapping({"/{kind:overview|trend|issues|events}"})
    public Object search(@PathVariable UUID appId, @PathVariable String kind,
                         @RequestParam MultiValueMap<String, String> params,
                         Authentication authentication) {
        access.requireView(appId, authentication);
        // 精确校验分页参数，避免跨接口复用。
        var allowed = new HashSet<>(Set.of("from", "to", "appVersion", "source", "osVersion",
                "deviceModel", "fingerprint", "timeoutMs"));
        if (kind.equals("issues")) allowed.addAll(Set.of("page", "sortBy", "order"));
        if (kind.equals("events")) allowed.addAll(Set.of("limit", "cursor"));
        if (!allowed.containsAll(params.keySet()) || params.values().stream().anyMatch(values -> values.size() != 1)) {
            throw invalid();
        }
        // 响应日志仅保留耗时和查询种类。
        long started = System.nanoTime();
        var values = params.toSingleValueMap();
        try {
            // 同一应用与窗口的公共条件。
            var filter = query.filter(appId, values.get("from"), values.get("to"), values.get("appVersion"),
                    values.get("source"), number(values.get("limit")), values.get("cursor"),
                    values.containsKey("timeoutMs") ? Long.valueOf(values.get("timeoutMs")) : null,
                    values.get("osVersion"), values.get("deviceModel"), values.get("fingerprint"));
            // 按入口约束返回类型。
            Object result = switch (kind) {
                case "overview" -> query.overview(filter);
                case "events" -> query.events(filter);
                case "trend" -> query.trend(filter);
                case "issues" -> query.issues(filter, number(values.getOrDefault("page", "1")),
                        values.getOrDefault("sortBy", "lastSeenAt"), values.getOrDefault("order", "desc"));
                default -> throw invalid();
            };
            LOG.info("ANR 查询完成 kind={} ms={}", kind, (System.nanoTime() - started) / 1000000);
            return result;
        } catch (NumberFormatException badNumber) {
            throw invalid();
        } catch (RuntimeException failure) {
            LOG.warn("ANR 查询失败 kind={} type={}", kind, failure.getClass().getSimpleName());
            throw failure;
        }
    }

    /** 查询执行日志。 */
    private static final Logger LOG = LoggerFactory.getLogger(AnrController.class);

    /** 拒绝符号、小数及溢出。 */
    private Integer number(String text) {
        if (text == null) return null;
        if (!text.matches("[0-9]{1,10}")) throw invalid();
        return Integer.valueOf(text);
    }

    /** 不回显原始输入。 */
    private QueryValidationException invalid() {
        return new QueryValidationException("INVALID_QUERY", "ANR 查询参数无效", 400);
    }

    /** 单独读取授权事件的原始现场，并禁止缓存。 */
    @GetMapping("/events/{eventId}")
    public ResponseEntity<AnrEventDetailResponse> event(@PathVariable UUID appId, @PathVariable String eventId,
                                                        Authentication authentication) {
        access.requireView(appId, authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).header("Pragma", "no-cache")
                .body(query.event(appId, eventId));
    }
}
