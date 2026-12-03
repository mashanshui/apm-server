# Design

## Context

- 动机见 proposal.md 的 Why。
- 存储：`apm_memory_report` 以 `ORDER BY (app_id, event_id)` 存放每份报告，包含标量维度列、`report_json`（完整原文）与 `gc_paths_json`，TTL 90 天。`ClickHouseMemoryLeakReportRepository.findByEventId` 已实现主键点查并解析全部列。
- 查询：`ClickHouseMemoryLeakQuerySql.matched(filter)` 生成 `expanded/matched` CTE，完成时间、维度、signature、keyword 过滤及“每报告每 signature 一次”的去重；issues/trend 都基于它。`MemoryLeakQueryFacade` 负责参数白名单、时间范围（默认 24h、最长 31 天）和分页校验，网页与 Agent 共用 `MemoryLeakQueries`。
- 前端：列表页由 `MemoryLeakReportsView` + `MemoryLeakIssueTable`（行内展开引用链）组成，筛选通过 `memoryLeakQuery.ts` 与 URL 同步；Crash、Jank 已有“问题 → 事件列表 → 事件详情”的路由与视图模式可参照。
- 已知数据特征（来自真实 KOOM 样例）：`runningInfo` 数值多为字符串，`pss/rss/vss` 带 `mb` 后缀，`threadList` 是单元素数组、内含逗号拼接的全部线程名；`leakObjects.size` 语义随类型变化（Bitmap 的 2073600 = 1920×1080 像素数，并非字节）；`leakObjects` 与 `gcPaths` 不一一对应。

## Goals / Non-Goals

**Goals:**
- 新接口全部在数据库侧完成过滤、去重、排序、分页；列表不读取 `report_json`。
- 问题详情页最大化复用现有 issues/trend 接口与 `MemoryLeakTrendChart`。
- 报告详情页对 SDK 原文做“宽松解析 + 原样回退”，不因单字段格式异常导致整页失败。

**Non-Goals:**
- 不新增数据库表、列或迁移，不改变 ingest 协议与 Android SDK。
- 不在服务端把 `runningInfo` 结构化为强类型字段（原文已校验深度/大小上限，前端解析即可）。
- 不为只读 Agent / MCP 增加详情工具；不做维度分布统计。

## Decisions

### D1：两级详情而非单页

问题详情（signature）回答“影响多大、引用链是什么”，报告详情（eventId）回答“现场状态如何”。一份报告可含多个 signature，单页无法同时承载两种视角。与 Crash/Jank 的导航模式保持一致，降低学习成本。

备选：在列表行内展开更多信息——无法承载运行时快照和线程列表，且分页刷新会丢失上下文，否决。

### D2：问题详情摘要复用 issues 接口

调用 `issues?signature=X&pageSize=1` 取 `items[0]` 获取类名、原因、GC Root、次数、设备、版本与代表引用链；趋势调用 `trend?signature=X`。

注意：带 signature 过滤时服务端分母只剩该问题，`occurrenceRatio/deviceRatio` 恒为 1，前端必须不显示占比（spec 已约束）。

备选：新增 `issues/{signature}` 摘要接口——与现有聚合口径重复，违反“最小闭环、复用现有链路”原则，否决。

### D3：报告列表 SQL（问题级与应用级）

问题级报告列表（`issues/{signature}/reports`）及带 `signature`/`keyword` 筛选的应用级报告列表复用 `matched` CTE：

```
WITH <matched(filter)>,
     ids AS (SELECT DISTINCT event_id FROM matched)
SELECT
  (SELECT count() FROM ids) AS total,
  (SELECT groupArray(tuple(...标量列...)) FROM (
      SELECT event_id, event_time, app_version, version_code, device_model, manufacturer,
             sdk_int, scene, dump_reason, process_name, anonymous_device_id
      FROM apm_memory_report FINAL
      WHERE app_id = ? AND event_time >= from AND event_time < to AND event_id IN (SELECT event_id FROM ids)
      ORDER BY event_time DESC, event_id ASC LIMIT size OFFSET offset)) AS items
FORMAT JSONEachRow
```

应用级报告列表（`reports`）在 `signature == null && keyword == null` 时，直接查询 `apm_memory_report FINAL` 标量列（仅带 `app_id`、时间范围与维度精确条件），不经过 `ARRAY JOIN`：
- 既保留 `gc_paths_json` 为空的报告（使无引用链报告可从列表直接进入详情），又避免无意义的数组展开开销。
- 复用相同外层标量投影、`ORDER BY event_time DESC, event_id ASC`、long offset 与“空末页仍有总数”语义，`report_json` 始终不被读取。
- 内存验证仓储按同一语义在内存中实现，供测试使用。

备选：应用级报告列表始终走 `matched` CTE——`ARRAY JOIN` 会过滤掉无引用链报告，且无关键词时增加扫描成本，否决。

### D4：报告详情与全量报告查询接口

- 报告详情直接复用 `findByEventId`；响应 DTO 仅映射元数据、`paths`（领域对象中已校验的引用链）和 `report` 原文 JsonNode。
- 用户确认报告详情返回已保存的 `processId`；历史记录缺失时返回 null，不从 `sessionId` 推断。页面复用事件身份组件，分别展示并复制设备 ID、启动 ID 和进程 ID，进程名独立展示。
- 不返回 `payloadHash`、`attachmentDigest`、`attachmentPath`、`attachmentBytes` 等内部字段或 HPROF 相关信息。
- `eventId` 非 UUID → 400 `INVALID_FILTER`；不存在或跨应用 → 404 `EVENT_NOT_FOUND`（复用现有错误码）。授权沿用 `accessControl.requireView`，非成员同样 404。
- `MemoryLeakQueries` 包含 `reports(appId, query)`（应用级列表，白名单为 `COMMON + page/pageSize`）、`reports(appId, signature, query)`（问题级列表，白名单为 `COMMON` 去掉 `signature` 加 `page/pageSize`）与 `report(appId, eventId)`；控制器同步暴露 `GET /api/v1/apps/{appId}/memory-leaks/reports`。

备选：服务端把 runningInfo 拆成结构化字段——字段集合随 KOOM 版本变化且全是字符串，前端宽松解析更稳妥，否决。

### D5：前端模块划分

| 模块 | 职责 |
|---|---|
| `views/MemoryLeakReportListView.vue` | 应用级内存报告分页列表、公共筛选与 URL 同步、进入报告详情 |
| `views/MemoryLeakIssueDetailView.vue` | 摘要卡、趋势、引用链、报告列表；URL 保存筛选与报告列表页码 |
| `views/MemoryLeakReportDetailView.vue` | 元数据、运行时快照、疑似问题、leakObjects、classInfos、线程分组、原始 JSON |
| `components/MemoryLeakPathChain.vue` | 纵向引用链（首尾高亮、referenceType 样式、>5 节点折叠、复制、应用包名突出），两页共用 |
| `utils/memoryLeakReport.ts` | 宽松解析：数字/带 `mb` 后缀字符串 → number 或原文回退；threadList 拆分与前缀分组；dumpReason → 需突出的指标 |
| `api/memoryLeakApi.ts`、`types/memoryLeak.ts` | 新增 `allReports`、`reports`、`report` 方法与类型 |

- 路由：`memory-leak-reports`（`/apps/:appId/memory-leaks/reports`）、`memory-leak-issue-detail`（`/apps/:appId/memory-leaks/issues/:signature`）、`memory-leak-report-detail`（`/apps/:appId/memory-leaks/reports/:eventId`），均为 `meta: { requiresAuth: true, appContext: true }`。
- 导航与切换应用：`AppLayout.vue` 在「内存分析」分组下并列展示「内存指标分析」、「内存泄漏问题」、「内存报告列表」；`memory-leak-reports` 与从报告列表进入的 `memory-leak-report-detail`（无 `issueSignature`）高亮「内存报告列表」，`memory-leaks`、`memory-leak-issue-detail` 与从问题详情进入的 `memory-leak-report-detail` 高亮「内存泄漏问题」。`jankAppSwitchTarget` 在 `memory-leak-reports` 切换应用时跳至目标应用的 `memory-leak-reports` 并保留筛选（清除 `signature`）。
- 列表行与返回上下文：问题列表行新增“详情”链接，query 携带当前全部列表筛选（含 page/sort），详情页“返回列表”按原 query 回到列表；报告列表行进入报告详情时携带当前筛选/分页及 `fromReportList=1`，报告详情优先按 `issueSignature` 返回问题详情，其次按 `fromReportList` 返回「内存报告列表」（保留筛选和分页），其余情况返回问题列表。
- 线程分组规则：按逗号拆分并去除空白，`name.replace(/[-_:]?\d+$/, '')` 作为前缀（如 `Thread-12`→`Thread`，`binder:14737_3`→`binder:14737`），按数量降序显示前若干组，其余可展开。
- 所有字段用插值文本渲染，禁止 `v-html`。

### D6：页面布局

内存报告列表：标题区 → 公共筛选栏（含时间范围与可折叠高级筛选）→ 报告分页表格（发生时间、版本、机型、厂商、SDK、页面、触发原因、进程名、设备 ID、操作）与分页栏。

问题详情：顶部标题区（类名 + 原因徽标 + signature 复制 + GC Root）→ 4 张指标卡（次数、设备、最近发生、版本）→ 趋势 → 左侧引用链 / 右侧预留（后续分布）→ 报告列表。

报告详情：标题区（eventId、发生时间、dumpReason 徽标）→ 左侧运行时快照卡片网格 / 右侧元数据键值表 → 疑似问题折叠列表 → 左 leakObjects / 右 classInfos → 线程分组 → 折叠的原始 JSON。窄屏下双栏改为单栏。

## Risks / Trade-offs

- [`FINAL` + `IN` 子查询在大时间窗下扫描量增加] → 时间窗最长 31 天、复用服务端查询预算，超限返回 408/422；实现时用 `EXPLAIN` 与固定规模数据记录扫描量。
- [report 原文最大 2 MiB，详情响应偏大] → 仅单报告点查，原文已受接收上限约束；原始 JSON 区域默认折叠，不额外格式化大字符串。
- [KOOM 字段格式随版本变化] → 前端解析失败一律原样显示，不显示 0；缺字段显示占位符。
- [signature 作为路径参数] → 前端 `pathSegment` 编码，后端校验非空且不超过字符串上限，仅用于转义后的字面比较。
- [路径规范化和空字符] → 用户确认本次暂不处理恰为 `.`、`..` 或包含空字符的 signature：浏览器会规范化单独的点路径段，Tomcat 在过滤器前拒绝空字符；不改变原有报告上报规则。其他特殊字符由专用路径隔离器按单次解码的字面值查询，其他路径保留默认严格防护。
- [列表 query 透传到详情导致 URL 较长] → 仅透传非空筛选，与现有 `memoryLeakFiltersToQuery` 规则一致。

## Migration Plan

纯新增接口与前端路由，无数据迁移。后端先发布（新接口对旧前端无影响），再发布前端；回滚时撤回前端即可，后端新接口保留无副作用。

## Open Questions

- `filterInstanceTime`、`findGCPathTime` 的单位（KOOM 源码推测为秒）在实现时核对 KOOM 源码后确定显示单位；无法确认时显示“SDK 原值”。
- 运行时快照中“与触发原因对应的突出指标”映射表（thread/fd/heap/vss 等 dumpReason 取值）在实现时依据 KOOM 源码枚举补全，未知原因不突出任何指标。
