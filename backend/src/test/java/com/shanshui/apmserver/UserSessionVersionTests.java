package com.shanshui.apmserver;

import com.shanshui.apmserver.identity.internal.domain.AppUser;
import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class UserSessionVersionTests {
    /** 只有密码重置和实际停用会撤销登录。 */
    @Test
    void versionsCredentials() {
        // 初始账号。
        var user = new AppUser(UUID.randomUUID(), "a@example.org", "甲", "old",
                UserStatus.ACTIVE, Instant.EPOCH, Instant.EPOCH);
        user.updateDisplayName("乙", Instant.now());
        assertThat(user.getDisplayName()).isEqualTo("乙");
        assertThat(user.getSessionVersion()).isZero();
        user.resetPassword("new", Instant.now());
        assertThat(user.getPasswordHash()).isEqualTo("new");
        assertThat(user.getSessionVersion()).isOne();
        user.changeStatus(UserStatus.DISABLED, Instant.now());
        user.changeStatus(UserStatus.DISABLED, Instant.now());
        user.changeStatus(UserStatus.ACTIVE, Instant.now());
        assertThat(user.getSessionVersion()).isEqualTo(2);
    }

    /** 核对已有数据的默认值与索引列顺序。 */
    @Test
    void migrationConstraints() throws Exception {
        assertThat(Files.readString(Path.of("src/main/resources/db/migration/V26__user_management_session_guard.sql")))
                .contains("principal_name TYPE VARCHAR(320)", "session_version BIGINT NOT NULL DEFAULT 0",
                        "apm_user(status, created_at DESC, id)", "app_member(app_id, role, created_at ASC, user_id)");
    }
}
