# android-anr-collection Specification

## Purpose

将指定版本 Matrix 的 Signal ANR 监控和数据采集行为接入 Android SDK，在保留其信号处理、判定、trace 拦截与解析口径的同时，使用 ByteHook 代替 xHook，并提供独立的客户端本地报告能力，供后续服务端对接使用。

## Requirements

### Requirement: 显式启用并尊重平台条件
SDK MUST 默认关闭 ANR 采集；首期在主进程、API 23+、arm64-v8a 提供采集。平台不支持时 MUST 返回原因，不得伪称已启动；关闭或不支持采集时已保存报告仍可读取，不要求加载 ANR JNI。

#### Scenario: 默认关闭与不支持平台
- **WHEN** 使用默认配置，或在非主进程、API 21/22、非 arm64 平台请求启动
- **THEN** 不启动 ANR 信号采集；状态分别说明关闭或不支持，历史报告仍可读

### Requirement: 按 Matrix 处理 SIGQUIT
SDK MUST 迁移指定 Matrix 版本的信号安装、来源判断、工作线程、Signal Catcher 查找和 SIGQUIT 转交顺序。外部 SIGQUIT 路径 MUST 先调用 Java 采集并按原超时时间等待，再按原逻辑准备 trace hook 和转交；自行触发的手动 trace MUST 走原手动路径。

#### Scenario: 外部 SIGQUIT
- **WHEN** SignalAnrTracer 收到外部 SIGQUIT
- **THEN** 按 Matrix 的先 Java 采集、再 trace hook、再转交顺序处理，而不是提前转交或引入额外判定

#### Scenario: 手动 trace
- **WHEN** 应用调用手动打印 trace
- **THEN** 按 Matrix 的自发 SIGQUIT 和打印 trace 路径处理，不冒充外部 ANR 回调

### Requirement: 按 Matrix 处理 debugger 信号
SDK MUST 迁移 Matrix 对 `__SIGRTMIN + 3` 的来源判断、主线程 Java 栈采集、原处理器恢复、信号重新排队、两秒等待和重新安装的顺序。该路径取得的主线程 Java 栈 MUST 不伪称独立 Native unwind 结果。

#### Scenario: 外部 debugger 信号
- **WHEN** 收到 Matrix 判定为外部来源的 debugger 信号
- **THEN** 按原次序采集和转交，报告保留真实信号来源及 Java 栈语义

### Requirement: 保留 Matrix 的 ANR 判定和通知
SDK MUST 以 Matrix 原逻辑反射主线程消息：前台超时超过 2 秒或后台超过 10 秒时立即以 `fromProcessErrorState=false` 通知；否则每 500ms 查询错误状态，最多 40 次，仅满足原进程/UID 判断及 NOT_RESPONDING 时以 `true` 通知。未达到任何条件时 MUST 不伪造 ANR 回调。

#### Scenario: 消息超时
- **WHEN** 消息逾期满足 Matrix 前台或后台阈值
- **THEN** 立即发出原有非系统错误状态来源的 ANR 回调，不额外等待系统状态确认

#### Scenario: 系统错误状态
- **WHEN** 消息条件不满足而后续错误状态匹配 Matrix 原有判断
- **THEN** 以 `fromProcessErrorState=true` 通知，并按原逻辑处理其他进程和 UID

#### Scenario: 未确认
- **WHEN** 消息判断未命中且有限次数内无匹配错误状态
- **THEN** 不构造 Matrix 本来不会发出的 ANR 回调

### Requirement: 保留 Matrix 的两类堆栈及去重
SDK MUST 保留 Signal ANR 与 debugger 分支分别采集主线程 Java 栈的口径，保留消息文本、消息时间差、cgroup 和 `fromProcessErrorState`。debugger 分支 MUST 按 Matrix 的 `lastReportedTimeStamp` 和 20 秒窗口执行原有去重。

#### Scenario: 相邻信号
- **WHEN** debugger 分支在 Matrix 定义的最近一次报告后 20 秒内触发
- **THEN** 按原实现抑制该分支回调，不合成新事件或改变原报告

#### Scenario: 栈来源
- **WHEN** debugger 分支读取主线程 Java 栈
- **THEN** 保留该 Java 栈和原分支类型，不声称得到 Native 符号化栈

### Requirement: 使用 ByteHook 等价替换 Matrix 的 PLT hook
SDK MUST 通过 ByteHook 复现 Matrix 按 API 版本选择的 `connect/open/write` 调用方 SO 和代理次序；MUST 保留目标路径命中后的线程标记、该线程首次命中 write 时的字符串复制、trace 回调和原 write 调用。不得自行添加 recvmsg、输出 FD 关联或多次 write 拼接。

#### Scenario: 不同 API 调用方
- **WHEN** 分别运行 API 23、24/25、26、27/28、29 和 30+ 分支
- **THEN** connect/open/write 的调用方和目标与指定 Matrix 版本一致，使用 ByteHook 替换 xHook

#### Scenario: 首次被 hook 的 write
- **WHEN** 目标路径命中后同一线程调用被拦截的 write
- **THEN** 与 Matrix 一样在原 write 前截取第一次命中的字符串并触发对应 trace 回调，再调用原 write

#### Scenario: 原实现边界
- **WHEN** trace 分为多次写入、数据不以 NUL 结尾或第一次命中的是其他写入
- **THEN** 不将结果标为经本 SDK 补全的完整 trace，保留原实现边界及可验证事实

### Requirement: 保留 Matrix 的死锁与空闲循环解析
SDK MUST 以指定 Matrix 版本的 `SimpleDeadLockDetector` 解析已截取 trace，保留线程匹配、等待关系、图遍历、结束行与 nativePollOnce 分支的原结果，不用新的锁图规则扩大回调范围。

#### Scenario: 对照 Matrix 样本
- **WHEN** 使用同一批锁等待、锁环、无等待主线程、nativePollOnce 和 EOF 样本分别运行原实现和迁移实现
- **THEN** 迁移结果与原实现一致；原实现未识别的结果不能标为已识别

### Requirement: 客户端保存 Matrix 回调结果

SDK MUST 将 Matrix 已发生的 ANR 和 trace 回调结果保存至应用私有目录，保留原来源、堆栈、消息、时间差、cgroup 和确认方式。外部信号的 ANR 判定结果与 trace MUST 使用同次采集身份，归档内容 MUST 对应实际截取，不得引用可能被下一次捕获覆盖的共享活动内容。采集、保存和读取 MUST 可离线执行，手动 trace MUST 与 ANR 结果区分。

#### Scenario: Matrix 发出 ANR 回调

- **WHEN** Matrix 原逻辑发出 ANR 回调且本地写入成功
- **THEN** 宿主可读取本次判定结果与原事件身份，并收到保存完成回调。可用 trace 只有在归属明确时才属于该事件

#### Scenario: 只有手动 trace

- **WHEN** Matrix 完成手动 trace 且没有发出 ANR 回调
- **THEN** 宿主可读取手动 trace，且该结果不生成 ANR 事件

#### Scenario: 连续捕获与异步归档

- **WHEN** 两次外部信号捕获相邻，判定与 trace 回调先后交错，或前一次归档被滞留
- **THEN** 每个已关联 trace 对应本次捕获，归属不明的内容标为不可用，后一次捕获不覆盖前一次待归档内容

### Requirement: 本地报告可恢复和清理
SDK MUST 提供报告列表、按 ID 读取/删除、重启读取、容量及过期清理。报告索引 MUST 使用原子提交和受限路径，保存失败或采集尚未完成时不得伪称成功；不能用新进程数据填充旧报告。容量清理不得改变 Matrix 当前采集和 trace 截取逻辑。

#### Scenario: 进程重启
- **WHEN** 报告已成功保存后进程退出并重新启动
- **THEN** 可读取原报告与原事件身份，不重新采集新进程现场

#### Scenario: 容量或存储异常
- **WHEN** 保存超出配置容量、文件损坏或磁盘写入失败
- **THEN** 按容量策略处理或返回可识别失败，不冒称报告完整保存，不修改其他功能目录

### Requirement: 完成回调和 SDK 生命周期
SDK MUST 在本地结果保存完成后提供 SDK 自有回调，并隔离回调异常；重复初始化、关闭和重新启动行为 MUST 以迁移后的 Matrix 实际生命周期为依据，不能虚构成功状态。已保存报告不因关闭而删除。

#### Scenario: 回调失败或关闭
- **WHEN** 完成回调抛异常，或宿主关闭 ANR 采集
- **THEN** 已保存的报告仍可读取，实际监控状态如实反映，不影响其他功能

### Requirement: 仅上传已经判定的 Signal ANR

SDK MUST 在显式启用上传且 Matrix 外部 SIGQUIT 路径发出 `SIGNAL_ANR` 后才生成 `anr` 事件。消息超时与系统错误状态两条原判定路径 MUST 均可上传，且保留各自来源。只有信号、单独 trace、debugger、手动 trace 和解析回调 MUST NOT 生成上传事件。截取范围仍为首个命中写入的系统 trace 片段。

#### Scenario: 消息超时或系统状态触发回调

- **WHEN** 外部 SIGQUIT 经过现有判定，以任一合法来源产生 `SIGNAL_ANR`
- **THEN** SDK 为该报告生成一个稳定事件 ID，记录实际判定来源，并附上可以关联到同次采集的 trace 片段

#### Scenario: 没有 Matrix ANR 回调

- **WHEN** 外部信号后未满足原有判定条件，或仅有 trace、debugger、锁解析或手动报告
- **THEN** 已保存的本地报告可按现有方式读取，服务端没有独立 ANR 事件

#### Scenario: 本地采集和真实系统输入 ANR

- **WHEN** 示例分别触发手动 trace 和受控真实系统输入 ANR，并检查系统记录和本地结果
- **THEN** 宿主可分别识别手动报告和系统输入 ANR 对应回调，仅符合上传条件的 ANR 进入待上传状态

### Requirement: 采集 ANR_INFO 与通用参考现场

SDK MUST 仅使用本 UID、本 PID、状态为 `NOT_RESPONDING` 且能归属本次事件的 `ProcessErrorStateInfo.longMsg` 生成 `ANR_INFO`。原错误状态判定命中时 MUST 从匹配记录取值，消息超时分支 MUST 在原进程后台有界补查。SDK MUST 保留主线程 Java 栈，后台限时采集和记录内存、Logcat、FD、进程、设备分区的状态、截断和采集时间。首版 MUST NOT 再采集全量 Java 线程快照。

#### Scenario: 系统错误状态直接命中

- **WHEN** 原判定使用本进程匹配的 `NOT_RESPONDING` 记录，且其 `longMsg` 有内容
- **THEN** `ANR_INFO` 保存该记录经脱敏和限长的文本，并保留系统错误状态判定来源

#### Scenario: 先消息超时后出现系统说明

- **WHEN** Matrix 先按消息超时发出回调，随后在同次采集的补查窗口内找到本进程匹配的错误记录
- **THEN** 原报告及时落盘，在上传冻结前补充 `ANR_INFO`，判定来源仍为消息超时

#### Scenario: 未获取诊断数据

- **WHEN** 系统说明为空、仅返回其他进程记录、无法区分相邻捕获，或辅助分区无权限、超时或失败
- **THEN** SDK 保留核心 ANR，用相应的缺失或部分状态记录对应分区，其他已有现场正常上传

### Requirement: 冻结原现场并可靠重试

SDK MUST 先持久化核心事件，在同次采集的有界窗口内冻结原身份与诊断后才可上传。进程终止后 MUST 使用已有持久材料恢复，未完成分区记录采集中断。应用、原事件 ID、时间、身份和载荷 MUST 在重试中保持稳定。冻结前 MUST 按未压缩 JSON 字节裁剪和脱敏，并保留截断状态。

#### Scenario: 进程在诊断采集中退出

- **WHEN** 核心事件已提交，但原进程在补充 trace 或诊断完成前退出
- **THEN** 下次启动恢复原事件和已提交的诊断，缺失现场标为中断，不用新进程数据替代原现场

#### Scenario: 断网、服务端暂时失败或确认格式错误

- **WHEN** 已冻结事件发送失败、收到重试响应或收到无法匹配当前请求的业务确认
- **THEN** SDK 保留事件，按公共退避规则重试原载荷，直至得到有效接受、重复或永久拒绝状态

#### Scenario: 关闭上传或保有历史本地报告

- **WHEN** 宿主只启用本地采集、关闭上传、或首次启用上传时已经有纯本地历史报告
- **THEN** 本地报告读写可用，关闭期间不发送请求，未登记为待上传的历史本地报告不回灌

### Requirement: 在已启用的 ANR 会话中记录有界的主线程消息调度

SDK MUST 仅在已启用并启动的 ANR 会话中记录主线程消息，支持独立 ANR 接入。已完成消息按单调时间测量实际执行耗时，按主线程 CPU 时钟测量 CPU 耗时。最近历史 MUST 同时受采样前 30 秒的观察窗口和 100 条历史记录限制，执行中消息单独保留。记录至少区分短消息组、长消息、无调度间隔和执行中消息。SDK MUST 保留可用的调度历史并标识已知采集缺口。

#### Scenario: 短消息累计达到结算阈值

- **WHEN** 连续可观测的短消息各自 Wall Time 不超过 200 ms，且累计执行耗时达到或超过 300 ms
- **THEN** 生成一条短消息组，保留消息数量、实际起止时间、执行耗时之和及可测 CPU 耗时之和；短消息间隔计入组的时间跨度，执行耗时只累计消息执行区间

#### Scenario: 长消息打断短消息组

- **WHEN** 已累加 60 ms 和 80 ms 两条短消息，随后一条消息的 Wall Time 为 640 ms
- **THEN** 历史先记录两条短消息组成的 140 ms 记录，再记录一条 640 ms 长消息；两条记录的条数和耗时各自独立，长消息保留可识别的 Handler 和 Callback

#### Scenario: 长间隔切分短消息组

- **WHEN** 上条消息结束到下条消息开始的可观测间隔超过 100 ms
- **THEN** 先结算上一组短消息，再单独记录无调度间隔；间隔消息数为零，无 CPU 耗时，并和下一组消息分开

#### Scenario: 高密度消息与观察边界

- **WHEN** 历史超出时间窗口或 100 条记录容量
- **THEN** 从最早记录起淘汰，保留与观察窗口相交的最新记录及其真实耗时；条数预算造成窗口内记录缺失时标识截断，执行中消息不占历史条数

#### Scenario: 监听不可用或会话关闭

- **WHEN** 监听无法挂接、检测到覆盖中断，或最后一个 ANR 会话持有者关闭
- **THEN** 不可用的现场明确标识原因；已知覆盖中断切断消息和间隔配对；关闭仅释放 ANR 的监听和内存记录，不影响其他观察者或已保存的报告

### Requirement: 早期冻结同次信号的消息调度快照

SDK MUST 在外部 SIGQUIT 的早期 Java 采样中获取有界的独立快照，使用该次采样点和捕获标识关联现有 ANR 报告。采样 MUST 可在主线程阻塞时工作，保留现有 Matrix 判定、信号转交和报告类型。确认后的快照 MUST 随原报告保存并参与现有事件冻结和重试。

#### Scenario: 采样时存在尚未结算的短消息和执行中消息

- **WHEN** 主线程在一组未到 300 ms 的短消息之后开始执行下一条消息，且 ANR 采样发生在这条消息结束前
- **THEN** 快照保留尚未结算的短消息组及独立的执行中消息；执行中消息记录截至采样点的 Wall Time，CPU Time 缺省；保存和读取快照不改变后续聚合

#### Scenario: 轮询延迟确认及相邻捕获

- **WHEN** 系统错误状态晚于消息采样命中，期间主线程恢复执行，或紧接着出现另一次捕获
- **THEN** 每个已确认事件只使用其捕获时的快照，排除采样点之后实际完成的新消息，不从恢复后的状态补拍；仅收到信号而未确认的样本不生成 ANR 事件

#### Scenario: 采样竞争或确定的记录缺口

- **WHEN** 快照无法立即安全读取、监听不可用，或有一段已知未观测区域
- **THEN** 报告仍沿现有路径保存；调度分区提供不可用或部分采集状态，不补造执行中消息、零值或跨缺口无调度区间

#### Scenario: 重启补传和调度分区超限

- **WHEN** 原进程已提交带快照的本地报告且上传需重试，或调度分区超出 16 KiB JSON 预算
- **THEN** 裁剪保留最新可用记录并标记截断，优先保留已获得的执行中消息；已冻结事件的内容、身份及时间保持一致，重启时只使用原进程已持久化证据
