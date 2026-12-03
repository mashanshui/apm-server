# Proposal

## Why

Java 内存泄漏页面目前只有聚合列表和行内引用链，用户无法查看某个疑似问题具体出现在哪些报告中，也看不到 SDK 报告中已保存的运行时快照（JVM/PSS/线程/FD）、大对象、类实例统计和线程列表，导致排查线程泄漏、Bitmap 超阈值等问题时缺少关键现场证据。服务端已完整保存 report 原文，具备直接支撑详情展示的数据基础。

## What Changes

- 新增问题详情页 `/apps/:appId/memory-leaks/issues/:signature`：展示问题摘要（类名、原因、signature、GC Root）、发生次数/影响设备/最近发生/版本、按 signature 过滤的趋势、完整引用链，以及该问题下的报告分页列表。
- 新增报告详情页 `/apps/:appId/memory-leaks/reports/:eventId`：展示事件元数据、运行时快照、本报告全部疑似问题及引用链、leakObjects、classInfos、按名称前缀分组的线程列表和可折叠的原始报告 JSON。
- 在「内存分析」侧边栏分组下新增「内存报告列表」页 `/apps/:appId/memory-leaks/reports`：按时间范围与公共筛选分页浏览应用下全部内存报告（含无 `gcPaths` 的报告），点击行进入报告详情页，返回时恢复原筛选与分页。
- 列表页问题行增加进入问题详情的入口，保留现有行内展开引用链。
- 新增服务端查询接口：
  - `GET /api/v1/apps/{appId}/memory-leaks/reports`：应用级内存报告分页列表，复用标量列，未按路径筛选时包含无引用链报告，不读取报告正文。
  - `GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports`：问题下的报告分页列表，仅返回标量列，不读取报告正文。
  - `GET /api/v1/apps/{appId}/memory-leaks/reports/{eventId}`：按主键返回单份报告的元数据、已解析引用链和报告原文。
- 问题详情页的摘要与趋势复用现有 issues/trend 接口（带 signature 过滤），不新增聚合接口。
- 非目标：维度分布统计、HPROF 解析/下载、只读 Agent（MCP）详情查询、size 到内存字节的换算，均记录为后续路线图。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `memory-leak-reports-server`：新增应用级报告列表、问题报告列表与单报告详情三项授权查询要求。
- `memory-leak-reports-frontend`：取消“首版不提供内存详情路由”的限制，在「内存分析」下新增内存报告列表页，新增问题详情页与报告详情页要求，列表行增加详情入口。
- `event-process-identity`：内存报告详情复用统一身份展示，分别显示设备 ID、启动 ID 和进程 ID，并保留进程名。

## Impact

- 后端：`memory` 模块的 `MemoryLeakQueries`、`MemoryLeakReportController`、`MemoryLeakReportRepository` 及 ClickHouse/内存两种实现、`ClickHouseMemoryLeakQuerySql`；新增响应 DTO 与测试。无数据库迁移（复用 `apm_memory_report` 现有列与主键）。
- 前端：`router`、`AppLayout.vue`、`jankNavigation.ts`、`api/memoryLeakApi.ts`、`types/memoryLeak.ts`、`MemoryLeakIssueTable.vue`；新增三个视图（报告列表、问题详情、报告详情）、引用链组件、报告解析工具及测试。
- API 文档：`docs/api/memory-leak-reports-api.md` 需在归档时通过 knowledge-sync 补充三个新接口。
- Android SDK、上传协议与 MCP 服务不变。

## 本次明确边界

- 用户确认暂不处理 signature 恰为 `.`、`..` 或包含空字符时的详情导航与查询；原有报告上报和保存规则不变。普通特殊字符仍按路径字面值支持。
