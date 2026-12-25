package com.shanshui.apmserver.identity.internal.application;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** 事务提交后按登录邮箱清理 JDBC 会话，测试环境允许无仓储。 */
@Component
public record UserSessionInvalidator(ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> repositories) {
    /** 仅在账号凭据变更事务中发布。 */
    public record Revoked(String email) {}

    /** 物理清理失败时仍由版本检查阻止旧会话。 */
    @TransactionalEventListener
    public void invalidate(Revoked event) {
        // 不记录邮箱、会话标识或凭据。
        var log = LoggerFactory.getLogger(getClass());
        try {
            repositories.ifAvailable(repository -> {
                // 清理所有终端。
                var ids = repository.findByPrincipalName(event.email()).keySet();
                for (String id : ids) repository.deleteById(id);
                log.info("已清理网页会话 count={}", ids.size());
            });
        } catch (RuntimeException ex) {
            log.error("会话清理失败，版本校验继续生效 type={}", ex.getClass().getSimpleName());
        }
    }
}
