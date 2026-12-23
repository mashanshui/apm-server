package com.shanshui.apmserver.issuetracking;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** H2 从 V24 基线执行原始 V25，PostgreSQL 在容器全量迁移后复用相同的约束断言。 */
class IssueTrackingMigrationTests {
    /** 只创建 V25 依赖的外键目标，避开早期迁移中的 PostgreSQL 存储过程。 */
    @Test
    void migratesV25OnH2() {
        // 独立内存库跨 Flyway 和 JDBC 连接保留。
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        // 使用原生 SQL 验证迁移，不依赖 Hibernate 自动建表。
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("create table apm_app(app_id uuid primary key)");
        jdbc.execute("create table apm_user(id uuid primary key)");
        // 仅执行本次变更。
        var migration = Flyway.configure().dataSource(source).baselineOnMigrate(true)
                .baselineVersion("24").target("25").load().migrate();
        assertEquals(1, migration.migrationsExecuted);
        // 使用不同的应用和用户标识验证外键。
        UUID app = UUID.randomUUID(), user = UUID.randomUUID();
        jdbc.update("insert into apm_app values (?)", app);
        jdbc.update("insert into apm_user values (?)", user);
        try {
            verifyConstraints(jdbc, app, user);
        } finally {
            // 释放本测试独占的内存库。
            jdbc.execute("shutdown");
        }
    }

    /** 两种数据库都必须接受正常版本、构建和多行备注，并拒绝非法组合。 */
    static void verifyConstraints(JdbcTemplate jdbc, UUID app, UUID user) {
        // 合法数据包含旧 POSIX 正则在 H2 上误判的字符。
        String fingerprint = "a".repeat(64);
        assertEquals(1, jdbc.update("""
                insert into issue_tracking(app_id,module,fingerprint_version,fingerprint,version,status,
                    fixed_app_version,fixed_version_code,fixed_build_id,note,updated_at,updated_by)
                values (?,'jvm','resolved-v1',?,1,'OPEN','release',1,'abc',?,current_timestamp,?)
                """, app, fingerprint, "abc\t说明\r\n第二行", user));
        // 每个更新单独提交，失败后后续断言仍作用于原始合法行。
        for (String change : List.of("fixed_app_version=' release'", "fixed_build_id='abc '",
                "fixed_app_version='　版本'", "fixed_build_id='abc　'", "fixed_app_version=''",
                "fixed_app_version=repeat('a',129)", "fixed_build_id=repeat('b',257)", "note=repeat('c',2001)",
                "fixed_app_version='a' || chr(9)", "fixed_build_id='a' || chr(127)",
                "note='a' || chr(1)", "note='a' || chr(133)", "note='a' || chr(11)",
                "module='anr'", "fingerprint=upper(fingerprint)", "status='BAD'", "status='RESOLVED'",
                "resolved_at=current_timestamp", "version=0", "fixed_version_code=0", "fixed_version_code=null")) {
            assertThrows(DataIntegrityViolationException.class,
                    () -> jdbc.update("update issue_tracking set " + change + " where app_id=?", app), change);
        }
        // 校验审计表创建成功和创建动作的前快照约束。
        String audit = """
                insert into issue_tracking_audit(app_id,module,fingerprint_version,fingerprint,action,
                    actor_user_id,created_at,after_status,after_snapshot)
                values (?,'jvm','resolved-v1',?,?,?,current_timestamp,'OPEN','{}')
                """;
        assertEquals(1, jdbc.update(audit, app, fingerprint, "CREATED", user));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update(audit, app, fingerprint, "UPDATED", user));
    }
}
