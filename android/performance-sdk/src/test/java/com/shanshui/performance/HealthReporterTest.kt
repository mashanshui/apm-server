package com.shanshui.performance

import com.google.gson.JsonParser
import com.shanshui.performance.remoteconfig.AnrRemoteDto
import com.shanshui.performance.remoteconfig.RemoteConfigMerger
import com.shanshui.performance.remoteconfig.RemoteConfigSectionsDto
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 独立观测的身份、采样、日切和可靠性边界。 */
class HealthReporterTest {
    /** 主进程开关与远程配置结果。 */
    @Test fun appliesOnlyEffectiveMonitors() {
        // 本地授权默认关闭。
        val local = PerformanceConfig()
        assertFalse(observesMain(local.healthEnabled,"a","a"))
        assertFalse(observesMain(true,"a","b"))
        assertTrue(observesMain(true,"a","a"))
        // 验证合并后的冷启动采样。
        val merged = RemoteConfigMerger.mergeStrict(local, RemoteConfigSectionsDto(
            anr = AnrRemoteDto(enabled = true, uploadEnabled = true, sampleRate = 0.0)))
        val effective = RemoteConfigMerger.applySampling(merged, "device")
        assertEquals(mapOf("jvm" to "enabled","native" to "failed","anr" to "sampled_out"),
            healthStates(merged,effective,true,false,false))
        assertEquals("disabled", healthStates(local,local,true,true,true)["anr"])
        assertEquals("enabled", healthStates(merged,merged,true,true,true)["anr"])
    }

    /** 后台拉起、分屏、旋转及跨越上海午夜。 */
    @Test fun observesOncePerVisibleDay() {
        // UTC 16 点为北京时间午夜。
        val midnight = 16*3600000L
        val visible = HealthVisibility()
        assertFalse(visible.update(0, midnight-10))
        assertTrue(visible.update(1, midnight-9))
        assertFalse(visible.update(1, midnight-8))
        assertFalse(visible.update(-1, midnight-7))
        assertFalse(visible.update(-1, midnight-6))
        assertFalse(visible.update(1, midnight-5))
        assertTrue(visible.update(0, midnight))
        assertFalse(visible.update(0, midnight+1))
        assertFalse(visible.update(-1, midnight+2))
        assertFalse(visible.update(0, midnight+86400000))
        assertTrue(visible.update(1, midnight+86400001))
    }

    /** 同时限制条数、体积与时间，跨目标生效。 */
    @Test fun limitsDiskAndRetainsLatest() {
        // 专属临时目录。
        val root = Files.createTempDirectory("health-test").toFile()
        try {
            repeat(514) { File(root, "a/${1000+it}.json").apply { parentFile!!.mkdirs(); writeText("x") } }
            assertEquals(2,trimHealthFiles(root,System.currentTimeMillis()))
            assertFalse(File(root,"a/1000.json").exists())
            File(root,"b/2000.json").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1048576)) }
            assertEquals(512,trimHealthFiles(root,System.currentTimeMillis()))
            assertEquals(1,trimHealthFiles(root,System.currentTimeMillis()+2592000001L))
        } finally { root.deleteRecursively() }
    }

    /** 只有匹配确认才能删除磁盘原件。 */
    @Test fun checksAcknowledgement() {
        // 重复事件也可以出队。
        val ack = JsonParser.parseString("""{"requestId":"r","accepted":0,"duplicate":1,"rejected":0,"retryable":false,"errors":[]}""").asJsonObject
        assertTrue(healthAcknowledged(ack,"r","e"))
        assertFalse(healthAcknowledged(ack,"other","e"))
        ack.addProperty("retryable","invalid")
        assertFalse(healthAcknowledged(ack,"r","e"))
        ack.addProperty("retryable",false)
        ack.addProperty("duplicate",1.5)
        assertFalse(healthAcknowledged(ack,"r","e"))
        ack.addProperty("duplicate",1)
        ack.addProperty("retryable",true)
        assertFalse(healthAcknowledged(ack,"r","e"))
    }
}
