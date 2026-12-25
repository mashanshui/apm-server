package com.shanshui.apmserver.issuetracking.internal.persistence;

import com.shanshui.apmserver.identity.api.AppMemberLookup;
import com.shanshui.apmserver.issuetracking.api.*;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/** 读取正式组快照，不加载审计历史。 */
@Repository
@Transactional(readOnly = true)
public class IssueTrackingReader implements IssueTrackingReadPort {
    /** 只读会话。 */
    private final EntityManager manager;
    /** 按应用批量解析负责人。 */
    private final AppMemberLookup members;

    /** 注入查询依赖。 */
    public IssueTrackingReader(EntityManager manager, AppMemberLookup members) {
        this.manager = manager;
        this.members = members;
    }

    /** 全部复合主键都绑定同一个应用。 */
    @Override
    public Map<TrackedIssueKey, TrackedIssueSummary> findSummaries(UUID appId, Collection<TrackedIssueKey> keys) {
        if (keys.isEmpty()) return Map.of();
        if (keys.size() > 20) throw limit();
        // 单次查询当前页，避免逐个加载。
        var ids = keys.stream().map(k -> new IssueKey(appId, k.module(), k.fingerprintVersion(), k.fingerprint())).toList();
        var rows = manager.createQuery("from IssueTracking r where r.key in :ids", IssueTracking.class)
                .setParameter("ids", ids).getResultList();
        // 同一个负责人只需解析一次。
        var names = members.resolve(appId, rows.stream().map(r -> r.state().assigneeUserId())
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        // 未建档的键留给调用端处理。
        Map<TrackedIssueKey, TrackedIssueSummary> result = new HashMap<>();
        for (var row : rows) {
            // 当前快照及负责人，退出应用后不暴露其他应用的成员资料。
            var state = row.state();
            var id = state.assigneeUserId();
            var member = id == null ? null : names.get(id);
            var assignee = id == null ? null : new TrackedAssignee(id, member == null ? null : member.displayName(),
                    member != null && member.active(), member != null);
            // 对外键不含已授权的应用标识。
            var key = row.key();
            result.put(new TrackedIssueKey(key.module(), key.fingerprintVersion(), key.fingerprint()),
                    new TrackedIssueSummary(state.status(), assignee, state.fixedAppVersion(), state.fixedVersionCode(),
                            state.fixedBuildId(), state.resolvedAt(), row.updatedAt()));
        }
        return result;
    }

    /** V25 约束仅允许 JVM 和 ANR，全部模块时只需索引前两列。 */
    @Override
    public List<TrackedIssueKey> findKeysByStatuses(UUID appId, String module, Set<String> statuses, int maxKeys) {
        if (statuses.isEmpty()) return List.of();
        if (maxKeys < 1 || maxKeys > MAX_KEYS) throw limit();
        // 只投影外部表需要的三列。
        var query = manager.createQuery("""
                select r.key.module, r.key.fingerprintVersion, r.key.fingerprint from IssueTracking r
                where r.key.appId = :app and r.state.status in :statuses
                """ + ("all".equals(module) ? "" : " and r.key.module = :module"), TrackedIssueKey.class)
                .setParameter("app", appId).setParameter("statuses", statuses);
        if (!"all".equals(module)) query.setParameter("module", module);
        // 额外读取一行判断溢出，不能返回截断集合。
        var keys = query.setMaxResults(maxKeys + 1).getResultList();
        if (keys.size() > maxKeys) throw limit();
        return keys;
    }

    /** 只投影已解决记录的键及判定字段，额外一条用于检测超限。 */
    @Override
    public List<ResolvedIssueAnchor> findResolvedAnchors(UUID appId, String module, int maxKeys) {
        if (maxKeys < 1 || maxKeys > MAX_KEYS) throw limit();
        // 复用应用、状态、模块联合索引。
        var query = manager.createQuery("""
                select r.key.module, r.key.fingerprintVersion, r.key.fingerprint,
                       r.state.fixedVersionCode, r.state.fixedBuildId, r.state.resolvedAt
                from IssueTracking r where r.key.appId = :app and r.state.status = 'RESOLVED'
                """ + ("all".equals(module) ? "" : " and r.key.module = :module"), ResolvedIssueAnchor.class)
                .setParameter("app", appId);
        if (!"all".equals(module)) query.setParameter("module", module);
        // 不允许截断外部表。
        var anchors = query.setMaxResults(maxKeys + 1).getResultList();
        if (anchors.size() > maxKeys) throw limit();
        return anchors;
    }

    /** 资源超限由上层透传。 */
    private QueryValidationException limit() {
        return new QueryValidationException("QUERY_RESOURCE_LIMIT", "问题跟踪查询超过数量限制", 422);
    }
}
