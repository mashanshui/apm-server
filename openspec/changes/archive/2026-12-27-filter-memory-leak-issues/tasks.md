# 实现任务清单：内存泄漏问题仅保留 Activity Leak 与 Fragment Leak

## 1. 后端泄漏问题查询口径收敛与全部报告解耦

- [x] 1.1 在内存泄漏领域层定义受追踪的泄漏原因常量与判定逻辑（仅精确匹配 `Activity Leak` 与 `Fragment Leak`），并将 `MemoryLeakQueryFacade`、`MemoryLeakQueryService` 与 `MemoryLeakReportRepository` 中「全部报告列表」与「问题下同组报告列表」的查询入口解耦；在 `MemoryLeakReportSqlTests` 中补充单元验证，确保 `issues`、`trend`、问题下 `reports` 携带 `leakReason IN ('Activity Leak','Fragment Leak')` 谓词，而应用级全部 `reports` 在无筛选及携带 `signature`/`keyword` 时均不附带该过滤条件。
- [x] 1.2 更新 `ClickHouseMemoryLeakQuerySql`、`ClickHouseMemoryLeakReportRepository`、`InMemoryMemoryLeakReportRepository` 与 `MemoryLeakReferenceQueries`，使 ClickHouse 持久化查询与内存参考实现严格对齐：仅将 `Activity Leak` 与 `Fragment Leak` 路径纳入问题聚合、占比分母、趋势桶与问题下同组报告，同时保持全部报告列表及单份报告详情完整返回全量报告与全量路径；更新并补充 `MemoryLeakReportTests`、`MemoryLeakReportApiIntegrationTests`、`MemoryLeakSignatureHttpTests`、`MemoryLeakDeviceHttpTests` 与 `ClickHouseMemoryLeakAggregationTests`（含混合路径、仅非目标类型路径、全部报告搜大数组/大图、以及 Agent 查询复用口径用例），执行 `bash backend/gradlew -p backend test --tests "*MemoryLeak*" --tests "*AgentQuery*"` 验证全部通过。

## 2. 前端泄漏问题提示与独立报告详情防死链

- [x] 2.1 在 `frontend/src/utils/memoryLeakReport.ts` 中新增与后端一致的 `Activity Leak` / `Fragment Leak` 判定辅助函数，并补充 `memoryLeakReport.test.ts` 单元测试验证精确匹配（含大小写、前缀及带阈值后缀的非目标文案均返回 `false`）。
- [x] 2.2 更新 `MemoryReportContent.vue`、`MemoryLeakIssueDetailView.vue`、`MemoryLeakReportsView.vue` 与 `MemoryOverviewView.vue`：独立报告详情保留完整 `paths` 展示，但仅对 `Activity Leak` / `Fragment Leak` 路径显示「查看问题详情」入口、对其余路径隐藏跳转并展示不计入泄漏问题统计的说明；问题详情页加载单份样本与固定 `originEventId` 时额外核验目标 `signature` 对应路径为 `Activity Leak` 或 `Fragment Leak`；在「泄漏问题」页与「内存概述」页补充仅统计两类泄漏、完整报告可在「全部报告」查看的文案提示；更新并运行 `MemoryLeakReportDetailView.test.ts`、`MemoryLeakIssueDetailView.test.ts`、`MemoryLeakReportsView.test.ts`、`MemoryOverviewView.test.ts` 与 `memoryLeakReport.test.ts` 验证全部通过。

## 3. 跨端构建与回归核验

- [x] 3.1 执行后端相关回归测试与前端类型检查、测试及构建（`bash backend/gradlew -p backend test` 或完整内存/Agent 套件，以及 `npm --prefix frontend run type-check && npm --prefix frontend run test && npm --prefix frontend run build`），确认无编译错误、无回归失败且未改动 Android SDK 或数据库表结构。

## Workflow follow-up

- 实施并验证通过后，通过 `/openspec-archive-change` 归档 `filter-memory-leak-issues`，归档完成后自动触发 `$knowledge-sync` 同步 `docs/api/memory-leak-reports-api.md` 及相关知识库文档。
