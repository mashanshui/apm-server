# ANR 跨端采集、补传与调度时序验收

本页汇总 Android Signal ANR 上报、断网补传、Release mapping 还原及主线程消息调度时序的独立验收摘要与限制；详细记录与截图见原始归档。

## 设备采集与断网补传

- **执行环境**：2026-11-25，Android 15（API 35）arm64-v8a Pixel 6 只读模拟器，隔离 Spring Boot、PostgreSQL 16 和 ClickHouse 26.7。
- **系统输入 ANR 与一致性**：真实触发 5 秒输入分发超时生成 `SIGNAL_ANR`，本地冻结报告、ClickHouse 与授权 HTTP 详情在事件身份、时间、版本、构建、判定来源及 ART trace 原文上完全一致；手动 trace 仅留本地，不污染服务端计数。
- **断网重启与响应丢失**：断网触发 ANR 后强杀重启，冻结载荷保持一致；恢复联网后经故障代理在服务端落库后丢弃响应，客户端保留队列并退避重发，服务端返回 `accepted=0, duplicate=1` 后清空队列，事件仅落库一次；跨应用成员访问详情返回 404。
- **Release 混淆与晚上传 mapping**：启用 R8 的不可调试 Release APK 触发真实输入 ANR 并上传，上传后主线程栈与 trace 先处于待还原状态；晚上传同构建 mapping 后主线程栈还原成功、trace 标记部分还原，Native 98 行原文与顺序不变，Web 支持切换原文/还原视图。

## 调度时序验收

- **执行环境**：2026-11-28，Android 15（API 35）arm64-v8a Pixel 6 只读模拟器，隔离 PostgreSQL 16 + 独立后端（内存事件存储）与登录态浏览器。
- **两类真实输入 ANR 核对**：
  - 单条消息持续阻塞（~14195 ms 执行中消息）与历史长消息+新消息（2501 ms + 5010 ms 已完成长消息 + 11.9 ms 执行中消息）均通过 `InputDispatcher` 真实触发，本地报告与授权详情的 `dispatchTimeline` 逐字段一致，Web 过滤长耗时消息与短消息组统计准确。
  - 断网强杀重启后 `dispatchTimeline` 冻结载荷不变、事件身份不变，恢复联网后补传与详情完全一致。
- **受控 CPU 与高密度开销**：`AnrDispatchPerformanceInstrumentedTest` 验证 350 ms 等待消息（CPU 0 ms）与 350 ms 计算消息（CPU 346 ms）区分准确；每轮 15000 条空消息三轮平均增加约 14.04 微秒主线程 CPU 与约 3733 字节进程级分配/消息，固定历史窗口截断上限 100 条。
- **验证限制**：结果仅覆盖上述 Pixel 6 API 35 模拟器与受控负载，不代表物理真机、其他 Android 版本/厂商 ROM、长期驻留内存稳定性或生产容量；较早的 API 33 真机证据仅覆盖原本地采集。

## 原始归档与附件

- [ANR 跨端上报与 Release mapping 验收原文](../../openspec/changes/archive/2026-11-25-add-android-anr-reporting/device-validation.md)
- [ANR 调度时序验收原文与截图](../../openspec/changes/archive/2026-11-28-add-anr-dispatch-timeline/verification/验收记录.md)
- [早期纯本地采集场景矩阵](../../openspec/changes/archive/2026-11-21-add-android-anr-collection/scenario-matrix.md) · [早期本地验证记录](../../openspec/changes/archive/2026-11-21-add-android-anr-collection/verification.md)

返回[跨端验收资料](README.md)。
