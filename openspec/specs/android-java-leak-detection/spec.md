# android-java-leak-detection Specification

## Purpose

规定 KOOM 提供给 APM SDK 和直接接入应用的 Java 内存泄漏检测及分析结果交付契约，覆盖原有内存压力信号、销毁后仍存活的 Activity 和独立堆分析进程。

## Requirements

### Requirement: KOOM 独立提供内存压力检测和 Activity 重检

KOOM MUST 保留原有内存压力检测及其阈值配置，并提供默认关闭的 Activity 弱引用检测。显式启用后，KOOM MUST 在主进程监听 Activity 销毁，只保留弱引用，在后台按配置延迟执行 GC 和有界重检，并按前后台配置及调试器策略调度。停止检测 MUST 解除监听并清理候选和待检查任务。

#### Scenario: 未启用 Activity 路径

- **WHEN** 宿主仅使用原有 KOOM OOM 配置，且内存压力触发条件满足
- **THEN** 原有检测可申请堆转储，Activity 销毁不会启动弱引用重检

#### Scenario: Activity 正常回收

- **WHEN** Activity 销毁后，其弱引用在达到重检次数上限前被清除
- **THEN** 候选被移除，该实例不会触发堆转储

#### Scenario: Activity 持续滞留

- **WHEN** Activity 销毁后，弱引用在配置的重检次数内始终存活
- **THEN** KOOM 在生命周期回调线程之外发起一次堆转储请求，检测器不会在转储期间强引用该 Activity

#### Scenario: 调试器连接

- **WHEN** 到期检查时调试器已连接且配置要求跳过
- **THEN** 仅延期检查，不执行 GC、不累计重检次数、不发起转储

#### Scenario: 停止监听

- **WHEN** 宿主停止 Activity 检测后仍有销毁事件或待检查任务
- **THEN** 本轮监听已注销，尚未开始的检查不会触发转储

### Requirement: 两条检测路径共用堆转储

KOOM MUST 由同一个进程级入口受理 OOM 与 Activity 触发，最多启动一次新堆转储尝试。每次请求 MUST 携带本次触发原因，Activity 触发结果在现有 `runningInfo.dumpReason` 写入 `activity_retained`。KOOM MUST 使用独立分析进程生成现有格式的报告和可取得的引用链。

#### Scenario: 两路同时触发

- **WHEN** 两路检测同时满足转储条件，且设备、磁盘和适用转储策略允许
- **THEN** 仅启动一次新堆转储，报告使用实际受理的触发原因

#### Scenario: 分析真实滞留实例

- **WHEN** 故意保留已销毁 Activity 的强引用，并由 Activity 路径完成堆分析
- **THEN** 报告中的触发原因为 `activity_retained`，并能展示从 GC Root 到该泄漏实例的引用路径

### Requirement: 成功报告可由接入方接收

KOOM MUST 仅在分析成功后向接入方的回调交付完整 JSON。结果交付 MUST 与对应分析任务关联，已关闭的接收方的在途结果不得转交给之后注册的接收方。KOOM MUST 可在无 APM SDK、服务地址及 App Key 的宿主中完成检测与分析。

#### Scenario: APM 直接接收结果

- **WHEN** APM Leak 组件注册报告回调，且 KOOM 完成堆分析
- **THEN** KOOM 将完整 JSON 交给本次分析任务关联的 APM 回调

#### Scenario: 无 APM 的本地分析

- **WHEN** 仅接入 KOOM 的宿主正确初始化独立分析进程并触发真实泄漏
- **THEN** KOOM 可生成完整 JSON 并按宿主配置提供结果，失败分析不会产生成功报告回调

#### Scenario: 交付会话被替换

- **WHEN** 分析尚未完成时原接收方已解除绑定，接入方随后注册新的接收方
- **THEN** 原任务的结果不会交给新的接收方，后续新任务可使用新的接收方
