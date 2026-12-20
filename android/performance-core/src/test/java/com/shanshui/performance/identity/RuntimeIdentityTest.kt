package com.shanshui.performance.identity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 运行身份生成、主子进程隔离和 UUID v4 校验测试。 */
class RuntimeIdentityTest {
    /** 旧版本只读取 NUL 前首段，系统接口不可用时保守关闭。 */
    @Test fun selectsProcessSource() {
        for (api in 23..30) {
            // 错用另一分支时正样本会失败。
            fun checkName(name: String?) = RuntimeIdentityProvider.matchesProcess("demo", api,
                { if (api >= 28) name else null }, { if (api < 28) name?.plus("\u0000args") else null })
            assertEquals(true, checkName("demo"))
            assertEquals(false, checkName("demo:child"))
            assertEquals(false, checkName(""))
            assertEquals(false, checkName(null))
            assertEquals(false, RuntimeIdentityProvider.matchesProcess("demo", api, { error("system") }, { error("proc") }))
        }
    }

    /** 验证主进程沿用 sessionId 作为 processId。 */
    @Test
    fun mainProcessUsesSessionIdAsProcessId() {
        val identity = RuntimeIdentityProvider.createForTesting(
            isMainProcess = true,
            uuidGenerator = { "11111111-1111-4111-8111-111111111111" },
        )
        assertEquals(identity.sessionId, identity.processId)
    }

    /** 验证子进程使用独立 processId。 */
    @Test
    fun childProcessUsesIndependentProcessId() {
        var nextId = 0
        val ids = listOf(
            "11111111-1111-4111-8111-111111111111",
            "22222222-2222-4222-8222-222222222222",
        )
        val identity = RuntimeIdentityProvider.createForTesting(
            isMainProcess = false,
            uuidGenerator = { ids[nextId++] },
        )
        assertNotEquals(identity.sessionId, identity.processId)
        assertEquals(ids[0], identity.sessionId)
        assertEquals(ids[1], identity.processId)
    }

    /** 验证身份拒绝非规范 UUID v4。 */
    @Test
    fun rejectsNonCanonicalUuidV4() {
        assertThrows(IllegalArgumentException::class.java) {
            RuntimeIdentity(
                sessionId = "11111111-1111-4111-8111-111111111111",
                processId = "11111111-1111-4111-8111-11111111111z",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            RuntimeIdentity(
                sessionId = "11111111-1111-4111-8111-111111111111",
                processId = "11111111-1111-1111-8111-111111111111",
            )
        }
    }
}
