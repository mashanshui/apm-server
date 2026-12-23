package com.shanshui.apmserver;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import com.shanshui.apmserver.identity.internal.domain.AppQueryToken;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagementSchemaIntegrationTests {

    @Test
    void migratesManagementAndSessionTablesOnPostgres() throws Exception {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "未检测到 Docker，跳过 PostgreSQL schema 集成测试");
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            verifyNonEmptyLegacyApplicationMigrationGuard(postgres);
            verifyVersionedSymbolUpgrade(postgres);
            migrateAll(postgres);
            validateJpaSchema(postgres);
            verifyApplicationIdentitySchema(postgres);
            verifyQueryTokenSchema(postgres);
            verifySymbolSchema(postgres);
            verifySymbolUniquenessAndConcurrentRevision(postgres);
            verifyVersionedSymbolScopes(postgres);
        }
    }

    /** 从 V16 保留历史 mapping；活动租约必须阻止身份切换，排空后才能升级。 */
    private void verifyVersionedSymbolUpgrade(PostgreSQLContainer<?> postgres) throws Exception {
        String schema = "symbol_upgrade";
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).locations("classpath:db/migration").target(MigrationVersion.fromVersion("16")).load().migrate();
        UUID userId = UUID.randomUUID();
        UUID appId = UUID.randomUUID();
        UUID symbolId = UUID.randomUUID();
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("set search_path to " + schema);
            statement.execute("insert into apm_user values ('" + userId + "','upgrade@example.com','Upgrade','hash','ACTIVE',now(),now())");
            statement.execute("insert into apm_app(app_id,package_name,name,created_by,created_at,updated_at) values ('"
                    + appId + "','com.example.upgrade','Upgrade','" + userId + "',now(),now())");
            statement.execute("insert into app_symbol_file(symbol_id,app_id,build_id,revision,storage_key,original_filename,"
                    + "size_bytes,sha256,uploaded_by,uploaded_at,updated_at) values ('" + symbolId + "','" + appId
                    + "','legacy',1,'legacy.mapping','legacy.txt',1,'" + "a".repeat(64) + "','" + userId + "',now(),now())");
            statement.execute("insert into app_symbol_file_audit(audit_id,symbol_id,app_id,build_id,new_revision,new_sha256,"
                    + "changed_by,changed_at) values ('" + UUID.randomUUID() + "','" + symbolId + "','" + appId
                    + "','legacy',1,'" + "a".repeat(64) + "','" + userId + "',now())");
            statement.execute("insert into crash_symbolication_job(app_id,build_id,state,lease_owner,lease_expires_at) values ('"
                    + appId + "','legacy','running','" + UUID.randomUUID() + "',now() + interval '5 minutes')");
        }
        assertThrows(FlywayException.class, () -> Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).locations("classpath:db/migration").load().migrate());
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("update " + schema + ".crash_symbolication_job set state='idle',lease_owner=null,lease_expires_at=null");
        }
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("insert into " + schema + ".crash_symbolication_publication(app_id,event_id,build_id,event_time,"
                    + "expires_at,state_version,symbol_id,symbol_revision,symbol_sha256,result_sha256,pending_payload) values ('"
                    + appId + "','event-1','legacy',now(),now() + interval '1 day',1,'" + symbolId + "',1,'"
                    + "a".repeat(64) + "','" + "b".repeat(64) + "','pending')");
        }
        assertThrows(FlywayException.class, () -> Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).locations("classpath:db/migration").load().migrate());
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("update " + schema + ".crash_symbolication_publication set pending_payload=null,published_at=now()");
        }
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).locations("classpath:db/migration").load().migrate();
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select symbol_type,app_version,build_id,storage_key from "
                     + schema + ".app_symbol_file where symbol_id='" + symbolId + "'")) {
            assertTrue(result.next());
            assertEquals("MAPPING", result.getString(1));
            assertEquals(null, result.getString(2));
            assertEquals("legacy", result.getString(3));
            assertEquals("legacy.mapping", result.getString(4));
        }
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select symbol_type,app_version,build_id from "
                     + schema + ".app_symbol_file_audit where symbol_id='" + symbolId + "'")) {
            assertTrue(result.next());
            assertEquals("MAPPING", result.getString(1));
            assertEquals(null, result.getString(2));
            assertEquals("legacy", result.getString(3));
        }
    }

    private void migrateAll(PostgreSQLContainer<?> postgres) {
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    private void verifyNonEmptyLegacyApplicationMigrationGuard(PostgreSQLContainer<?> postgres) throws Exception {
        String schema = "migration_guard";
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
        }
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("2"))
                .load()
                .migrate();
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("insert into " + schema + ".apm_user "
                    + "(id, email_normalized, display_name, password_hash, status, created_at, updated_at) values "
                    + "('00000000-0000-0000-0000-000000000001', 'guard@example.com', 'Guard', 'hash', 'ACTIVE', now(), now())");
            statement.execute("insert into " + schema + ".project "
                    + "(project_id, name, created_by, created_at, updated_at) values "
                    + "('guard-project', 'Guard', '00000000-0000-0000-0000-000000000001', now(), now())");
        }
        assertThrows(FlywayException.class, () -> Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema)
                .locations("classpath:db/migration")
                .load()
                .migrate());
    }

    private void verifyApplicationIdentitySchema(PostgreSQLContainer<?> postgres) throws Exception {
        String url = postgres.getJdbcUrl();
        String user = postgres.getUsername();
        String password = postgres.getPassword();
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from information_schema.tables "
                     + "where table_schema = 'public' and table_name in ('apm_user', 'apm_app', "
                     + "'app_member', 'app_ingest_credential', 'spring_session', 'spring_session_attributes')")) {
            assertTrue(result.next());
            assertEquals(6, result.getInt(1));
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from information_schema.tables "
                     + "where table_schema = 'public' and table_name in ('project', 'project_member', 'project_ingest_credential')")) {
            assertTrue(result.next());
            assertEquals(0, result.getInt(1));
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from pg_constraint c "
                     + "join pg_namespace n on n.oid = c.connamespace where n.nspname = 'public' and conname in "
                     + "('apm_user_status_ck', 'apm_app_package_name_uk', 'apm_app_package_name_ck', "
                     + "'apm_app_name_not_blank_ck', 'apm_app_created_updated_ck', 'app_member_role_ck', "
                     + "'app_ingest_credential_key_digest_uk', 'app_ingest_credential_key_digest_length_ck', "
                     + "'app_ingest_credential_key_ciphertext_length_ck', "
                     + "'app_ingest_credential_key_nonce_length_ck')")) {
            assertTrue(result.next());
            assertEquals(10, result.getInt(1));
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from information_schema.columns "
                     + "where table_schema = 'public' and table_name = 'app_ingest_credential' and column_name in "
                     + "('app_id', 'key_digest', 'key_ciphertext', 'key_nonce', 'created_at')")) {
            assertTrue(result.next());
            assertEquals(5, result.getInt(1));
        }
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select data_type from information_schema.columns "
                     + "where table_schema = 'public' and table_name = 'apm_app' and column_name = 'app_id'")) {
            assertTrue(result.next());
            assertEquals("uuid", result.getString(1));
        }

        UUID userId = UUID.randomUUID();
        UUID appId = UUID.randomUUID();
        UUID secondAppId = UUID.randomUUID();
        execute(url, user, password, "insert into apm_user "
                + "(id, email_normalized, display_name, password_hash, status, created_at, updated_at) values ('"
                + userId + "', 'schema@example.com', 'Schema', 'hash', 'ACTIVE', now(), now())");
        insertApp(url, user, password, appId, "com.example.schema");
        insertApp(url, user, password, secondAppId, "com.example.schema.two");
        execute(url, user, password, "insert into app_member (app_id, user_id, role, created_at) values ('"
                + appId + "', '" + userId + "', 'OWNER', now())");
        execute(url, user, password, "insert into app_ingest_credential "
                + "(app_id, key_digest, key_ciphertext, key_nonce, created_at) values ('" + appId
                + "', decode(repeat('ab', 32), 'hex'), decode(repeat('cd', 16), 'hex'), "
                + "decode(repeat('ef', 12), 'hex'), now())");

        assertThrows(SQLException.class, () -> insertApp(url, user, password, UUID.randomUUID(), "com.example.schema"));
        assertThrows(SQLException.class, () -> insertApp(url, user, password, UUID.randomUUID(), "com.Example.invalid"));
        assertThrows(SQLException.class, () -> execute(url, user, password, "insert into app_ingest_credential "
                + "(app_id, key_digest, key_ciphertext, key_nonce, created_at) values ('" + secondAppId
                + "', decode(repeat('ab', 32), 'hex'), decode(repeat('cd', 16), 'hex'), "
                + "decode(repeat('ef', 12), 'hex'), now())"));

        execute(url, user, password, "delete from apm_app where app_id = '" + appId + "'");
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select (select count(*) from app_member where app_id = '" + appId
                     + "') + (select count(*) from app_ingest_credential where app_id = '" + appId + "')")) {
            assertTrue(result.next());
            assertEquals(0, result.getInt(1));
        }
    }

    /** V5 必须保存可重读的摘要元数据，并拒绝重复摘要、错误权限和错误摘要长度。 */
    private void verifyQueryTokenSchema(PostgreSQLContainer<?> postgres) throws Exception {
        String url = postgres.getJdbcUrl();
        String user = postgres.getUsername();
        String password = postgres.getPassword();
        UUID appId = queryUuid(url, user, password, "select app_id from apm_app limit 1");
        UUID userId = queryUuid(url, user, password, "select id from apm_user limit 1");
        UUID tokenId = UUID.randomUUID();
        String base = "insert into app_query_token "
                + "(id, app_id, name, token_digest, display_prefix, scope, created_by, created_at, expires_at) values ('";
        String tail = "', '" + appId + "', 'CI token', decode(repeat('ab', 32), 'hex'), "
                + "'apm_qt_abcd', 'apm:read', '" + userId + "', now(), now() + interval '90 days')";
        execute(url, user, password, base + tokenId + tail);
        assertThrows(SQLException.class, () -> execute(url, user, password, base + UUID.randomUUID() + tail));
        assertThrows(SQLException.class, () -> execute(url, user, password,
                (base + UUID.randomUUID() + tail).replace("'apm:read'", "'apm:write'")
                        .replace("repeat('ab', 32)", "repeat('cd', 32)")));
        assertThrows(SQLException.class, () -> execute(url, user, password,
                (base + UUID.randomUUID() + tail).replace("repeat('ab', 32)", "repeat('ef', 31)")));

        // 重新打开数据库连接，验证迁移后的记录跨连接持久可读。
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select app_id, scope, octet_length(token_digest), revoked_at "
                     + "from app_query_token where id = '" + tokenId + "'")) {
            assertTrue(result.next());
            assertEquals(appId, result.getObject(1, UUID.class));
            assertEquals("apm:read", result.getString(2));
            assertEquals(32, result.getInt(3));
            assertEquals(null, result.getTimestamp(4));
        }
        assertQueryTokenReadableAfterJpaRestart(postgres, tokenId, appId);
    }

    /** 两次独立创建并关闭 JPA 工厂，覆盖进程重启后的映射与数据读取。 */
    private void assertQueryTokenReadableAfterJpaRestart(PostgreSQLContainer<?> postgres, UUID tokenId, UUID appId) {
        for (int attempt = 0; attempt < 2; attempt++) {
            var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("com.shanshui.apmserver.identity.internal.domain");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            var properties = new Properties();
            properties.setProperty("hibernate.hbm2ddl.auto", "validate");
            properties.setProperty("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");
            factory.setJpaProperties(properties);
            factory.afterPropertiesSet();
            try (var entityManager = factory.getObject().createEntityManager()) {
                AppQueryToken token = entityManager.find(AppQueryToken.class, tokenId);
                assertEquals(appId, token.getAppId());
                assertEquals("apm:read", token.getScope());
            } finally {
                factory.getObject().close();
            }
        }
    }

    /** 验证符号表当前版本、审计表和应用构建唯一约束已由 V4 建立。 */
    private void verifySymbolSchema(PostgreSQLContainer<?> postgres) throws Exception {
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from information_schema.tables "
                     + "where table_schema = 'public' and table_name in ('app_symbol_file', 'app_symbol_file_audit')")) {
            assertTrue(result.next());
            assertEquals(2, result.getInt(1));
        }
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from pg_constraint c join pg_namespace n on n.oid=c.connamespace "
                     + "where n.nspname='public' and conname in ('app_symbol_file_revision_ck', "
                     + "'app_symbol_file_sha256_ck')")) {
            assertTrue(result.next());
            assertEquals(2, result.getInt(1));
        }
        // V15 活动唯一性由局部索引承担，删除记录保留来源而不占用新上传位置。
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("SELECT indexdef FROM pg_indexes WHERE schemaname='public' AND indexname='app_symbol_file_active_legacy_uk'")) {
            assertTrue(result.next());
            assertTrue(result.getString(1).contains("UNIQUE"));
            assertTrue(result.getString(1).contains("deleted_at IS NULL"));
        }
    }

    /** 验证版本默认、构建专用和 SO 活动唯一性及字段互斥。 */
    private void verifyVersionedSymbolScopes(PostgreSQLContainer<?> postgres) throws Exception {
        String url = postgres.getJdbcUrl();
        String user = postgres.getUsername();
        String password = postgres.getPassword();
        UUID appId = queryUuid(url, user, password, "select app_id from apm_app limit 1");
        UUID userId = queryUuid(url, user, password, "select id from apm_user limit 1");
        insertVersionedSymbol(url, user, password, appId, userId, "MAPPING", "1", null, null, null);
        assertThrows(SQLException.class, () -> insertVersionedSymbol(url, user, password, appId, userId,
                "MAPPING", "1", null, null, null));
        insertVersionedSymbol(url, user, password, appId, userId, "MAPPING", "1", "release/A", null, null);
        insertVersionedSymbol(url, user, password, appId, userId, "MAPPING", "2", null, null, null);
        insertVersionedSymbol(url, user, password, appId, userId, "MAPPING", "2", "release/A", null, null);
        assertThrows(SQLException.class, () -> insertVersionedSymbol(url, user, password, appId, userId,
                "MAPPING", "1", "release/A", null, null));
        insertVersionedSymbol(url, user, password, appId, userId, "NATIVE_SO", "1", null, "arm64-v8a", "ab".repeat(64));
        insertVersionedSymbol(url, user, password, appId, userId, "NATIVE_SO", "2", null, "arm64-v8a", "ab".repeat(64));
        assertThrows(SQLException.class, () -> insertVersionedSymbol(url, user, password, appId, userId,
                "NATIVE_SO", "1", null, "arm64-v8a", "ab".repeat(64)));
        assertThrows(SQLException.class, () -> insertVersionedSymbol(url, user, password, appId, userId,
                "NATIVE_SO", "1", "application-build", "x86", "ab"));
        assertThrows(SQLException.class, () -> insertVersionedSymbol(url, user, password, appId, userId,
                "NATIVE_SO", "1", null, null, "ab"));
        assertThrows(SQLException.class, () -> insertVersionedSymbol(url, user, password, appId, userId,
                "NATIVE_SO", "1", null, "x86", null));
    }

    /** 只使用测试生成的数据，通过参数化语句登记一条版本符号元数据。 */
    private void insertVersionedSymbol(String url, String user, String password, UUID appId, UUID userId,
                                       String type, String version, String build, String abi, String elfId) throws SQLException {
        String sql = """
                INSERT INTO app_symbol_file(symbol_id,app_id,build_id,revision,storage_key,original_filename,
                    size_bytes,sha256,uploaded_by,uploaded_at,updated_at,symbol_type,app_version,native_abi,
                    elf_build_id,has_function_symbols,has_debug_info,has_debug_line)
                VALUES (?,?,?,1,?,'test',1,?,?,now(),now(),?,?,?,?,?,?,?)
                """;
        try (Connection connection = DriverManager.getConnection(url, user, password);
             var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, appId);
            statement.setString(3, build);
            statement.setString(4, UUID.randomUUID().toString());
            statement.setString(5, "a".repeat(64));
            statement.setObject(6, userId);
            statement.setString(7, type);
            statement.setString(8, version);
            statement.setString(9, abi);
            statement.setString(10, elfId);
            if ("NATIVE_SO".equals(type)) {
                statement.setBoolean(11, true);
                statement.setBoolean(12, false);
                statement.setBoolean(13, false);
            } else {
                statement.setNull(11, java.sql.Types.BOOLEAN);
                statement.setNull(12, java.sql.Types.BOOLEAN);
                statement.setNull(13, java.sql.Types.BOOLEAN);
            }
            statement.executeUpdate();
        }
    }

    /** 验证同一应用构建唯一注册，以及两个管理员并发替换只有一个条件更新成功。 */
    private void verifySymbolUniquenessAndConcurrentRevision(PostgreSQLContainer<?> postgres) throws Exception {
        String url = postgres.getJdbcUrl();
        String user = postgres.getUsername();
        String password = postgres.getPassword();
        UUID appId = queryUuid(url, user, password, "select app_id from apm_app limit 1");
        UUID userId = queryUuid(url, user, password, "select id from apm_user limit 1");
        UUID symbolId = UUID.randomUUID();
        String buildId = "schema-duplicate-build";
        String firstStorageKey = UUID.randomUUID() + ".mapping";
        String firstSha256 = "a".repeat(64);
        execute(url, user, password, "insert into app_symbol_file "
                + "(symbol_id, app_id, build_id, revision, storage_key, original_filename, size_bytes, sha256, "
                + "uploaded_by, uploaded_at, updated_at) values ('" + symbolId + "', '" + appId + "', '" + buildId
                + "', 1, '" + firstStorageKey + "', 'mapping.txt', 20, '" + firstSha256 + "', '" + userId
                + "', now(), now())");
        assertThrows(SQLException.class, () -> execute(url, user, password, "insert into app_symbol_file "
                + "(symbol_id, app_id, build_id, revision, storage_key, original_filename, size_bytes, sha256, "
                + "uploaded_by, uploaded_at, updated_at) values ('" + UUID.randomUUID() + "', '" + appId + "', '"
                + buildId + "', 1, '" + UUID.randomUUID() + ".mapping', 'other.txt', 20, '" + "b".repeat(64)
                + "', '" + userId + "', now(), now())"));

        UUID concurrentSymbolId = UUID.randomUUID();
        String concurrentBuildId = "schema-concurrent-build";
        execute(url, user, password, "insert into app_symbol_file "
                + "(symbol_id, app_id, build_id, revision, storage_key, original_filename, size_bytes, sha256, "
                + "uploaded_by, uploaded_at, updated_at) values ('" + concurrentSymbolId + "', '" + appId + "', '"
                + concurrentBuildId + "', 1, '" + UUID.randomUUID() + ".mapping', 'mapping.txt', 20, '"
                + "c".repeat(64) + "', '" + userId + "', now(), now())");

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = executor.submit(() -> conditionalRevisionUpdate(
                    url, user, password, concurrentSymbolId, "d".repeat(64), ready, start));
            Future<Integer> second = executor.submit(() -> conditionalRevisionUpdate(
                    url, user, password, concurrentSymbolId, "e".repeat(64), ready, start));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertEquals(1, first.get(5, TimeUnit.SECONDS) + second.get(5, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery("select revision from app_symbol_file where symbol_id = '"
                     + concurrentSymbolId + "'")) {
            assertTrue(result.next());
            assertEquals(2, result.getInt(1));
        }
    }

    /** 执行一次带 revision 条件的并发替换，返回数据库实际更新行数。 */
    private int conditionalRevisionUpdate(String url, String user, String password, UUID symbolId,
                                          String sha256, CountDownLatch ready, CountDownLatch start)
            throws Exception {
        ready.countDown();
        assertTrue(start.await(5, TimeUnit.SECONDS));
        try (Connection connection = DriverManager.getConnection(url, user, password);
             var prepared = connection.prepareStatement("update app_symbol_file set revision = 2, "
                     + "storage_key = ?, sha256 = ?, updated_at = now() where symbol_id = ? and revision = 1")) {
            prepared.setString(1, UUID.randomUUID() + ".mapping");
            prepared.setString(2, sha256);
            prepared.setObject(3, symbolId);
            return prepared.executeUpdate();
        }
    }

    /** 查询 PostgreSQL 中一个 UUID 值，供 schema 约束测试复用现有管理记录。 */
    private UUID queryUuid(String url, String user, String password, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             var result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getObject(1, UUID.class);
        }
    }

    private void insertApp(String url, String user, String password, UUID appId, String packageName) throws SQLException {
        execute(url, user, password, "insert into apm_app "
                + "(app_id, package_name, name, created_by, created_at, updated_at) values ('"
                + appId + "', '" + packageName + "', '" + packageName
                + "', (select id from apm_user where email_normalized = 'schema@example.com'), now(), now())");
    }

    private void execute(String url, String user, String password, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private void validateJpaSchema(PostgreSQLContainer<?> postgres) {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var entityManagerFactory = new LocalContainerEntityManagerFactoryBean();
        entityManagerFactory.setDataSource(dataSource);
        entityManagerFactory.setPackagesToScan("com.shanshui.apmserver.identity.internal.domain",
                "com.shanshui.apmserver.symbol.internal.domain",
                "com.shanshui.apmserver.issuetracking.internal.persistence");
        entityManagerFactory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        var properties = new Properties();
        properties.setProperty("hibernate.hbm2ddl.auto", "validate");
        properties.setProperty("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");
        entityManagerFactory.setJpaProperties(properties);
        entityManagerFactory.afterPropertiesSet();
        if (entityManagerFactory.getObject() != null) {
            entityManagerFactory.getObject().close();
        }
    }
}
