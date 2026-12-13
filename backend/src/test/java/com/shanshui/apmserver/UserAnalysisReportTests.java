package com.shanshui.apmserver;

import com.shanshui.apmserver.platform.api.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** 在临时表验证报告设备摘要升级，不修改已有报告。 */
class UserAnalysisReportTests {
    /** 不完整的回填必须中止，补齐后可以重复执行并保留幂等键。 */
    @Test
    @EnabledIfEnvironmentVariable(named="UA_ISOLATED_PORT",matches="[0-9]+")
    void verifiesReportMigration() throws Exception {
        // 本地隔离实例。
        var config = new ClickHouseProperties();
        config.setUrl("http://127.0.0.1:"+System.getenv("UA_ISOLATED_PORT"));
        config.setUsername("default");
        // 使用测试专有表。
        var client = new ClickHouseHttpClient(config);
        // 仅使用受控表名。
        String table = "apm.test_digest_"+UUID.randomUUID().toString().replace("-","");
        // 真实增量脚本。
        String ddl = Files.readString(Path.of("src/main/resources/db/clickhouse/016_unify_report_device_digest.sql"))
                .replace("apm.apm_memory_report",table);
        client.execute("CREATE TABLE "+table+" (anonymous_device_id String,analysis_device_id String,payload_hash String) ENGINE=MergeTree ORDER BY tuple()");
        try {
            client.execute("INSERT INTO "+table+" VALUES (repeat('a',64),'','unchanged')");
            assertThatThrownBy(()->migrate(client,ddl)).isInstanceOf(RuntimeException.class);
            client.execute("ALTER TABLE "+table+" UPDATE analysis_device_id=repeat('b',64) WHERE 1 SETTINGS mutations_sync=1");
            migrate(client,ddl);
            migrate(client,ddl);
            assertThat(client.execute("SELECT * FROM "+table).trim()).isEqualTo("b".repeat(64)+"\tunchanged");
        } finally {
            client.execute("DROP TABLE "+table);
        }
    }

    /** 按脚本顺序执行，任意错误立即退出。 */
    private void migrate(ClickHouseHttpClient client,String ddl) {
        for (String command : ddl.split(";")) if (!command.isBlank()) client.execute(command);
    }
}
