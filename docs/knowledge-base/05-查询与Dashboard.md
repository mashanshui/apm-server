# 查询与 Dashboard

## 用户分析

应用成员可从一级菜单进入最近七天的上报时间列表，或点击异常详情中的单个 ID 查看发生时间前后各 24 小时的时间线。列表可无身份浏览，时间线按设备和启动分组，缺失启动单列为未知。按上报时间筛选仍保留原发生顺序。九类数据的粒度、排序和续页见[用户分析 API](../api/user-analysis-api.md)。

## 查询 API

网页先确认应用访问权，再按领域提交时间窗与筛选条件。服务端在 ClickHouse 过滤、去重、聚合和分页，列表只读摘要，详情按事件读取大载荷。改变筛选时重新查询，不能把旧游标用于新条件。入口与资源约束见[正式 API](../api/README.md)和[后端查询链路](../../backend/docs/knowledge-base/02-接收解析与查询链路.md)。

| 排查目标 | 如何理解结果 | 口径与筛选 |
|---|---|---|
| 定位致命异常 | 从概述高频榜或[问题列表](../../frontend/docs/knowledge-base/03-页面路由与交互.md#崩溃问题列表)进入双栏详情，在同一指纹内切换上报。还原可能改变 JVM 归组，不增加事件数。 | [Crash 查询](../api/crash-api.md#查询接口) |
| 分析无响应 | 按趋势和高频问题定位同组上报，结合主线程、消息调度时序与 trace 查看单次现场。事件数和设备数不能直接换算为 ANR 率。 | [ANR 查询](../api/anr-api.md#查询) |
| 判断卡顿严重度 | 先看精确消息耗时，再结合采样覆盖率、空洞和估算调用树定位原因。 | [卡顿查询](../api/jank-server-api.md#卡顿查询-api) |
| 观察流畅度 | 按算法版本比较场景 FPS 和设备日挂起率，区分无数据、无有效记录与分母不足。 | [指标查询](../api/jank-server-api.md#fps设备日挂起率和多维查询) |
| 排查运行峰值 | 补报沿用原运行时间，各指标独立筛选峰值时的场景和前后台。 | [内存指标](../api/memory-metrics-api.md) |
| 检查疑似泄漏 | 先按签名看影响范围，再从问题或报告列表下钻单份报告。对象 size 不解释为泄漏字节。 | [报告查询](../api/memory-leak-reports-api.md) |

切换应用、取消在途请求和过期响应处理见[前端状态管理](../../frontend/docs/knowledge-base/04-API数据模型与状态管理.md#查询状态管理)。

## Dashboard 当前与目标清单

Crash、ANR、卡顿、内存和用户分析使用浏览器本地时间输入，标注结束边界，保留各接口的分桶时区与统计口径。筛选、局部重试与详情交互见[分析页交互](../../frontend/docs/knowledge-base/03-页面路由与交互.md#分析页交互)。

当前页面入口见[前端路由表](../../frontend/docs/knowledge-base/03-页面路由与交互.md#路由表)。Grafana 的 Crash 版本对比直接查询事实与状态表，Vue 版本分析使用独立的[版本质量对比接口](../api/version-comparison-api.md)。

| Dashboard | 核心内容 | 主要筛选 |
|---|---|---|
| 全局总览（目标） | 事件量、活跃设备、启动 p95、卡顿率、ANR 率、网络错误率 | 时间、应用、版本、渠道、环境 |
| 启动分析（目标） | 冷/温/热启动趋势、分位数、阶段耗时、慢样本 | 版本、设备、系统、启动类型 |
| 网络分析（目标） | 接口耗时、错误率、状态码、DNS/连接/TLS/TTFB 分解 | 域名、路径、网络、版本 |
| 卡顿分析 | 精确消息耗时、问题/事件/采样证据、场景 FPS、设备日挂起率和受影响设备 | 场景、设备、系统、版本、算法 |
| 内存概述 | 分开展示运行峰值和泄漏问题，可下钻到运行或报告 | 时间、版本、机型、进程 |
| 运行峰值 | PSS、VSS、Java 堆平均值、分位趋势与单项前 20 条运行 | 时间、版本、系统、设备、进程、Activity 名称、前后台 |
| SDK 内存异常 | signature 问题聚合、发生/设备趋势、引用链及报告列表/详情 | 时间、版本、设备、进程名、场景、厂商、SDK 等正式白名单 |
| 版本分析 | 应用总览同口径的版本指标、趋势和问题变化 | 按版本名比较，保留版本码范围与构建数量 |
| Grafana Crash 版本对比 | 各版本启动/崩溃会话、每千会话崩溃率和受影响设备；性能分位数回归仍为目标 | 当前资源按应用版本分组，复用时间/应用/渠道等变量 |
| 数据质量（目标） | 上报延迟、拒绝量、Schema 分布、无数据告警 | SDK 版本、Schema、应用 |

Crash 详情在主异常之外展示崩溃线程、其他线程当前栈、logcat 缓冲区、内存、FD、进程和设备信息，分别标明采集/还原状态与截断；缺失和数值零不混淆。会话失效或退出时，详情立即清空并取消在途请求，跳转完成前也不接受旧响应。线程现场只代表处理期间近似快照；概览、趋势和列表不读取大诊断载荷。网页现场不扩展分析任务冻结证据。

## 全局变量

```text
app_id, app_version, channel, environment, os_version,
device_model, network_type, event_type, interval
```

时间范围使用 Grafana 自带时间选择器。当前 JVM Crash Dashboard 实际使用应用、版本、渠道、环境、Android 版本、设备型号和问题指纹变量；`network_type`、`event_type`、`interval` 仍是通用方案变量，不代表当前 Crash API 已提供对应筛选。

## Grafana 查询规则

- 使用专用 ClickHouse 只读账户，仅授权指定库表的 `SELECT`。
- ClickHouse 不暴露公网，Grafana 通过内网访问。
- 目标架构默认查询聚合表；当前 Dashboard JSON 查询新 Crash 事实/最新状态轻量投影，并设置扫描/内存/时间及结果预算。后端 Crash 查询已在 ClickHouse 内完成过滤、统计和分页，卡顿与内存各自保留其领域查询实现。
- 设置查询超时和最大返回行数。
- Dashboard JSON 进入 Git 管理。
- 多租户场景不能仅靠隐藏 `app_id` 变量隔离数据，应使用数据源隔离、行级策略或后端查询代理。

## Grafana 与 Vue 的边界

Grafana 适合趋势、排行、筛选、临时分析和告警；Vue 更适合产品交互和逐层下钻。当前页面范围与产品化待办见[前端产品范围与当前状态](../../frontend/docs/knowledge-base/01-产品范围与当前状态.md)和[维护约定与待办](../../frontend/docs/knowledge-base/08-维护约定与待办.md)。

Vue 通过同源 HTTP 调用后端。Grafana 独立访问 ClickHouse，运维和权限边界见[Grafana 接入](../operations/grafana-clickhouse-install.md)。

## 告警候选

- 启动耗时 p95 超过阈值。
- 网络错误率超过阈值。
- 某版本 ANR 率高于基准版本。
- 卡顿率在短时间窗口内明显增长。
- 连续一段时间没有收到数据。
- 上报拒绝率超过阈值。
- ClickHouse 磁盘使用率超过阈值。

阈值、评估窗口、通知渠道和恢复条件属于待确认的运维参数。

## JVM Crash 查询与 Dashboard 实现

概述、趋势、问题与事件共享应用和时间范围。排行榜按发生次数取前 20 个问题，完整列表默认按最近发生时间降序。两项占比分别使用全范围事件数和跨问题去重设备数作为分母。Crash 与启动会话共用统计基础，缺少分母时不能把崩溃率显示为零。JVM 首次成功后固定还原来源，Native 按帧处理，详情读取当前状态，不触发同步还原。分页期间归组可能改变，复核排行时应固定绝对时间窗重新查询。见[还原机制](../../backend/docs/knowledge-base/symbol-mapping.md)。

Grafana JSON 位于 `backend/src/main/resources/grafana/dashboards/jvm-crash.json`，包含总览卡片、趋势、问题排行、版本对比、状态说明和下钻链接，当前数据源类型为 `vertamedia-clickhouse-datasource`。Dashboard 验收应覆盖固定数据集中的正常、无数据、分母不足和堆栈下钻状态；这些验收不等同于多租户生产权限或大规模性能验收。

## Agent 只读查询边界

只读 Agent HTTP 入口复用 Crash、卡顿和内存查询服务，共 19 个 GET 路由；MCP 提供对应 19 个工具。Crash 已改为 ClickHouse 聚合下推、逻辑事件去重和版本化游标。具体业务字段仍以各领域 API 为准；认证、额度和证据边界见 [Agent HTTP API](../api/agent-query-api.md) 与 [MCP API](../api/mcp-api.md)。本地真实客户端全链路已验收；有限云端有效 Token 查询见[接口证据](../validation/backend-api-cloud-validation.md)；HTTPS 与生产容量尚未验收。
