# 技术设计：内存泄漏问题仅保留 Activity Leak 与 Fragment Leak

## Context

动机见 `proposal.md`。当前内存泄漏报告的采集、持久化与查询链路如下：

- Android 端 `performance-leak` 原样上传 KOOM 生成的 `hprof.json`，后端 `MemoryLeakReportParser` 校验并保存完整 `report_json` 以及去重后的 `gc_paths_json` 至 ClickHouse 表 `apm_memory_report`（开发/测试另提供 `InMemoryMemoryLeakReportRepository`）。
- 后端 `MemoryLeakQueryFacade` 统一承接 Web 控制台与只读 Agent/MCP 的查询入口：
  - `GET /api/v1/apps/{appId}/memory-leaks/issues`
  - `GET /api/v1/apps/{appId}/memory-leaks/trend`
  - `GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports`
  - `GET /api/v1/apps/{appId}/memory-leaks/reports`
  - `GET /api/v1/apps/{appId}/memory-leaks/reports/{eventId}`
- 当前后端「全部报告列表」与「问题下同组报告列表」共用 `MemoryLeakQueryService.reports()` / `MemoryLeakReportRepository.reports()`，且在 ClickHouse 查询中与 `issues`、`trend` 共用 `ClickHouseMemoryLeakQuerySql.matched(filter)` 展开并匹配 `gc_paths_json`。
- 前端「内存概述」页、「泄漏问题」页、「问题详情」页消费问题/趋势/同组报告接口；「全部报告」页与独立「报告详情」页消费全部报告/单份报告详情接口，其中 `MemoryReportContent.vue` 对每条 `path` 均渲染了「查看问题详情」链接。

## Goals / Non-Goals

**Goals:**

- 在后端持久化（ClickHouse）与内存验证模式（`InMemoryMemoryLeakReportRepository`、`MemoryLeakReferenceQueries`）中，确保问题列表、问题趋势、问题下同组报告三类接口及复用的只读 Agent/MCP 入口均严格仅匹配 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak` 的路径。
- 保持「全部报告」列表（含 `signature`、`keyword` 筛选）与单份报告详情对全量报告、全量路径及原始 `report` JSON 的无损查询能力。
- 保持过滤逻辑全部下推至 ClickHouse 数据库侧，不增加表结构变更、不回刷历史数据、不加载 `report_json` 正文。
- 消除前端从独立报告详情的非 `Activity Leak` / `Fragment Leak` 路径跳转到问题详情页造成的空状态或样本不匹配。

**Non-Goals:**

- 不修改 Android SDK、KOOM 配置、上报协议（`POST /ingest/v1/memory-reports`）、入库解析与内容幂等摘要逻辑。
- 不修改 ClickHouse / PostgreSQL 表结构，不执行历史数据回刷。
- 不新增 `leakReason` 多选筛选器、白名单配置项或 URL 查询参数。
- 不调整单份报告详情返回的 `paths` 或 `report` 原文结构。

## Decisions

### 1. 在查询层按场景分流，而非在入库层或 SDK 端裁剪

- **决策**：保持上传、入库解析和 `gc_paths_json` 完整落库不变；在查询侧显式区分「泄漏问题路径匹配（仅 `Activity Leak` / `Fragment Leak`）」与「全部报告路径匹配（全量 `gcPaths`）」。
- **理由**：
  1. 历史已入库的 ClickHouse 报告无需迁移即可立即生效；
  2. 线上旧版 Android 客户端继续上传全量 KOOM 报告时不会污染「泄漏问题」看板；
  3. 完整保留原始 `gc_paths_json` 与 `report_json`，既满足「全部报告显示全部」的业务要求，也不破坏 `payload_hash` 幂等语义。
- **备选方案与取舍**：
  - *在 `MemoryLeakReportParser` 入库过滤 `gc_paths_json`*：无法覆盖历史存量数据，且会导致「全部报告」按 `signature` / `keyword` 无法搜索大数组/大图报告，还会使报告详情 `paths` 丢失非泄漏路径。
  - *在 Android `performance-leak` 端过滤*：无法拦截旧版本 App，且可能误丢线程/FD OOM 等不含 Activity/Fragment 泄漏的现场报告。

### 2. 使用大小写敏感精确值集合 `('Activity Leak', 'Fragment Leak')`

- **决策**：后端在领域层定义统一常量集合 `Set.of("Activity Leak", "Fragment Leak")`（及对应 ClickHouse 谓词 `JSONExtractString(path,'leakReason') IN ('Activity Leak','Fragment Leak')`），前端定义等价的共享辅助判断函数（如 `isTrackedMemoryLeakReason(leakReason)`）。
- **理由**：KOOM 源码中两类组件泄漏的 `leakReason` 为固定常量 `"Activity Leak"` 和 `"Fragment Leak"`，而大对象类告警为带动态后缀的字符串（如 `Bitmap Size Over Threshold, ...`、`Primitive Array Size Over Threshold, ...`）。精确匹配无前缀/子串误匹配风险，且 SQL 谓词清晰、易于索引/向量化求值。
- **备选方案与取舍**：
  - *子串匹配（如包含 `Leak`）*：未来若出现其他自定义 `... Leak` 原因会意外进入统计，违背“只要这两种类型”的明确口径。

### 3. 解耦「问题下同组报告」与「全部报告」的仓储查询路径

- **决策**：在 `MemoryLeakQueryFilter` 中避免把“是否限制泄漏类型”暴露为外部查询参数，而是由后端内部查询入口显式区分：
  - `MemoryLeakQueryFacade.reports(appId, query)`（对应 `/memory-leaks/reports`）走**全量报告模式**，当提供 `signature` 或 `keyword` 时在报告全部 `gcPaths` 上匹配；
  - `MemoryLeakQueryFacade.reports(appId, signature, query)`（对应 `/memory-leaks/issues/{signature}/reports`）走**泄漏问题模式**，仅匹配 `leakReason IN ('Activity Leak', 'Fragment Leak')` 的路径；
  - `issues()` 与 `trend()` 固定走**泄漏问题模式**。
- **实现方式**：在 `MemoryLeakReportRepository`（或 `ClickHouseMemoryLeakQuerySql` 内部辅助方法）通过显式布尔标志或独立方法（例如 `issueReports(...)` 与 `reports(...)`，或内部 `matched(filter, boolean onlyLeakIssues)`）隔离两套匹配逻辑，并保证 `ClickHouseMemoryLeakReportRepository`、`InMemoryMemoryLeakReportRepository` 与 `MemoryLeakReferenceQueries` 行为严格一致。
- **性能边界**：ClickHouse 侧仍在既有 `expanded -> matched` CTE 内完成筛选，仅在 `WHERE` 子句追加单次 `JSONExtractString(path, 'leakReason') IN ('Activity Leak', 'Fragment Leak')` 谓词，不增加额外表扫描、不读取 `report_json`；反而会减少进入 `GROUP BY` 聚合与 `uniqExact` 的行数，降低内存与响应体消耗，原有 2000 ms / 500 万行 / 512 MiB / 256 MiB / 8 MiB 查询预算完全适用。

### 4. 前端详情页入口防死链与深链接保护

- **决策**：
  - `MemoryReportContent.vue` 在独立报告详情中仍完整列出 `report.paths`，但仅对满足 `isTrackedMemoryLeakReason(path.leakReason)` 的路径渲染「查看问题详情」链接；其他路径不渲染跳转链接并显示轻量提示（不计入泄漏问题统计）。
  - `MemoryLeakIssueDetailView.vue` 在加载单份样本或校验 `originEventId` 固定样本时，要求报告中存在 `path.signature === expected && isTrackedMemoryLeakReason(path.leakReason)` 的路径，否则按签名不匹配提示，避免手输深链接展示非目标类型的单份报告而同组列表和摘要为空。
  - `MemoryLeakReportsView.vue` 与 `MemoryOverviewView.vue` 更新副标题/空状态提示，明确泄漏问题仅统计 `Activity Leak` 与 `Fragment Leak`，其他原始记录可在「全部报告」查看。

## Risks / Trade-offs

- **[风险] 现有后端/前端自动化测试夹具中使用了非 `Activity Leak` / `Fragment Leak` 的自定义 `leakReason`（例如 `Test leak`、`Bitmap Size Over Threshold`）导致原有断言受影响** → 在实施阶段逐一核查 `MemoryLeak*Tests` 与前端 `*.test.ts` 的测试数据：验证一般聚合/分页/去重/SQL 行为的用例统一使用 `Activity Leak` / `Fragment Leak`，同时专门补充覆盖“过滤非目标类型 + 全部报告保留”的对照用例。
- **[风险] 同一 `signature` 在极端情况下同时在两条路径里出现不同 `leakReason`（极低概率，因 KOOM 签名基于引用链）** → 问题聚合、趋势、问题下报告和前端固定样本校验均以 `(signature, leakReason IN ('Activity Leak', 'Fragment Leak'))` 联合判定，保证各入口口径一致。
- **[风险] 用户从独立报告详情或概述页困惑为什么总报告数大于泄漏问题数** → 在「泄漏问题」页、「内存概述」页和独立报告详情的非目标路径处给出简明中文说明，引导在「全部报告」查看完整原始报告。

## Migration Plan

- 无需数据库迁移、环境变量变更或 Android SDK 发版。
- 后端与前端随常规发布上线后，ClickHouse 中存量与新增报告立即按新口径展示；若需回滚，直接回退后端与前端镜像即可，底层报告事实无任何数据损毁或格式变更。
