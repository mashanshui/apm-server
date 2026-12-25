package com.shanshui.apmserver.issuetracking.internal.application;

import com.shanshui.apmserver.issuetracking.api.*;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueUpdate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/** 管理库读写返回后再访问分析库，分析失败不影响已提交的审计。 */
@Service
public record IssueTrackingService(IssueTrackingTransactions transactions, Optional<FixVerificationQuery> query) {
    /** 只记录降级类型。 */
    private static final Logger LOG = LoggerFactory.getLogger(IssueTrackingService.class);
    /** 保留窗口按上海自然日切分。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** 先获取一致性快照。 */
    public IssueView read(IssueKey key) {
        return verify(key.appId(), transactions.read(key));
    }

    /** 写入异常直接传播，只有成功提交后才核验。 */
    public IssueView update(IssueKey key, IssueUpdate update, UUID actor) {
        return verify(key.appId(), transactions.update(key, update, actor));
    }

    /** 覆盖当天和此前二十九个自然日，不限定版本。 */
    private IssueView verify(UUID app, IssueView view) {
        if (!"RESOLVED".equals(view.status())) return view;
        // 降级和成功共用同一冻结窗口。
        Instant to = Instant.ofEpochMilli(System.currentTimeMillis());
        Instant from = to.atZone(ZONE).toLocalDate().minusDays(29).atStartOfDay(ZONE).toInstant();
        // 只使用事务返回的锚点。
        var anchor = new ResolvedIssueAnchor(view.module(), view.fingerprintVersion(), view.fingerprint(),
                view.fixedVersionCode(), view.fixedBuildId(), view.resolvedAt());
        try {
            if (query.isPresent()) {
                // 禁止把缺失响应当作核验通过。
                var results = query.get().evaluate(app, List.of(anchor), null, from, to);
                return view.verified(Objects.requireNonNull(results.get(anchor.key())));
            }
            LOG.warn("修复核验未启用 appId={}", app);
        } catch (RuntimeException error) {
            LOG.warn("修复核验暂不可用 appId={} 类型={}", app, error.getClass().getSimpleName());
        }
        return view.verified(new FixVerification(FixVerificationStatus.UNAVAILABLE, List.of("STORE_UNAVAILABLE"),
                0, 0, 0, null, null, null, from, to));
    }
}
