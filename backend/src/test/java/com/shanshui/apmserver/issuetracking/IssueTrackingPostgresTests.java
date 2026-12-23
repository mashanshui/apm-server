package com.shanshui.apmserver.issuetracking;

import com.shanshui.apmserver.identity.internal.application.AppManagementService;
import com.shanshui.apmserver.identity.internal.domain.AppCreateRequest;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import com.shanshui.apmserver.issuetracking.internal.application.IssueTrackingService;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueUpdate;
import com.shanshui.apmserver.issuetracking.internal.persistence.IssueTrackingRepository;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Docker 可用时从空库执行全部迁移并验证真实事务可见性。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
class IssueTrackingPostgresTests {
    /** 独立数据库，不接触本地业务数据。 */
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    /** Spring 与 Flyway 使用同一个容器。 */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /** 测试管理员。 */
    @Autowired private AppUserRepository users;
    /** 创建独立测试应用。 */
    @Autowired private AppManagementService apps;
    /** 跟踪写入入口。 */
    @Autowired private IssueTrackingService service;
    /** 在同一持久化上下文中提前读入旧版本。 */
    @Autowired private IssueTrackingRepository records;
    /** 控制幂等请求的事务边界。 */
    @Autowired private PlatformTransactionManager transactions;
    /** 直接校验数据库约束。 */
    @Autowired private JdbcTemplate jdbc;

    /** 复用 H2 的验收数据验证生产方言。 */
    @Test
    void enforcesV25Constraints() {
        // 真实应用外键。
        UUID user = users.findByEmailNormalized("test@example.com").orElseThrow().getId();
        // 约束测试与并发测试隔离。
        UUID app = apps.create(user, new AppCreateRequest("com.example.issue.constraints")).appId();
        IssueTrackingMigrationTests.verifyConstraints(jdbc, app, user);
    }

    /** 固定先读旧行、另一事务提交、再返回幂等结果的顺序，禁止旧状态与新历史混用。 */
    @Test
    void rejectsConcurrentChangeDuringIdempotentUpdate() {
        // 两个事务由同一合法管理员发起。
        UUID actor = users.findByEmailNormalized("test@example.com").orElseThrow().getId();
        // 仅操作本测试的正式组。
        UUID app = apps.create(actor, new AppCreateRequest("com.example.issue.concurrent")).appId();
        // 版本一为待处理。
        var key = new IssueKey(app, "anr", "anr-v1", "b".repeat(64));
        service.update(key, new IssueUpdate(0, "OPEN", null, null, null, null, null), actor);
        // 无竞争时同值提交不会生成审计。
        var repeat = new IssueUpdate(1, "OPEN", null, null, null, null, null);
        assertEquals(1, service.update(key, repeat, actor).historyTotal());
        try (var executor = Executors.newSingleThreadExecutor()) {
            // 外层事务缓存的同一实体等价于幂等分支已读取版本一。
            var conflict = assertThrows(QueryValidationException.class, () ->
                    new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
                        assertEquals(1, records.find(key).version());
                        // 独立线程完成第二个事务并确认提交，不依赖休眠或竞争概率。
                        var writer = CompletableFuture.supplyAsync(() -> service.update(key,
                                new IssueUpdate(1, "IGNORED", null, null, null, null, "已确认"), actor), executor);
                        assertEquals(2, writer.orTimeout(10, TimeUnit.SECONDS).join().version());
                        service.update(key, repeat, actor);
                    }));
            assertEquals(409, conflict.getStatus());
            assertEquals("ISSUE_TRACKING_CONFLICT", conflict.getCode());
        }
        // 冲突的请求不能追加审计或覆盖并发写入。
        var current = service.read(key);
        assertEquals(2, current.version());
        assertEquals(2, current.historyTotal());
        assertEquals(2, current.history().size());
        assertEquals("IGNORED", current.status());
        assertEquals(current.status(), current.history().getFirst().after().status());
    }
}
