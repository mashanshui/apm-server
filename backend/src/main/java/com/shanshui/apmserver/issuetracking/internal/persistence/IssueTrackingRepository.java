package com.shanshui.apmserver.issuetracking.internal.persistence;

import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

/** 显式区分首次插入与托管对象修改，避免 merge 覆盖并发创建。 */
@Repository
public class IssueTrackingRepository {
    /** 当前事务的持久化上下文。 */
    private final EntityManager manager;

    /** 注入 JPA 会话。 */
    public IssueTrackingRepository(EntityManager manager) {
        this.manager = manager;
    }

    /** 主键点查，未跟踪时返回空。 */
    public IssueTracking find(IssueKey key) {
        return manager.find(IssueTracking.class, key);
    }

    /** 主键点查版本标量，避免实体一级缓存返回事务中先前读到的旧版本。 */
    public long currentVersion(IssueKey key) {
        return manager.createQuery("select r.version from IssueTracking r where r.key = :key", Long.class)
                .setParameter("key", key).getSingleResult();
    }

    /** 在写入审计前检查唯一键和版本冲突。 */
    public void write(IssueTracking current, boolean create) {
        if (create) {
            manager.persist(current);
        }
        manager.flush();
    }
}
