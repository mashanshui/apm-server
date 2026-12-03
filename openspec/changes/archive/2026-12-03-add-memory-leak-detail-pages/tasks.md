# Tasks

## 1. 后端：报告列表与详情查询

- [x] 1.1 在 `memory.api` 新增响应类型（报告列表项、报告列表响应、报告详情响应）并为 `MemoryLeakQueries` 增加 `reports(appId, signature, query)`、`report(appId, eventId)`；`bash backend/gradlew -p backend compileJava` 通过
- [x] 1.2 在 `MemoryLeakQueryFacade` 实现参数白名单（公共筛选去掉 signature，加 page/pageSize）、signature 非空与长度校验、eventId UUID 校验，不存在时抛出 404 `EVENT_NOT_FOUND`；新增单元测试覆盖未知参数、重复 signature、超长时间范围、非法 eventId 并通过
- [x] 1.3 在 `ClickHouseMemoryLeakQuerySql` 新增基于 matched CTE 的报告列表 SQL（total + 当前页标量列、`event_time DESC, event_id ASC`、long offset、不选 `report_json`）；SQL 单测断言不含 `report_json`、包含 app_id 与时间条件、keyword/引号转义安全
- [x] 1.4 为 `MemoryLeakReportRepository` 增加报告列表方法并实现 ClickHouse 与内存两种仓储；`ClickHouseMemoryLeakAggregationTests` 增加用例：同报告重复 signature 只出现一次、跨应用不可见、分页稳定、超过末页返回空 items 与正确 total
- [x] 1.5 在 `MemoryLeakReportController` 暴露 `GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports` 与 `GET /api/v1/apps/{appId}/memory-leaks/reports/{eventId}`，复用 `requireView`；详情响应映射元数据、paths 与 report 原文，不含附件与哈希字段
- [x] 1.6 在 `MemoryLeakReportApiIntegrationTests` 增加 HTTP 用例：使用真实 KOOM 样例上传后查询列表与详情、无引用链报告详情、非成员与不存在返回 404、非法参数 400、详情响应无 attachment 字段；`bash backend/gradlew -p backend test --tests '*MemoryLeak*'` 全部通过
- [x] 1.7 在固定规模数据上对报告列表 SQL 执行 `EXPLAIN`/记录扫描行数，确认走主键前缀且受查询预算约束，结论记录到 PR 说明

## 2. 前端：数据层与公共组件

- [x] 2.1 扩展 `types/memoryLeak.ts` 与 `api/memoryLeakApi.ts`，新增 `reports`、`report` 方法（signature/eventId 使用 `pathSegment` 编码）；`memoryLeakApi.test.ts` 覆盖 URL 与参数构建并通过
- [x] 2.2 新增 `utils/memoryLeakReport.ts`：数值/带 `mb` 后缀字符串宽松解析与原文回退、threadList 拆分及前缀分组、dumpReason 到突出指标的映射；`memoryLeakReport.test.ts` 用真实样例断言 `Thread ×700`、`pss` 解析、无法解析时回退原文
- [x] 2.3 新增 `components/MemoryLeakPathChain.vue`（首尾高亮、referenceType 样式、>5 节点折叠、复制、应用包名突出、纯文本渲染）；组件测试覆盖 11 节点折叠/展开与 HTML 字符按文本显示

## 3. 前端：问题详情页

- [x] 3.1 注册 `memory-leak-issue-detail` 路由，并在 `MemoryLeakIssueTable.vue` 每行增加携带当前列表 query 的详情链接；`MemoryLeakIssueTable.test.ts` 断言链接目标与 query，行内展开测试仍通过
- [x] 3.2 实现 `MemoryLeakIssueDetailView.vue`：标题区、指标卡（不显示占比）、复用 `MemoryLeakTrendChart` 的 signature 趋势、`MemoryLeakPathChain`、报告分页列表与返回列表链接；各区域独立加载/错误/重试/空状态
- [x] 3.3 新增 `MemoryLeakIssueDetailView.test.ts`：摘要不渲染占比、趋势失败不影响报告列表、报告行跳转报告详情、URL 恢复筛选与报告页码；`npm --prefix frontend run test` 通过

## 4. 前端：报告详情页

- [x] 4.1 注册 `memory-leak-report-detail` 路由并实现 `MemoryLeakReportDetailView.vue`：标题区、运行时快照卡片（按 dumpReason 突出）、元数据键值表、疑似问题折叠列表（含跳转问题详情）、leakObjects（size 标注 SDK 原值、不换算字节）、classInfos、线程分组、默认折叠可复制的原始 JSON；窄屏单栏
- [x] 4.2 新增 `MemoryLeakReportDetailView.test.ts`：thread_oom 时线程区默认展开且线程卡突出、Bitmap size 显示原值、无 threadList 时显示无数据、404 显示失败状态、无 gcPaths 时疑似问题为空；`npm --prefix frontend run test` 与 `npm --prefix frontend run typecheck` 通过

## 5. 集成验证

- [x] 5.1 本地启动后端（内存或 ClickHouse 模式）与前端，上传 KOOM 样例报告，人工走通“列表 → 问题详情 → 报告详情 → 返回”，截图附到 PR 说明
- [x] 5.2 运行 `bash backend/gradlew -p backend test` 与 `npm --prefix frontend run build`，确认全部通过

## 6. 应用级内存报告列表

- [x] 6.1 后端扩展 `MemoryLeakQueries`、`MemoryLeakQueryFacade`、`MemoryLeakQueryService`、`MemoryLeakReportRepository`（ClickHouse + 内存实现）、`ClickHouseMemoryLeakQuerySql` 与 `MemoryLeakReportController`，暴露 `GET /api/v1/apps/{appId}/memory-leaks/reports`（无 `signature`/`keyword` 时包含空 `gcPaths` 报告、不读 `report_json`），并补充 SQL/聚合/HTTP 测试
- [x] 6.2 前端扩展 `api/memoryLeakApi.ts`、注册 `memory-leak-reports` 路由、更新 `AppLayout.vue`（「内存分析」下新增「内存报告列表」及高亮规则）与 `jankNavigation.ts` 应用切换，实现 `MemoryLeakReportListView.vue` 并更新 `MemoryLeakReportDetailView.vue` 返回逻辑
- [x] 6.3 补充 `MemoryLeakReportListView.test.ts`、`memoryLeakApi.test.ts` 与 `MemoryLeakReportDetailView.test.ts` 用例，运行 `bash backend/gradlew -p backend test`、`npm --prefix frontend run test` 与 `npm --prefix frontend run build` 确认全部通过

## 7. 统一设备、启动和进程身份名称

- [x] 7.1 报告详情接口返回已保存的 `processId`；历史值缺失时返回 null，保留应用授权与现有字段。
- [x] 7.2 内存报告详情复用统一身份组件展示并复制三个 ID；列表、筛选和关联报告区统一标注“设备 ID”与“进程名”。
- [x] 7.3 验证三个 ID 各自的显示、复制、缺失值与权限边界，并执行相关前后端测试及前端构建。

## Workflow follow-up

- 查询计划、浏览器验收和截图见 [PR 说明草稿](PR说明.md)。
- 归档前按 `openspec/config.yaml` 指导调用 knowledge-sync，补充 `docs/api/memory-leak-reports-api.md` 新接口及前端/后端知识库相关主题。
- 记录到路线图：维度分布统计、只读 Agent 详情查询、size 语义按类型解释。
- 用户确认暂不处理 signature 恰为 `.`、`..` 或包含空字符的详情导航与查询；报告上报规则不变，后续需另行设计兼容传输。
