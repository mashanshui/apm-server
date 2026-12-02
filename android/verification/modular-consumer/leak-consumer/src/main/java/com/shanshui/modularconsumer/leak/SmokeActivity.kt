package com.shanshui.modularconsumer.leak

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** 独立 Leak 制品的最小运行入口。 */
class SmokeActivity : Activity() {
    /** 显示通过公开 API 取得的 Leak 状态。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("keepLeakMonitorRunning", false)) {
            // 仪器测试保持组件运行，等待 KOOM 真实报告返回。
            setContentView(TextView(this).apply { text = "正在验证 Leak 报告" })
        } else {
            val available = (application as LeakConsumerApplication).runSmokeCycle()
            setContentView(TextView(this).apply { text = "Leak 可用：$available" })
        }
    }
}
