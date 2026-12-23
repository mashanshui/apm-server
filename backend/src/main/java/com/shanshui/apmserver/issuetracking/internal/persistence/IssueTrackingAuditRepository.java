package com.shanshui.apmserver.issuetracking.internal.persistence;

import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import org.springframework.data.repository.Repository;
import java.util.List;

/** 不提供删除或批量读全表入口。 */
public interface IssueTrackingAuditRepository extends Repository<IssueTrackingAudit, Long> {
    /** 只保存新建的不可变审计。 */
    IssueTrackingAudit save(IssueTrackingAudit audit);

    /** 通过复合索引读取最近五十次变更。 */
    List<IssueTrackingAudit> findTop50ByKeyOrderByCreatedAtDescIdDesc(IssueKey key);
}
