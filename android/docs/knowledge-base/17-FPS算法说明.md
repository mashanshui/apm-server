# FPS 与前台挂起率算法公式与日志参考

[返回导航](README.md) · [FPS 收集说明](05-FPS采集与场景汇总.md) · [FPS 配置](16-SDK配置指南.md#34-fpsconfig)

本页聚焦 `performance-metrics` 的 `fps-v1` 与 `frame-metrics-v1` 统计公式、有效帧口径及日志输出格式。完整生命周期、线程时序、快照封存流程见[FPS 收集说明](05-FPS采集与场景汇总.md)，配置参数见[FPS 配置](16-SDK配置指南.md#34-fpsconfig)。

## 1. 有效帧过滤口径

仅 API 24+、主进程且硬件加速 Window 的 `FrameMetrics` 回调参与统计；静止期间无回调不补造零帧。两条算法共用以下过滤条件：

- 过滤 `FIRST_DRAW_FRAME` 首绘帧。
- 过滤 `TOTAL_DURATION <= 0` 或失效监听代次/暂停后的迟到回调（`fps-v1` 同时要求显示刷新率 `R > 0`）。
- `dropCountSinceLastInvocation` 仅累计到 `callbackDropCount` 诊断字段，不计入有效帧数或挂起耗时。

## 2. `fps-v1` 公式

采集器全程以纳秒累计时长。对刷新率 `R`（Hz，取设备实际小数刷新率）的每个有效回调：

```text
帧预算 T = 1_000_000_000 / R
单帧有效耗时 Ci = max(T, TOTAL_DURATION)
activeDurationNs = Σ Ci
uiRefreshFrameCount = N
rawFps = N × 1_000_000_000 / activeDurationNs
normalizedFps60 = min(60, rawFps × 60 / R)
activeDurationMs = ceil(activeDurationNs / 1_000_000)
```

- 60/90/120 Hz 满速页面均归一化为 60；60 Hz 下每帧耗时约两个帧预算时归一化约为 30；静止时长不计入分母。
- 同一会话内按 `scene + algorithmVersion + refreshRateHz` 合并原始帧数与有效纳秒时长（不能直接对两个 FPS 求平均）；刷新率变化超过 `0.01 Hz` 时结束旧桶并开启新桶。
- 合并事件的 `occurredAt` 取该桶最早有效样本时间；算法版本固定为 `fps-v1`，事件类型为 `frame_scene_summary`（schema v2）。

## 3. `frame-metrics-v1` 前台渲染挂起公式

前台渲染挂起复用同一 FrameMetrics 监听，不新增 VSync 请求或重复窗口监听：

```text
慢帧判定：非首绘有效帧的原始 TOTAL_DURATION > 200_000_000 ns（thresholdMs = 200）
前台时长：foregroundDurationNs = 单调时钟 System.nanoTime() 累计的有效前台窗口并集时长（含静止页面，多窗口不重复累加）
原始挂起累计：rawSuspensionNs = Σ TOTAL_DURATION（仅累加满足慢帧判定的帧，重叠慢帧分别累计）
慢帧计数：suspensionCount = 满足慢帧判定的帧数（饱和上限 Int.MAX_VALUE）
结算封顶：suspensionDurationMs = min(rawSuspensionMs, foregroundDurationMs)（保留原始 suspensionCount）
```

- **切段与延迟后台**：通过 started Activity 集合归零启动 700 ms 延迟确认后台（700 ms 内重新启动 Activity 则取消确认并沿用原 `eventId`）；在确认后台、UTC 午夜换日、单段累计前台满 `86_400_000 ms` 或 SDK 关闭时按先到边界切分结算（重合仅结算一次），保留正前台毫秒的零挂起片段。
- **`.pending` 两阶段发布口径**：挂起快照按 `eventId` 落盘；封存时先原子写入不可被上传器读取的 `.pending` 文件，删除匹配的旧快照后再原子重命名为正式 `.json`（`eventType = foreground_suspension_summary`、`algorithmVersion = frame-metrics-v1`），保证进程异常中断或恢复时既不丢失也不重复发布。详细队列与恢复语义见[FPS 收集说明](05-FPS采集与场景汇总.md#111-前台渲染挂起采集frame-metrics-v1)。

## 4. 日志等级与典型输出

`FpsConfig.logLevel` 默认为 `OFF`（不构造日志字符串，不启动每秒摘要任务；性能验收应保持 `OFF`）。`SUMMARY` 输出页面生命周期、每秒区间摘要、场景结算、快照和上传结果；`VERBOSE` 额外输出逐帧原始耗时、帧预算、有效耗时及采纳/过滤原因。

典型 `SUMMARY` 输出（稳定具名字段，示例值仅作说明）：

```text
I/FpsHelperV2: fps scope=interval scene=checkout refreshRateHz=60.00 uiRefreshFrameCount=58 activeDurationMs=1000 rawFps=58.00 normalizedFps60=58.00 averageFrameDurationNs=17241379 maxFrameDurationNs=25000000 callbackDropCount=1
I/FpsReporter: upload completed batches=1 acknowledged=1 retried=0 deadLettered=0
```

无有效刷新时仅静默重置日志区间，不打印伪造的 `0 FPS`；每秒日志桶与场景结算桶及封存上传队列相互独立。
