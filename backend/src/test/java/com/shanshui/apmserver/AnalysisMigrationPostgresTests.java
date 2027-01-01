package com.shanshui.apmserver;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** 在隔离真实 PostgreSQL 中验证旧数据切换，禁止迁移伪造停止。 */
@Testcontainers(disabledWithoutDocker = true)
class AnalysisMigrationPostgresTests {
    /** 每组测试独立容器，绝不操作开发数据。 */
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    /** 每项测试独立 schema，故失败可安全检查迁移回滚。 */
    private String schema;
    /** 当前隔离 schema 的数据库操作。 */
    private JdbcTemplate jdbc;
    /** 无敏感合成用户。 */
    private UUID userId;
    /** 合成应用。 */
    private UUID appId;
    /** 唯一旧任务。 */
    private UUID taskId;
    /** 唯一旧执行身份。 */
    private UUID credentialId;
    /** 旧 JSON 原始字节，必须原样保留。 */
    private final String evidence = "{\"schemaVersion\":1,\"source\":{\"commitSha\":\"" + "a".repeat(40) + "\"}}";

    /** 建立 V13 的真实空库基线。 */
    @BeforeEach
    void setup() {
        schema = "migration_" + UUID.randomUUID().toString().replace("-", "");
        migrate("13");
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl()+(POSTGRES.getJdbcUrl().contains("?") ? "&" : "?")+"currentSchema="+schema, POSTGRES.getUsername(), POSTGRES.getPassword()));
        userId = UUID.randomUUID(); appId = UUID.randomUUID(); taskId = UUID.randomUUID(); credentialId = UUID.randomUUID();
        jdbc.update("INSERT INTO apm_user VALUES (?,'migration@example.invalid','迁移测试','unused','ACTIVE',clock_timestamp(),clock_timestamp())", userId);
        jdbc.update("INSERT INTO apm_app VALUES (?,'com.example.migration','迁移测试',NULL,?,clock_timestamp(),clock_timestamp())", appId, userId);
        jdbc.update("INSERT INTO analysis_build_revision(app_id,build_id,revision,repository_id,commit_sha,obfuscated,enabled,verification_basis,verified_by) VALUES (?,'probe',1,'performance',?,false,true,'受控测试',?)", appId, "a".repeat(40), userId);
        jdbc.update("INSERT INTO analysis_build_current(app_id,build_id,revision) VALUES (?,'probe',1)", appId);
        jdbc.update("INSERT INTO analysis_worker_credential(credential_id,app_id,repository_id,analysis_type,name,token_sha256,display_prefix,created_by) VALUES (?,?,'performance','ANALYZE','迁移测试',?,'test-only',?)", credentialId, appId, "c".repeat(64), userId);
    }

    /** 固定版本目标；无目标时执行新增迁移。 */
    private void migrate(String target) {
        // Flyway 在专用 schema 内自动创建管理表，不修改已发布脚本。
        var configuration = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).schemas(schema).defaultSchema(schema);
        if (target != null) configuration.target(target);
        configuration.load().migrate();
    }

    /** 插入真实外键约束下的旧任务，状态作为切换门禁。 */
    private void task(String state) {
        jdbc.update("INSERT INTO crash_analysis_task(task_id,app_id,event_id,idempotency_key,created_by,build_id,fingerprint,mapping_revision,state,model_config,evidence_id,evidence,evidence_text,evidence_sha256) VALUES (?,?,'event',?,?,'probe','fingerprint',1,?,'{}'::jsonb,?,?::jsonb,?,?)",
                taskId, appId, UUID.randomUUID(), userId, state, UUID.randomUUID(), evidence, evidence,
                com.shanshui.apmserver.agent.internal.AnalysisEvidence.digest(evidence));
    }

    /** 保存真实旧 Run，结果与停止审计不允许被切换改写。 */
    private UUID run(boolean stopped) {
        UUID id = UUID.randomUUID(); // 隔离分配标识。
        jdbc.update("INSERT INTO crash_analysis_run(run_id,task_id,app_id,credential_id,request_id,attempt,state,lease_generation,lease_sha256,lease_expires_at,deadline_at,stop_confirmed,local_tools_stopped,host_stop_state,stopped_by,stop_basis,result,result_text,result_sha256) VALUES (?,?,?,?,?,1,'SUCCEEDED',1,?,clock_timestamp(),clock_timestamp(),?,true,?,?,?,?::jsonb,?,?)",
                id, taskId, appId, credentialId, UUID.randomUUID(), "d".repeat(64), stopped, stopped ? "CONFIRMED" : "UNKNOWN", stopped ? userId : null,
                stopped ? "真实受控停止审计" : null, evidence, evidence, com.shanshui.apmserver.agent.internal.AnalysisEvidence.digest(evidence));
        return id;
    }

    /** 已停止旧数据升级，历史正文和审计保持原事实。 */
    @Test
    void preservesHistoricalBytesAndAuditAndRemovesRegistration() {
        task("SUCCEEDED");
        UUID runId = run(true); // 已确认的旧分配。
        migrate("14");
        assertEquals(evidence, jdbc.queryForObject("SELECT evidence_text FROM crash_analysis_task WHERE task_id=?",String.class,taskId));
        assertEquals(evidence, jdbc.queryForObject("SELECT result_text FROM crash_analysis_run WHERE run_id=?",String.class,runId));
        assertEquals("真实受控停止审计",jdbc.queryForObject("SELECT stop_basis FROM crash_analysis_run WHERE run_id=?",String.class,runId));
        assertNull(jdbc.queryForObject("SELECT snapshot_id FROM crash_analysis_run WHERE run_id=?",UUID.class,runId));
        assertNull(jdbc.queryForObject("SELECT to_regclass(?)",String.class,schema+".analysis_build_revision"));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND table_name IN ('crash_analysis_task','analysis_worker_credential') AND column_name IN ('build_id','mapping_revision','model_config','repository_id','analysis_type')",Integer.class,schema));
        assertNotNull(jdbc.queryForObject("SELECT to_regclass(?)",String.class,schema+".app_symbol_file"));
    }

    /** 活动旧任务必须先明确结束，失败迁移不能删除结构。 */
    @Test
    void refusesActiveTaskAndCanMigrateAfterCancellation() {
        task("READY");
        assertThrows(RuntimeException.class, () -> migrate("14"));
        assertNotNull(jdbc.queryForObject("SELECT to_regclass(?)",String.class,schema+".analysis_build_revision"));
        jdbc.update("UPDATE crash_analysis_task SET state='CANCELLED' WHERE task_id=?",taskId);
        migrate("14");
    }

    /** 成功报告与材料关闭不能替代实际宿主停止。 */
    @Test
    void refusesUnknownHostStopAndPreservesItsAudit() {
        task("SUCCEEDED");
        UUID runId = run(false); // 没有确认停止的历史分配。
        assertThrows(RuntimeException.class, () -> migrate("14"));
        assertFalse(jdbc.queryForObject("SELECT stop_confirmed FROM crash_analysis_run WHERE run_id=?",Boolean.class,runId));
        assertEquals("UNKNOWN",jdbc.queryForObject("SELECT host_stop_state FROM crash_analysis_run WHERE run_id=?",String.class,runId));
    }

    /** 验证多应用同事件、空任务、不同报告时间和已清理的旧执行。 */
    @Test
    void dropsAllLegacyReports() {
        task("SUCCEEDED");
        run(true); // 较早的旧报告。
        jdbc.update("UPDATE crash_analysis_run SET finished_at=now()-interval '1 day'");
        taskId = UUID.randomUUID();
        task("SUCCEEDED");
        run(true); // 同一应用同一事件的第二份报告。
        taskId = UUID.randomUUID();
        task("CANCELLED");
        UUID original = appId; // 保存原应用以验证分组。
        appId = UUID.randomUUID();
        jdbc.update("INSERT INTO apm_app VALUES (?,'com.example.second','第二应用',NULL,?,now(),now())",appId,userId);
        credentialId = UUID.randomUUID();
        jdbc.update("INSERT INTO analysis_build_revision(app_id,build_id,revision,repository_id,commit_sha,obfuscated,enabled,verification_basis,verified_by) VALUES (?,'probe',1,'performance',?,false,true,'受控测试',?)", appId, "a".repeat(40), userId);
        jdbc.update("INSERT INTO analysis_worker_credential(credential_id,app_id,repository_id,analysis_type,name,token_sha256,display_prefix,created_by) VALUES (?,?,'performance','ANALYZE','迁移测试',?,'test-only',?)", credentialId, appId, "b".repeat(64), userId);
        taskId = UUID.randomUUID();
        task("SUCCEEDED");
        UUID expired = run(true); // 仅剩摘要的记录。
        jdbc.update("UPDATE crash_analysis_run SET result=NULL,result_text=NULL WHERE run_id=?",expired);
        jdbc.update("UPDATE crash_analysis_task SET content_expired=true WHERE task_id=?",taskId);
        // 应用查询凭据独立于旧 Worker 凭据，应继续保留。
        UUID tokenId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO app_query_token(id,app_id,name,token_digest,display_prefix,created_by,created_at,expires_at)
                VALUES (?,?,'保留凭据',sha256('test'::bytea),'test',?,now(),now()+interval '90 days')
                """,tokenId,original,userId);
        migrate(null);
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM analysis_report",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM analysis_report_repair",Integer.class));
        assertNull(jdbc.queryForObject("SELECT to_regclass('crash_analysis_report_repair')",String.class));
        assertNull(jdbc.queryForObject("SELECT to_regclass('crash_analysis_report')",String.class));
        assertEquals(4, jdbc.queryForObject("""
                SELECT count(*) FROM pg_indexes WHERE schemaname=? AND indexname IN
                ('analysis_report_event_page_idx','analysis_report_expiry_idx',
                 'analysis_report_repair_report_idx','analysis_report_repair_expiry_idx')
                """, Integer.class, schema));
        // 验证空指纹和事件类型一致性。
        jdbc.update("""
                INSERT INTO analysis_report(report_id,app_id,event_type,event_id,idempotency_key,evidence_id,
                evidence_sha256,schema_version,conclusion,repair_status,verification_status,result,result_text,result_sha256)
                SELECT gen_random_uuid(),?,'memory-leak','sample',gen_random_uuid(),gen_random_uuid(),
                repeat('a',64),6,'INSUFFICIENT_EVIDENCE','NOT_REQUESTED','UNKNOWN',body::jsonb,body,repeat('b',64)
                FROM (VALUES ('{"schemaVersion":6,"eventType":"memory-leak"}')) t(body)
                """, original);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE analysis_report SET event_type='anr'"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE analysis_report SET schema_version=5"));
        assertEquals(original,jdbc.queryForObject("SELECT app_id FROM app_query_token WHERE id=?",UUID.class,tokenId));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM apm_app WHERE app_id IN (?,?)",Integer.class,original,appId));
        for (String table : java.util.List.of("crash_analysis_task","crash_analysis_run","analysis_worker_credential")) {
            assertNull(jdbc.queryForObject("SELECT to_regclass(?)",String.class,schema+"."+table));
        }
    }

    /** 旧报告摘要异常也不阻止直接删除。 */
    @Test
    void discardsMalformedLegacyReport() {
        task("SUCCEEDED");
        run(true);
        migrate("27");
        jdbc.update("UPDATE crash_analysis_run SET result_sha256=repeat('0',64)");
        migrate(null);
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM analysis_report",Integer.class));
    }
}
