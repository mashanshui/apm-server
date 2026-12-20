# 跨端验收资料

本目录保存可复用的独立验收证据。记录中的结果只描述执行时的版本、环境和样本，不代表重新验收或生产能力；测试方法见[平台测试](../knowledge-base/08-测试与质量保障.md)，当前环境以[平台状态](../knowledge-base/00-当前实现与验证边界.md#环境最近核验)为准。

| 证据 | 范围与限制 |
|---|---|
| [SDK 远程配置联合验收](sdk-remote-config.md) | Edge、隔离 Spring Boot/PostgreSQL 与 API 35 arm64 模拟器，逐项验证 42 项发布、缓存及冷启动生效 |
| [Android 版本符号表验收](versioned-android-symbols/README.md) | 2026-11-11 隔离 PostgreSQL/ClickHouse、真实 HTTP、1280px 网页和有效 Token MCP；默认/专用 mapping、SO 原子批次及重启；不含业务环境部署和 Native 地址还原 |
| [Crash 诊断上下文隔离验收](crash-diagnostics/README.md) | API 29/35 模拟器、断网补传、真实进程中断恢复、Release 主辅还原及 1280px 页面截图；最低 API 和真机仍待验证 |
| [Native 符号还原隔离验证](native-symbolication/README.md) | Pixel_6/API 35 真实 SDK、对应 SO、隔离双库、HTTP 与 MCP；已验证 SO 替换与 JVM 强制终止重启恢复；真实设备混淆 mapping 待验证 |
| [Native Crash 分阶段验证](native-crash/README.md) | API 21/29/35/36 arm64 设备回归，API 29/35 隔离服务补传及查询；其他 ABI、真机和生产验收仍待完成 |
| [内存运行峰值独立与联合验收](memory-runtime-peaks/README.md) | 固定集、三个PC视口及Pixel_6真实SDK的J1..J7；启动中断、重试、升级与跨入口一致性，未部署业务环境 |
| [Crash 后台还原隔离验收](background-crash/README.md) | 2026-11-05 新库/真实 HTTP/PC/MCP/Worker、首次成功恢复与百万积压混合查询；未部署现有环境 |
| [Agent 查询链路](agent-query-e2e-validation.md) | 2026-09-29 本地双应用、Inspector、网页及云端入口冒烟；后续有效 Token 云端验证见下行 |
| [接口正确性云端验收](backend-api-cloud-validation.md) | 2026-10-05 JDBC、ClickHouse、Agent/MCP 和真实页面的有限合成样本；历史数据及备份已重置 |
| [单事件分析验收索引](analysis/README.md) | 当前宿主流程、云端控制面、Skill 交付及历史模型质量证据 |

## 归档专项

- FrameMetrics 前台挂起率的[跨端验收](../../openspec/changes/archive/2026-12-20-add-frame-metrics-suspension/evidence/跨端验收.md)和[指标查重投影验证](../../openspec/changes/archive/2026-12-20-add-frame-metrics-suspension/evidence/查重验证.md)覆盖 API 24/27/35 模拟器、隔离后端与 ClickHouse、双算法 31 天跨时区展示及 100 万历史行投影读数；未测物理设备、长期功耗、多实例并发及生产存量物化。
- ANR 的[设备采集与断网补传](../../openspec/changes/archive/2026-11-25-add-android-anr-reporting/device-validation.md)和[调度时序](../../openspec/changes/archive/2026-11-28-add-anr-dispatch-timeline/verification/验收记录.md)保留在对应变更中。设备范围和限制见 [Android 专题](../../android/docs/knowledge-base/18-ANR客户端采集与本地报告.md#验证与限制)。
- 早期联调仅有以下范围摘要。旧内存普通样本与旧 processor 的结果不能用于当前峰值和异步采样验收。

| 主题 | 历史范围 | 未覆盖 |
|---|---|---|
| 旧内存样本 | 2026-09-09，本地正式后端、ClickHouse 固定集与 Edge；写入/重复、精确插值、跨接收日期去重、进程/Activity 筛选及三个 PC 视口 | Android 采集/队列、跨浏览器和生产容量 |
| 内存报告上传 | 2026-09-11，本地 PostgreSQL/ClickHouse/HTTP；metadata+report、可选占位 HPROF、重复/冲突、问题及 5m 趋势 | 当时没有视觉验收；后续有限云端页面见[接口验收](backend-api-cloud-validation.md)；不含真实 HPROF 解析 |
| 进程身份与设备 ZIP | 2026-09-15，processor 1.0.2 实际设备 v3 ZIP 的 UUID v4 解析、云端首次写入/重复/详情，007 六类进程列及 JSON/报告写入 | 不含 SDK 完整生命周期、持久重试和长期故障恢复 |

固定样本和人工计算结果见[固定数据集](../datasets/README.md)；Crash、卡顿及报告的查询计划与性能证据由[后端知识库](../../backend/docs/knowledge-base/README.md)维护。

返回[项目文档导航](../README.md)。
