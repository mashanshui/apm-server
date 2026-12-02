# 检测与上传迁移设计

## 现状

[提案](proposal.md)描述了迁移范围。当前 `LeakComponent` 创建 `ActivityLeakWatcher` 和报告上传器，`OOMMonitorInitTask` 注册 KOOM 监控、手动触发 dump 并转发报告。KOOM 原有压力检测由 `OOMMonitor.trackOOM` 调度，独立的 `:heap_analysis` 服务已经能筛选已销毁 Activity 并生成引用链。当前 SDK 依赖 `io.github.mashanshui:koom-java-leak:2.2.4`。

## 设计目标与范围

- KOOM 实现从检测信号到成功报告的完整流程。APM 保留 KOOM 依赖、初始化与回调接线，并独立管理报告队列和上传。
- 复用 KOOM 的堆分析算法、报告格式和 APM 已有 HTTP 上传链路，迁移范围为 Java 内存泄漏。PSS、VSS、Java heap 峰值采样沿用原模块。

## 决策

### Activity 重检随 KOOM 配置和生命周期运行

在 `koom-java-leak` 内迁移 Activity 生命周期监听与重检状态机。KOOM 独立接入默认关闭 Activity 检测，原压力检测仍按既有条件运行。Activity 检测启用后的默认参数沿用 APM 当前值，包括前台 60 秒、后台 20 分钟、10 次重检、销毁后首次检查延迟 2 秒，以及调试器连接时延后。APM 启用 Leak 时通过 KOOM 配置开启该路径。测试在 KOOM 侧或通过 APM 内部测试接线使用短间隔。

弱引用调度独立于已有 OOM 采样周期，因为两条路径的延迟和前后台行为不同。生命周期回调只做候选入队和状态更新，后台完成 GC 和重检。到期结果以计数或稳定触发原因通知，比较弱引用时取得的 Activity 强引用在申请 dump 前退出作用域。监控停止时取消待扫描任务并注销监听。同进程重新开启检测可重建监听，进程级 dump 额度保持原状态。进程前后台切换暂停 OOM 循环的内部动作与宿主显式停止分开处理，避免后台重检配置失效。

### 在 KOOM 内统一申请转储

压力检测、Activity 重检及已有手动入口复用统一的 dump 执行路径，使用原子操作竞争进程内一次新 dump 配额。先检查适用的启用和磁盘条件，实际获准发起后消费额度。原有 OOM 的阈值和按版本的次数与时间窗口策略保留；Activity 路径遵循原弱引用触发的口径，和 OOM 共享进程配额。两路均遵守全局 HPROF 分析开关。将实际触发原因按值传入 dump 和分析请求，避免读取另一条路径的可变原因列表。

Activity 路径使用现有 `runningInfo.dumpReason` 字段。已有 OOM 原因和历史 HPROF 恢复沿用现行语义。已有 Shark 对 `mDestroyed` 和 `mFinished` 的筛选和 GC Root 路径分析可复用，首版只增加运行时触发。

### APM 初始化 KOOM 并接收成功报告

```text
APM Leak -> KOOM init and report callback registration
                        |
                        v
            KOOM detection -> heap dump -> :heap_analysis
                                                 |
                                                 v
                                     APM report callback -> queue -> HTTP
```

全量和按需接入复用 `performance-leak` 的装配路径。保留 `OOMMonitorInitTask` 作为内部适配层，负责 KOOM 通用配置、监控配置和成功回调装配，把 Activity 监听和手动 dump 调用从 APM 删除。保留 Leak 总开关和可用状态，重检参数由 KOOM 管理。分析子进程仍通过 APM 的 Leak 入口准备 KOOM `CommonConfig`，仅准备分析服务所需的配置。主进程先绑定报告回调，再启动 APM 所拥有的 KOOM 监控。

KOOM 分析任务受理时绑定当前接收方，成功结果交给该次绑定的 APM 回调。回调将完整 JSON 交给现有 `MemoryLeakReportReporter`，复用共享运行身份、队列目录、格式、容量、事件 ID 和重试分类。APM 关闭或回滚时解除本次回调、停止本次启动的监控及上传调度，已入队内容由下次初始化恢复。在途结果与原绑定关联，后续初始化的接收方只接收新任务的结果。

报告成功入队后可按现有回调约定清理原始 JSON。未交付成功时原文件的处理沿用 KOOM 本地策略。HPROF 只用于本地分析，并按现有清理约定处理。示例应用继续经 APM SDK 的现有入口启用这条链路。

### 由 APM Leak 模块消费 KOOM 制品

`performance-leak` 继续声明 KOOM 实现依赖，APM SDK 公开配置沿用自有类型，含 Leak 的发布产物能传递解析 KOOM 和相关分析组件。根据新制品验证混淆规则、合并清单和原生库。先用独立本地版本验证，避免解析到现有 `2.2.4` 的缓存制品。

## 风险与处理

- 两路触发同时满足条件会竞争进程额度。通过并发测试验证只发起一次，并核对报告中保留获准请求的原因。
- 调试器、GC 时机和前后台切换会改变候选可见性。用可控弱引用状态测试调度行为，再在设备上检查正常销毁与故意滞留。
- SDK 关闭、重新初始化可能遇到延迟返回的分析结果。用旧句柄失效与接收方绑定测试验证旧结果不会进入新上传会话。
- KOOM 与 APM 分别构建和发布。用全量及按需消费者验证传递依赖完整、KOOM 类型未进入 SDK 公开签名以及真实报告能够交付。

## 迁移计划

1. 在 KOOM 独立仓库交付新检测及回调契约并构建独立版本制品。此处 OpenSpec 以 KOOM 为外部前置依赖。
2. 更新 APM Leak 模块消费新 KOOM 制品，移除本地检测并接线成功回调，验证旧队列恢复。
3. 通过 APM 全量及按需入口验证真实泄漏、独立分析进程、持久化、HTTP 接收与构建产物。回退时使用与原 APM SDK 配套的 KOOM 版本，队列格式保持连续。
