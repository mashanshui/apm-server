package com.shanshui.apmserver;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** 真实升级门禁、历史证据保留及十万登记分页查询计划。 */
@Testcontainers
class VersionedSymbolMigrationTests {
    /** 只承载合成数据的独立 PostgreSQL。 */
    @Container private static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");
    /** 每个用例的独立 schema。 */
    private record Fixture(/** 迁移入口。 */ Flyway flyway, /** 参数化数据库。 */ JdbcTemplate jdbc,
                           /** 合成应用。 */ UUID app, /** 合成上传用户。 */ UUID user) {}
    /** 从指定历史版本建立独立样本。 */
    private Fixture fixture(String version) {
        String schema = "symbols_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword())
                .schemas(schema).defaultSchema(schema).target(version).load().migrate();
        var flyway = Flyway.configure().dataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword())
                .schemas(schema).defaultSchema(schema).load();
        var source = new DriverManagerDataSource(DATABASE.getJdbcUrl() + (DATABASE.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema,
                DATABASE.getUsername(), DATABASE.getPassword());
        var jdbc = new JdbcTemplate(source);
        UUID user = UUID.randomUUID(), app = UUID.randomUUID();
        jdbc.update("INSERT INTO apm_user VALUES (?,'migration@example.invalid','迁移验证','unused','ACTIVE',clock_timestamp(),clock_timestamp())", user);
        jdbc.update("INSERT INTO apm_app VALUES (?,'com.example.versioned','迁移验证',NULL,?,clock_timestamp(),clock_timestamp())", app, user);
        return new Fixture(flyway, jdbc, app, user);
    }

    /** V20 迁移必须阻止有效租约和未确认载荷，同时保留 JVM 旧行及其来源。 */
    @Test
    void migratesNativeWorkOnlyAfterDrainingExistingJvmState() {
        var fixture = fixture("19");
        var jdbc = fixture.jdbc();
        UUID symbol = UUID.randomUUID();
        jdbc.update("INSERT INTO app_symbol_file(symbol_id,app_id,build_id,revision,storage_key,original_filename,size_bytes,sha256,uploaded_by,uploaded_at,updated_at) VALUES (?,?,'legacy',3,'legacy.mapping','mapping.txt',10,?,?,clock_timestamp(),clock_timestamp())", symbol, fixture.app(), "a".repeat(64), fixture.user());
        jdbc.update("INSERT INTO crash_symbolication_job(app_id,app_version,state,lease_owner,lease_expires_at,succeeded_count) VALUES (?,'1.0','running',?,clock_timestamp()+interval '1 minute',7)", fixture.app(), UUID.randomUUID());
        assertThrows(RuntimeException.class, () -> fixture.flyway().migrate());
        jdbc.update("UPDATE crash_symbolication_job SET state='idle',lease_owner=NULL,lease_expires_at=NULL");
        long version = jdbc.queryForObject("SELECT nextval('crash_symbolication_state_version')", Long.class);
        jdbc.update("INSERT INTO crash_symbolication_publication(app_id,event_id,build_id,app_version,event_time,expires_at,state_version,symbol_id,symbol_revision,symbol_sha256,result_sha256,pending_payload) VALUES (?,'fixed','legacy','1.0',clock_timestamp()-interval '1 day',clock_timestamp()+interval '29 days',?,?,3,?,?,'fixed-payload')", fixture.app(), version, symbol, "a".repeat(64), "b".repeat(64));
        assertThrows(RuntimeException.class, () -> fixture.flyway().migrate());
        assertEquals("fixed-payload", jdbc.queryForObject("SELECT pending_payload FROM crash_symbolication_publication", String.class));
        jdbc.update("UPDATE crash_symbolication_publication SET pending_payload=NULL,published_at=clock_timestamp()");
        fixture.flyway().migrate();
        assertEquals("jvm", jdbc.queryForObject("SELECT crash_kind FROM crash_symbolication_job", String.class));
        assertEquals(7, jdbc.queryForObject("SELECT succeeded_count FROM crash_symbolication_job", Integer.class));
        assertEquals(symbol, jdbc.queryForObject("SELECT symbol_id FROM crash_symbolication_publication", UUID.class));
        assertEquals("a".repeat(64), jdbc.queryForObject("SELECT symbol_sha256 FROM crash_symbolication_publication", String.class));
        assertEquals(version, jdbc.queryForObject("SELECT last_value FROM crash_symbolication_state_version", Long.class));
        jdbc.update("INSERT INTO crash_symbolication_job(app_id,app_version,crash_kind,state) VALUES (?,'1.0','native','waiting_symbols')", fixture.app());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM crash_symbolication_job WHERE app_id=? AND app_version='1.0'", Integer.class, fixture.app()));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO crash_symbolication_job(app_id,app_version,crash_kind,state) VALUES (?,'1.0','native','waiting_symbols')", fixture.app()));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO crash_symbolication_job(app_id,app_version,crash_kind,state) VALUES (?,'2.0','native','waiting_mapping')", fixture.app()));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE crash_symbolication_job SET published_count=-1 WHERE crash_kind='native'"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE crash_symbolication_publication SET symbol_revision=NULL WHERE event_id='fixed'"));
        jdbc.update("INSERT INTO crash_symbolication_publication(app_id,event_id,build_id,app_version,event_time,expires_at,state_version,crash_kind,base_state_version,result_sha256,pending_payload) VALUES (?,'native','build','1.0',clock_timestamp()-interval '1 day',clock_timestamp()+interval '29 days',2,'native',0,?,'native-payload')", fixture.app(), "c".repeat(64));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE crash_symbolication_publication SET symbol_id=? WHERE event_id='native'", symbol));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE crash_symbolication_publication SET base_state_version=state_version WHERE event_id='native'"));
    }
    /** 有效租约或未确认字节都阻止切换，排空后不重写旧文件、来源或序列。 */
    @Test
    void refusesInflightWorkAndPreservesRetiredJobsAndPublishedSources() {
        var fixture = fixture("17");
        var jdbc = fixture.jdbc();
        UUID symbol = UUID.randomUUID();
        jdbc.update("INSERT INTO app_symbol_file(symbol_id,app_id,build_id,revision,storage_key,original_filename,size_bytes,sha256,uploaded_by,uploaded_at,updated_at) VALUES (?,?,'legacy',3,'legacy.mapping','mapping.txt',10,?,?,clock_timestamp(),clock_timestamp())", symbol, fixture.app(), "a".repeat(64), fixture.user());
        jdbc.update("INSERT INTO app_symbol_file_audit(audit_id,symbol_id,app_id,build_id,new_revision,new_sha256,changed_by,changed_at) VALUES (?,?,?,'legacy',3,?,?,clock_timestamp())", UUID.randomUUID(), symbol, fixture.app(), "a".repeat(64), fixture.user());
        jdbc.update("INSERT INTO crash_symbolication_job(app_id,build_id,state,lease_owner,lease_expires_at,succeeded_count) VALUES (?,'legacy','running',?,clock_timestamp()+interval '1 minute',7)", fixture.app(), UUID.randomUUID());
        assertThrows(RuntimeException.class, () -> fixture.flyway().migrate());
        jdbc.update("UPDATE crash_symbolication_job SET lease_owner=NULL,lease_expires_at=NULL,state='idle'");
        long version = jdbc.queryForObject("SELECT nextval('crash_symbolication_state_version')", Long.class);
        jdbc.update("INSERT INTO crash_symbolication_publication(app_id,event_id,build_id,event_time,expires_at,state_version,symbol_id,symbol_revision,symbol_sha256,result_sha256,pending_payload) VALUES (?,'fixed','legacy',clock_timestamp()-interval '1 day',clock_timestamp()+interval '29 days',?,?,3,?,?,'original-result-bytes')", fixture.app(), version, symbol, "a".repeat(64), "b".repeat(64));
        assertThrows(RuntimeException.class, () -> fixture.flyway().migrate());
        assertEquals("original-result-bytes", jdbc.queryForObject("SELECT pending_payload FROM crash_symbolication_publication", String.class));
        jdbc.update("UPDATE crash_symbolication_publication SET pending_payload=NULL,published_at=clock_timestamp()");
        fixture.flyway().migrate();
        assertEquals("waiting_mapping", jdbc.queryForObject("SELECT state FROM crash_symbolication_job WHERE app_version IS NULL", String.class));
        assertEquals("legacy_unversioned", jdbc.queryForObject("SELECT error_category FROM crash_symbolication_job WHERE app_version IS NULL", String.class));
        assertEquals(7, jdbc.queryForObject("SELECT succeeded_count FROM crash_symbolication_job WHERE app_version IS NULL", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM crash_symbolication_job WHERE app_version IS NOT NULL", Integer.class));
        assertEquals(version, jdbc.queryForObject("SELECT last_value FROM crash_symbolication_state_version", Long.class));
        assertEquals(symbol, jdbc.queryForObject("SELECT symbol_id FROM crash_symbolication_publication", UUID.class));
        assertEquals("b".repeat(64), jdbc.queryForObject("SELECT result_sha256 FROM crash_symbolication_publication", String.class));
        assertNull(jdbc.queryForObject("SELECT app_version FROM crash_symbolication_publication", String.class));
        assertEquals("legacy.mapping", jdbc.queryForObject("SELECT storage_key FROM app_symbol_file", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM app_symbol_file_audit", Integer.class));
    }
    /** 混合十万登记按类型和版本在数据库内分页，只返回五十一项元数据。 */
    @Test
    void usesVersionPageIndexForOneHundredThousandMixedRegistrations() throws Exception {
        var fixture = fixture("19");
        var jdbc = fixture.jdbc();
        jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,native_abi,elf_build_id,
                  has_function_symbols,has_debug_info,has_debug_line,revision,storage_key,original_filename,size_bytes,sha256,uploaded_by,uploaded_at,updated_at)
                SELECT gen_random_uuid(),?,CASE WHEN n%2=0 THEN 'MAPPING' ELSE 'NATIVE_SO' END,'v-'||(n%100),
                  CASE WHEN n%2=0 THEN 'b-'||n END,CASE WHEN n%2=1 THEN 'arm64-v8a' END,
                  CASE WHEN n%2=1 THEN lpad(to_hex(n),40,'0') END,
                  CASE WHEN n%2=1 THEN true END,CASE WHEN n%2=1 THEN false END,CASE WHEN n%2=1 THEN false END,
                  1,gen_random_uuid()||'.mapping','fixture',10,repeat('a',64),?,clock_timestamp(),clock_timestamp()
                FROM generate_series(1,100000) AS n
                """, fixture.app(), fixture.user());
        jdbc.execute("ANALYZE app_symbol_file");
        String sql = "SELECT symbol_id,app_version,build_id FROM app_symbol_file WHERE app_id=? AND symbol_type='MAPPING' AND app_version='v-50' AND deleted_at IS NULL AND build_id IS NOT NULL ORDER BY updated_at DESC,symbol_id DESC LIMIT 51";
        String plan = jdbc.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) " + sql, String.class, fixture.app());
        assertNotNull(plan);
        assertTrue(plan.contains("app_symbol_file_version_page_idx"), plan);
        assertTrue(plan.contains("Index Scan"), plan);
        assertEquals(51, jdbc.queryForList(sql, fixture.app()).size());
        Files.createDirectories(Path.of("build/query-evidence"));
        Files.writeString(Path.of("build/query-evidence/versioned-symbol-list.json"), plan);
    }

    /** V24 部分索引支撑十万混合登记的版本聚合分页与旧无版本统计，且执行计划命中索引。 */
    @Test
    void usesVersionSummaryAndLegacyIndexesForOneHundredThousandMixedRegistrations() throws Exception {
        var fixture = fixture("24");
        var jdbc = fixture.jdbc();
        jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,native_abi,elf_build_id,
                  has_function_symbols,has_debug_info,has_debug_line,revision,storage_key,original_filename,size_bytes,sha256,uploaded_by,uploaded_at,updated_at)
                SELECT gen_random_uuid(),?,CASE WHEN n<=200 OR n%5=0 THEN 'MAPPING' ELSE 'NATIVE_SO' END,'v-'||(n%200),
                  CASE WHEN n<=200 THEN NULL WHEN n%5=0 THEN 'b-'||n END,
                  CASE WHEN n>200 AND n%5<>0 THEN (ARRAY['arm64-v8a','armeabi-v7a','x86','x86_64'])[1 + ((n / 200) % 4)] END,
                  CASE WHEN n>200 AND n%5<>0 THEN lpad(to_hex(n),40,'0') END,
                  CASE WHEN n>200 AND n%5<>0 THEN true END,CASE WHEN n>200 AND n%5<>0 THEN true END,CASE WHEN n>200 AND n%5<>0 THEN false END,
                  1,gen_random_uuid()||'.mapping','fixture',10,repeat('a',64),?,
                  clock_timestamp() - ((n%500) * interval '1 second'),
                  clock_timestamp() - ((n%500) * interval '1 second')
                FROM generate_series(1,100000) AS n
                """, fixture.app(), fixture.user());
        jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,revision,storage_key,original_filename,size_bytes,sha256,uploaded_by,uploaded_at,updated_at)
                SELECT gen_random_uuid(),?,'MAPPING',NULL,'legacy-'||n,1,gen_random_uuid()||'.mapping','legacy.txt',10,repeat('b',64),?,clock_timestamp(),clock_timestamp()
                FROM generate_series(1,25) AS n
                """, fixture.app(), fixture.user());
        jdbc.execute("VACUUM ANALYZE app_symbol_file");

        String summarySql = """
                SELECT app_version,
                       COALESCE(BOOL_OR(symbol_type = 'MAPPING' AND build_id IS NULL), FALSE) AS has_default_mapping,
                       COUNT(*) FILTER (WHERE symbol_type = 'MAPPING' AND build_id IS NOT NULL) AS build_mapping_count,
                       COUNT(*) FILTER (WHERE symbol_type = 'MAPPING') AS mapping_count,
                       COUNT(*) FILTER (WHERE symbol_type = 'NATIVE_SO') AS native_so_count,
                       ARRAY_AGG(DISTINCT native_abi ORDER BY native_abi) FILTER (WHERE symbol_type = 'NATIVE_SO') AS native_abis,
                       MAX(updated_at) AS latest_updated_at
                FROM app_symbol_file
                WHERE app_id = ? AND deleted_at IS NULL AND app_version IS NOT NULL
                GROUP BY app_version
                HAVING BOOL_OR(symbol_type = 'NATIVE_SO' AND native_abi = 'arm64-v8a')
                ORDER BY MAX(updated_at) DESC, app_version DESC
                LIMIT 51
                """;
        long startNanos = System.nanoTime();
        String summaryPlan = jdbc.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) " + summarySql, String.class, fixture.app());
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertNotNull(summaryPlan);
        assertTrue(summaryPlan.contains("app_symbol_file_version_summary_idx"), summaryPlan);
        assertTrue(elapsedMs < 5_000, "版本聚合查询耗时超出性能边界: " + elapsedMs + "ms");
        assertEquals(51, jdbc.queryForList(summarySql, fixture.app()).size());

        String legacySql = "SELECT COUNT(*) FROM app_symbol_file WHERE app_id = ? AND deleted_at IS NULL AND app_version IS NULL";
        String legacyPlan = jdbc.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) " + legacySql, String.class, fixture.app());
        assertNotNull(legacyPlan);
        assertTrue(legacyPlan.contains("app_symbol_file_legacy_unversioned_idx"), legacyPlan);
        assertEquals(25L, jdbc.queryForObject(legacySql, Long.class, fixture.app()));

        Files.createDirectories(Path.of("build/query-evidence"));
        Files.writeString(Path.of("build/query-evidence/symbol-version-summary.json"), summaryPlan);
        Files.writeString(Path.of("build/query-evidence/symbol-legacy-count.json"), legacyPlan);
    }

    /** V27 迁移保留存量记录默认为 WEB，允许 BUILD_PLUGIN 空用户并拒绝非法来源组合。 */
    @Test
    void migratesSymbolUploadSourceAndEnforcesActorConstraints() {
        var fixture = fixture("26");
        var jdbc = fixture.jdbc();
        UUID existingSymbol = UUID.randomUUID();
        UUID existingAudit = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,revision,storage_key,
                  original_filename,size_bytes,sha256,uploaded_by,uploaded_at,updated_at)
                VALUES (?,?,'MAPPING','1.0.0','legacy-web-build',1,'web.mapping','mapping.txt',16,?,?,clock_timestamp(),clock_timestamp())
                """, existingSymbol, fixture.app(), "a".repeat(64), fixture.user());
        jdbc.update("""
                INSERT INTO app_symbol_file_audit(audit_id,symbol_id,app_id,symbol_type,app_version,build_id,
                  new_revision,new_sha256,changed_by,changed_at,action)
                VALUES (?,?,?,'MAPPING','1.0.0','legacy-web-build',1,?,?,clock_timestamp(),'UPSERT')
                """, existingAudit, existingSymbol, fixture.app(), "a".repeat(64), fixture.user());

        // 执行 V27 迁移并验证存量数据默认归类为 WEB 且原用户标识保持不变。
        fixture.flyway().migrate();
        assertEquals("WEB", jdbc.queryForObject("SELECT upload_source FROM app_symbol_file WHERE symbol_id=?", String.class, existingSymbol));
        assertEquals(fixture.user(), jdbc.queryForObject("SELECT uploaded_by FROM app_symbol_file WHERE symbol_id=?", UUID.class, existingSymbol));
        assertEquals("WEB", jdbc.queryForObject("SELECT actor_source FROM app_symbol_file_audit WHERE audit_id=?", String.class, existingAudit));
        assertEquals(fixture.user(), jdbc.queryForObject("SELECT changed_by FROM app_symbol_file_audit WHERE audit_id=?", UUID.class, existingAudit));

        // 合法的 BUILD_PLUGIN 记录允许 uploaded_by / changed_by 为空。
        UUID buildSymbol = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,revision,storage_key,
                  original_filename,size_bytes,sha256,uploaded_by,upload_source,uploaded_at,updated_at)
                VALUES (?,?,'MAPPING','1.0.0','plugin-build-1',1,'plugin.mapping','mapping.txt',16,?,NULL,'BUILD_PLUGIN',clock_timestamp(),clock_timestamp())
                """, buildSymbol, fixture.app(), "b".repeat(64));
        jdbc.update("""
                INSERT INTO app_symbol_file_audit(audit_id,symbol_id,app_id,symbol_type,app_version,build_id,
                  new_revision,new_sha256,changed_by,actor_source,changed_at,action)
                VALUES (?,?,?,'MAPPING','1.0.0','plugin-build-1',1,?,NULL,'BUILD_PLUGIN',clock_timestamp(),'UPSERT')
                """, UUID.randomUUID(), buildSymbol, fixture.app(), "b".repeat(64));

        // 互斥 CHECK 约束必须拒绝 WEB 空用户、BUILD_PLUGIN 非空用户以及未知来源枚举。
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,revision,storage_key,
                  original_filename,size_bytes,sha256,uploaded_by,upload_source,uploaded_at,updated_at)
                VALUES (?,?,'MAPPING','1.0.0','bad-web',1,'bad1.mapping','mapping.txt',16,?,NULL,'WEB',clock_timestamp(),clock_timestamp())
                """, UUID.randomUUID(), fixture.app(), "c".repeat(64)));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,revision,storage_key,
                  original_filename,size_bytes,sha256,uploaded_by,upload_source,uploaded_at,updated_at)
                VALUES (?,?,'MAPPING','1.0.0','bad-plugin',1,'bad2.mapping','mapping.txt',16,?,?,'BUILD_PLUGIN',clock_timestamp(),clock_timestamp())
                """, UUID.randomUUID(), fixture.app(), "d".repeat(64), fixture.user()));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO app_symbol_file(symbol_id,app_id,symbol_type,app_version,build_id,revision,storage_key,
                  original_filename,size_bytes,sha256,uploaded_by,upload_source,uploaded_at,updated_at)
                VALUES (?,?,'MAPPING','1.0.0','bad-unknown',1,'bad3.mapping','mapping.txt',16,?,NULL,'UNKNOWN',clock_timestamp(),clock_timestamp())
                """, UUID.randomUUID(), fixture.app(), "e".repeat(64)));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO app_symbol_file_audit(audit_id,symbol_id,app_id,symbol_type,app_version,build_id,
                  new_revision,new_sha256,changed_by,actor_source,changed_at,action)
                VALUES (?,?,?,'MAPPING','1.0.0','plugin-build-1',2,?,NULL,'WEB',clock_timestamp(),'UPSERT')
                """, UUID.randomUUID(), buildSymbol, fixture.app(), "f".repeat(64)));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO app_symbol_file_audit(audit_id,symbol_id,app_id,symbol_type,app_version,build_id,
                  new_revision,new_sha256,changed_by,actor_source,changed_at,action)
                VALUES (?,?,?,'MAPPING','1.0.0','plugin-build-1',2,?,?,'BUILD_PLUGIN',clock_timestamp(),'UPSERT')
                """, UUID.randomUUID(), buildSymbol, fixture.app(), "f".repeat(64), fixture.user()));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO app_symbol_file_audit(audit_id,symbol_id,app_id,symbol_type,app_version,build_id,
                  new_revision,new_sha256,changed_by,actor_source,changed_at,action)
                VALUES (?,?,?,'MAPPING','1.0.0','plugin-build-1',2,?,NULL,'UNKNOWN',clock_timestamp(),'UPSERT')
                """, UUID.randomUUID(), buildSymbol, fixture.app(), "f".repeat(64)));
    }
}
