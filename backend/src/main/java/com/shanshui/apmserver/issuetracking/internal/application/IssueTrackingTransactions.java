package com.shanshui.apmserver.issuetracking.internal.application;

import com.shanshui.apmserver.identity.api.AppMemberLookup;
import com.shanshui.apmserver.identity.api.AppMemberSummary;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueState;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueUpdate;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTracking;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTrackingAudit;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTrackingAuditRepository;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTrackingRepository;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 对已授权的归组进行事务性读写。 */
@Service
public class IssueTrackingTransactions {
    /** 日志不含用户备注和快照。 */
    private static final Logger LOG = LoggerFactory.getLogger(IssueTrackingTransactions.class);
    /** 当前行仓储。 */
    private final IssueTrackingRepository records;
    /** 审计仓储。 */
    private final IssueTrackingAuditRepository audits;
    /** 应用成员端口。 */
    private final AppMemberLookup members;

    /** 注入事务存储与身份查询。 */
    public IssueTrackingTransactions(IssueTrackingRepository records, IssueTrackingAuditRepository audits,
                                AppMemberLookup members) {
        this.records = records;
        this.audits = audits;
        this.members = members;
    }

    /** 确保当前行和历史来自同一个数据库快照。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public IssueView read(IssueKey key) {
        return view(key, records.find(key));
    }

    /** 同一事务内先刷新版本，再追加审计，任一步失败整体回滚。 */
    @Transactional
    public IssueView update(IssueKey key, IssueUpdate update, UUID actor) {
        if (update.assigneeUserId() != null && !members.assignable(key.appId(), update.assigneeUserId())) {
            throw IssueUpdate.invalid();
        }
        // 当前行缺失时只允许版本零创建。
        IssueTracking row = records.find(key);
        if (update.expectedVersion() != (row == null ? 0 : row.version())) {
            throw conflict();
        }
        // 保留旧快照以生成审计。
        IssueState before = row == null ? null : row.state();
        if (row == null) {
            row = new IssueTracking(key);
        }
        // 与 PostgreSQL 微秒精度一致，保证重读不改变响应。
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (row.change(update.next(before == null ? IssueState.OPEN : before, now), actor, now)) {
            try {
                records.write(row, before == null);
            } catch (OptimisticLockingFailureException failure) {
                throw conflict();
            } catch (DataIntegrityViolationException failure) {
                // 只映射首次创建的唯一约束冲突，其他数据错误保留原始异常。
                if (before == null && failure.getMostSpecificCause() instanceof java.sql.SQLException sql
                        && "23505".equals(sql.getSQLState())) {
                    throw conflict();
                }
                throw failure;
            }
            audits.save(new IssueTrackingAudit(key, before, row));
            return view(key, row);
        }

        // 幂等路径没有条件更新。审计读取完成后再核对单调递增的版本，防止混用两次提交。
        IssueView unchanged = view(key, row);
        if (records.currentVersion(key) != unchanged.version()) {
            throw conflict();
        }
        LOG.debug("问题处理内容未变化 appId={} version={}", key.appId(), row.version());
        return unchanged;
    }

    /** 过期版本和并发写入统一返回冲突。 */
    private QueryValidationException conflict() {
        return new QueryValidationException("ISSUE_TRACKING_CONFLICT", "处理状态已更新，请重新加载", 409);
    }

    /** 只查最近五十行，每次版本递增恰好对应一条审计，因此版本即总数。 */
    private IssueView view(IssueKey key, IssueTracking row) {
        // 未创建时不写库，也无需查询历史。
        IssueState state = row == null ? IssueState.OPEN : row.state();
        // 当前版本对应事务内可见的审计总数。
        long version = row == null ? 0 : row.version();
        // 只在数据库侧截取最近一页。
        List<IssueTrackingAudit> page = row == null ? List.of() : audits.findTop50ByKeyOrderByCreatedAtDescIdDesc(key);
        // 一次解析所有涉及的当前成员，避免按行查询。
        var ids = new HashSet<UUID>();
        page.forEach(item -> ids.add(item.actorUserId()));
        if (row != null) {
            ids.add(row.updatedBy());
        }
        // 负责人可能已经退出应用。
        UUID id = state.assigneeUserId();
        if (id != null) {
            ids.add(id);
        }
        // 姓名仅来自本应用。
        var names = members.resolve(key.appId(), ids);
        // 不对不可见成员执行全局用户查询。
        AppMemberSummary member = id == null ? null : names.get(id);
        // 返回可用性供界面提示。
        var assignee = id == null ? null : new IssueView.Assignee(id, member == null ? null : member.displayName(),
                member != null && member.active(), member != null, member != null && member.assignable());
        // 历史中的负责人标识保留快照原值。
        var history = page.stream().map(item -> new IssueView.History(item.id(), item.action(),
                actor(item.actorUserId(), names), item.createdAt(), item.before(), item.after())).toList();
        return new IssueView(key.module(), key.fingerprintVersion(), key.fingerprint(), row != null, version,
                state.status(), assignee, state.fixedAppVersion(), state.fixedVersionCode(), state.fixedBuildId(),
                state.resolvedAt(), state.note(), row == null ? null : row.updatedAt(),
                row == null ? null : actor(row.updatedBy(), names), history, version, com.shanshui.apmserver.issuetracking.api.FixVerification.NOT_APPLICABLE);
    }

    /** 已退出成员的标识仍可追溯。 */
    private IssueView.Actor actor(UUID id, Map<UUID, AppMemberSummary> names) {
        return new IssueView.Actor(id, names.containsKey(id) ? names.get(id).displayName() : null);
    }
}
