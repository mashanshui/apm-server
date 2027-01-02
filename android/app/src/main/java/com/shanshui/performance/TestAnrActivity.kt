package com.shanshui.performance

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.shanshui.performance.anr.AnrComponent
import com.shanshui.performance.anr.AnrReportResult
import com.shanshui.performance.anr.AnrReports
import com.shanshui.performance.jank.JankDiagnostics
import com.shanshui.performance.jank.JankEvent
import com.shanshui.performance.jank.JankExportRequestStatus
import com.shanshui.performance.jank.JankExportResult
import com.shanshui.performance.jank.JankSamplingStatus
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** Matrix ANR 手动触发和本地报告查看页面。 */
class TestAnrActivity : AppCompatActivity() {
    /** 本地读写放在后台，避免报告正文阻塞页面。 */
    private val io = Executors.newSingleThreadExecutor()
    /** 主线程调度器，用于编排前序卡顿与受控 ANR 序列。 */
    private val mainHandler = Handler(Looper.getMainLooper())
    /** 复用卡顿导出重试器，处理 Rhea 导出短暂繁忙。 */
    private val jankExportRetry = JankExportRetry(
        now = SystemClock::elapsedRealtime,
        schedule = { delay, task -> mainHandler.postDelayed({ task() }, delay) },
        export = { event, callback ->
            PerformanceSdk.current()?.exportAndEnqueue(event, callback)
                ?: JankExportRequestStatus.NOT_INITIALIZED
        },
    )
    /** 本地报告操作入口。 */
    private lateinit var reports: AnrReports
    /** 当前监控和回调状态。 */
    private lateinit var status: TextView
    /** 当前卡顿采样与前序卡顿导出状态。 */
    private lateinit var jankStatus: TextView
    /** 前序卡顿 + 输入 ANR 联调按钮。 */
    private lateinit var precursorAnrButton: Button
    /** 报告摘要容器。 */
    private lateinit var reportRows: LinearLayout
    /** 所选报告的正文。 */
    private lateinit var detail: TextView
    /** 分页按钮。 */
    private lateinit var more: Button
    /** 下一页游标。 */
    private var nextAfterId: String? = null
    /** 当前是否正在执行前序卡顿 + ANR 联调序列。 */
    private var precursorSequenceRunning = false
    /** 序列代次，页面销毁时递增以阻止旧回调继续调度。 */
    private var precursorGeneration = 0L

    /** 创建受控测试入口并观察报告保存回调。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        /** 全量 SDK 中的 Matrix 句柄。 */
        val handle = PerformanceSdk.current()?.anr
        reports = handle?.reports ?: AnrComponent.reports(application)
        /** 整页纵向布局。 */
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        status = TextView(this).apply {
            text = "ANR 状态：${handle?.initResult?.status ?: "未初始化"} ${handle?.initResult?.reason.orEmpty()}"
        }
        content.addView(status)
        jankStatus = TextView(this)
        refreshJankStatus()
        content.addView(jankStatus)
        content.addView(button("手动生成 trace") {
            if (handle?.printTrace() == true) {
                status.text = "已按 Matrix 方式请求手动 trace，等待保存回调"
                Log.i(TAG, "已请求 Matrix 手动 trace")
            } else {
                status.text = "ANR 采集器未启动"
            }
        }.apply { isEnabled = handle?.isAvailable == true })
        content.addView(button("触发输入 ANR（主线程阻塞 15 秒）") {
            Log.i(TAG, "开始受控输入 ANR 测试")
            if (BuildConfig.PERFORMANCE_ANR_ACCEPTANCE) AnrSymbolicationProbe.blockMainThread()
            else Thread.sleep(15_000)
            Log.i(TAG, "受控输入 ANR 测试结束")
        })
        precursorAnrButton = button("触发前序卡顿并引发输入 ANR") {
            startPrecursorJankThenAnr()
        }
        content.addView(precursorAnrButton)
        if (BuildConfig.DEBUG && BuildConfig.PERFORMANCE_ANR_ACCEPTANCE) {
            content.addView(button("触发连续长消息输入 ANR") {
                // 测试探针只存在于 debug 源集，普通应用不会提供此入口。
                Class.forName("com.shanshui.performance.AnrTimelineAcceptanceProbe").getMethod("schedule").invoke(null)
            })
        }
        content.addView(button("触发主线程死锁（需重启应用）") {
            Log.i(TAG, "开始受控主线程死锁测试")
            triggerDeadlock()
        })
        content.addView(button("刷新本地报告") {
            refreshJankStatus()
            loadReports(reset = true)
        })
        reportRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(reportRows)
        more = button("加载更多") { loadReports(reset = false) }.apply { isEnabled = false }
        content.addView(more)
        detail = TextView(this).apply { setTextIsSelectable(true) }
        content.addView(detail)
        content.addView(button("返回") { finish() })
        /** Android 15 的全屏布局需要避开系统栏，确保顶部按钮可点击。 */
        val scroll = ScrollView(this).apply { addView(content) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            /** 系统状态栏和导航栏占用的空间。 */
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
        handle?.setReportListener { summary ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = "报告已保存：${summary.type}"
                    refreshJankStatus()
                    loadReports(reset = true)
                }
            }
        }
        loadReports(reset = true)
    }

    /** 刷新页面顶部的卡顿采集与导出队列状态说明。 */
    private fun refreshJankStatus(extraNote: String? = null) {
        /** 当前 SDK 实例。 */
        val sdk = PerformanceSdk.current()
        /** 异步与同步采样状态。 */
        val asyncStatus = JankDiagnostics.getAsyncSamplingStatus()
        val syncStatus = JankDiagnostics.getSyncSamplingStatus()
        /** 基础状态描述。 */
        val base = "Jank 状态：队列${if (sdk?.isJankAvailable == true) "可用" else "不可用"} · " +
            "异步=${jankStatusLabel(asyncStatus)} · 同步=${jankStatusLabel(syncStatus)}"
        jankStatus.text = if (extraNote.isNullOrBlank()) base else "$base\n$extraNote"
    }

    /** 启动「2 次前序主线程计算卡顿并导出入队 + 随后 15 秒主线程阻塞触发输入 ANR」联调序列。 */
    private fun startPrecursorJankThenAnr() {
        if (precursorSequenceRunning) {
            Log.w(TAG, "前序卡顿 + ANR 序列已在执行中，忽略重复点击")
            return
        }
        precursorSequenceRunning = true
        precursorAnrButton.isEnabled = false
        /** 当前序列代次标识。 */
        val generation = ++precursorGeneration
        refreshJankStatus("前序卡顿序列准备中：即将执行 2 次主线程计算卡顿并导出，再阻塞 15 秒触发 ANR")
        Log.i(TAG, "开始前序卡顿 + 输入 ANR 联调测试：generation=$generation")
        // 延迟 150ms 让界面先绘制提示，再在独立主线程消息中执行第一段前序卡顿。
        mainHandler.postDelayed({
            if (isSequenceActive(generation)) {
                runPrecursorStage(
                    generation = generation,
                    stageIndex = 1,
                    scene = PRECURSOR_SCENE_STAGE_ONE,
                    durationMs = PRECURSOR_STAGE_ONE_MS,
                    workload = { executePrecursorComputeStageOne(PRECURSOR_STAGE_ONE_MS) },
                ) {
                    mainHandler.postDelayed({
                        if (isSequenceActive(generation)) {
                            runPrecursorStage(
                                generation = generation,
                                stageIndex = 2,
                                scene = PRECURSOR_SCENE_STAGE_TWO,
                                durationMs = PRECURSOR_STAGE_TWO_MS,
                                workload = { executePrecursorDataParseStageTwo(PRECURSOR_STAGE_TWO_MS) },
                            ) {
                                // 在阻塞前主动刷新一次队列，提高前序卡顿及时上报概率。
                                PerformanceSdk.current()?.flushAsync()
                                mainHandler.postDelayed({
                                    if (isSequenceActive(generation)) {
                                        blockMainThreadForPrecursorAnr(generation)
                                    }
                                }, ANR_START_DELAY_MS)
                            }
                        }
                    }, STAGE_GAP_MS)
                }
            }
        }, START_DELAY_MS)
    }

    /** 执行单段前序卡顿负载并请求 Rhea 导出与入队，无论导出成败均继续推进后续阶段。 */
    private fun runPrecursorStage(
        generation: Long,
        stageIndex: Int,
        scene: String,
        durationMs: Long,
        workload: () -> Unit,
        onFinished: () -> Unit,
    ) {
        /** 本段卡顿的墙上发生时刻与单调起止纳秒。 */
        val occurredAt = System.currentTimeMillis()
        val startNs = SystemClock.elapsedRealtimeNanos()
        Log.i(TAG, "前序卡顿阶段 $stageIndex 开始：scene=$scene targetMs=$durationMs")
        workload()
        val endNs = SystemClock.elapsedRealtimeNanos()
        /** 实际执行耗时（毫秒）。 */
        val actualMs = (endNs - startNs) / 1_000_000.0
        Log.i(
            TAG,
            "前序卡顿阶段 $stageIndex 计算结束：scene=$scene actualMs=${String.format(Locale.ROOT, "%.1f", actualMs)}",
        )
        /** 当前 SDK 实例，未就绪时记录原因并继续执行。 */
        val sdk = PerformanceSdk.current()
        if (sdk == null || !sdk.isJankAvailable) {
            Log.w(TAG, "前序卡顿阶段 $stageIndex 跳过导出：SDK 或 Jank 队列不可用")
            refreshJankStatus("阶段 $stageIndex 耗时 ${String.format(Locale.ROOT, "%.0f", actualMs)} ms，Jank 不可用未导出")
            onFinished()
            return
        }
        /** 构造与服务端契约一致的卡顿事件，阈值设为 100ms。 */
        val eventId = "anr-pre-$stageIndex-${UUID.randomUUID()}"
        val event = JankEvent(
            eventId = eventId,
            occurredAt = occurredAt,
            sessionId = sdk.sessionId,
            scene = scene,
            messageStartNs = startNs,
            messageEndNs = endNs,
            thresholdNs = PRECURSOR_THRESHOLD_NS,
            attemptedSampleCount = 0L,
        )
        refreshJankStatus("阶段 $stageIndex 耗时 ${String.format(Locale.ROOT, "%.0f", actualMs)} ms，正在导出卡顿堆栈…")
        jankExportRetry.submit(
            event = event,
            callback = { result: JankExportResult ->
                Log.i(
                    TAG,
                    "前序卡顿阶段 $stageIndex 导出回调：eventId=$eventId status=${result.status} " +
                        "records=${result.recordCount} overwritten=${result.overwrittenRecordCount} " +
                        "queued=${result.queued} bytes=${result.artifactSizeBytes}",
                )
                mainHandler.post {
                    if (!isSequenceActive(generation)) return@post
                    refreshJankStatus(
                        "阶段 $stageIndex 已导出：status=${result.status} records=${result.recordCount} " +
                            "queued=${result.queued}",
                    )
                    onFinished()
                }
            },
            accepted = {
                Log.i(TAG, "前序卡顿阶段 $stageIndex 导出请求已受理：eventId=$eventId")
            },
            rejected = { rejectStatus ->
                Log.w(TAG, "前序卡顿阶段 $stageIndex 导出被拒绝：eventId=$eventId reason=$rejectStatus")
                if (isSequenceActive(generation)) {
                    refreshJankStatus("阶段 $stageIndex 导出被拒绝：$rejectStatus，继续后续流程")
                    onFinished()
                }
            },
        )
    }

    /** 前序卡顿阶段一：保留清晰方法名，便于在调用树与时间线中核对业务堆栈。 */
    private fun executePrecursorComputeStageOne(durationMs: Long) {
        TestJankActivity.computeWithoutCapture(durationMs)
    }

    /** 前序卡顿阶段二：保留清晰方法名，用于模拟连续第二次慢消息解析耗时。 */
    private fun executePrecursorDataParseStageTwo(durationMs: Long) {
        TestJankActivity.computeWithoutCapture(durationMs)
    }

    /** 在前序卡顿完成后阻塞主线程 15 秒，配合屏幕点击触发真实系统 Input ANR。 */
    private fun blockMainThreadForPrecursorAnr(generation: Long) {
        Log.i(TAG, "前序卡顿完成，开始主线程阻塞 ${ANR_BLOCK_MS}ms（请点击屏幕触发系统输入 ANR）")
        status.text = "正在阻塞主线程 ${ANR_BLOCK_MS / 1000} 秒，请连续点击屏幕触发系统 Input ANR…"
        try {
            SystemClock.sleep(ANR_BLOCK_MS)
        } finally {
            Log.i(TAG, "前序卡顿后的主线程阻塞结束，主动触发 SDK 队列刷新")
            PerformanceSdk.current()?.flushAsync()
            if (isSequenceActive(generation)) {
                precursorSequenceRunning = false
                precursorAnrButton.isEnabled = true
                refreshJankStatus("前序卡顿 + ANR 阻塞序列已结束，已触发上传队列刷新")
                loadReports(reset = true)
            }
        }
    }

    /** 校验当前联调序列是否仍属于有效页面实例。 */
    private fun isSequenceActive(generation: Long): Boolean =
        !isFinishing && !isDestroyed && precursorGeneration == generation

    /** 将卡顿采样状态转换为简洁中文说明。 */
    private fun jankStatusLabel(value: JankSamplingStatus): String = when (value) {
        JankSamplingStatus.DISABLED -> "关闭"
        JankSamplingStatus.INITIALIZING -> "初始化中"
        JankSamplingStatus.RUNNING -> "采集中"
        JankSamplingStatus.PAUSED -> "已暂停"
        JankSamplingStatus.UNSUPPORTED -> "不支持"
        JankSamplingStatus.FAILED -> "失败"
        JankSamplingStatus.STOPPED -> "已停止"
    }

    /** 创建一枚绑定操作的按钮。 */
    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    /** 后台读取摘要，不提前加载所有 trace 正文。 */
    private fun loadReports(reset: Boolean) {
        /** 上一页最后一个报告 ID。 */
        val cursor = if (reset) null else nextAfterId ?: return
        io.execute {
            /** 本页本地读取结果。 */
            val result = reports.list(20, cursor)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is AnrReportResult.Success -> {
                        if (reset) reportRows.removeAllViews()
                        result.value.reports.forEach { summary ->
                            /** 每行分别提供详情和删除操作。 */
                            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                            row.addView(button("${summary.type}  ${summary.createdAtMillis}") { showReport(summary.id) },
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            row.addView(button("删除") { deleteReport(summary.id) })
                            reportRows.addView(row)
                        }
                        nextAfterId = result.value.nextAfterId
                        more.isEnabled = nextAfterId != null
                    }
                    is AnrReportResult.Failure -> status.text = "读取报告列表失败：${result.error}"
                }
            }
        }
    }

    /** 按需读取并显示选中的 Matrix 原始结果。 */
    private fun showReport(id: String) {
        io.execute {
            /** 指定报告的读取结果。 */
            val result = reports.read(id)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                detail.text = when (result) {
                    is AnrReportResult.Success -> with(result.value) {
                        "来源：$type\n时间：$createdAtMillis\n确认来源：$fromProcessErrorState\n" +
                            "消息：${message.orEmpty()}\n主线程 Java 栈：\n${javaStack.orEmpty()}\n" +
                            "Matrix trace：\n${trace.orEmpty()}\n锁等待：\n${mainThread.orEmpty()}\n" +
                            "${lockThread1.orEmpty()}\n${lockThread2.orEmpty()}"
                    }
                    is AnrReportResult.Failure -> "读取报告失败：${result.error}"
                }
            }
        }
    }

    /** 删除一条已完成报告并刷新摘要。 */
    private fun deleteReport(id: String) {
        io.execute {
            /** 删除操作的实际结果。 */
            val result = reports.delete(id)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                status.text = when (result) {
                    is AnrReportResult.Success -> "报告已删除"
                    is AnrReportResult.Failure -> "删除报告失败：${result.error}"
                }
                detail.text = ""
                loadReports(reset = true)
            }
        }
    }

    /** 制造两线程循环持锁，供人工验证 Matrix 的死锁解析。 */
    private fun triggerDeadlock() {
        /** 主线程先持有的锁。 */
        val mainLock = Any()
        /** 工作线程先持有的锁。 */
        val workerLock = Any()
        /** 保证工作线程已经持有第二把锁。 */
        val workerLocked = CountDownLatch(1)
        synchronized(mainLock) {
            Thread({
                synchronized(workerLock) {
                    workerLocked.countDown()
                    synchronized(mainLock) { Log.i(TAG, "工作线程意外取得主线程锁") }
                }
            }, "anr-deadlock-demo").start()
            workerLocked.await()
            synchronized(workerLock) { Log.i(TAG, "主线程意外取得工作线程锁") }
        }
    }

    /** 页面退出时移除回调、取消尚未开始的联调步骤并结束本页面的报告读取线程。 */
    override fun onDestroy() {
        ++precursorGeneration
        precursorSequenceRunning = false
        jankExportRetry.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        PerformanceSdk.current()?.anr?.setReportListener(null)
        io.shutdown()
        super.onDestroy()
    }

    /** 不记录报告正文的示例日志标签与联调常量。 */
    private companion object {
        const val TAG = "AnrDemo"
        /** 前序卡顿阶段一场景名。 */
        const val PRECURSOR_SCENE_STAGE_ONE = "anr_precursor_compute_1"
        /** 前序卡顿阶段二场景名。 */
        const val PRECURSOR_SCENE_STAGE_TWO = "anr_precursor_compute_2"
        /** 前序卡顿阶段一计算时长（毫秒）。 */
        const val PRECURSOR_STAGE_ONE_MS = 1_200L
        /** 前序卡顿阶段二计算时长（毫秒）。 */
        const val PRECURSOR_STAGE_TWO_MS = 1_600L
        /** 演示卡顿判定阈值（100 毫秒）。 */
        const val PRECURSOR_THRESHOLD_NS = 100_000_000L
        /** 点击后等待提示绘制的延迟（毫秒）。 */
        const val START_DELAY_MS = 150L
        /** 两段前序卡顿之间的消息间隔（毫秒）。 */
        const val STAGE_GAP_MS = 400L
        /** 第二段导出完成后启动主线程阻塞的间隔（毫秒）。 */
        const val ANR_START_DELAY_MS = 600L
        /** 主线程阻塞触发输入 ANR 的时长（毫秒）。 */
        const val ANR_BLOCK_MS = 15_000L
    }
}
