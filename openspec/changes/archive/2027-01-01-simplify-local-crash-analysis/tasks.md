# Tasks

## 1. 数据库迁移与统一应用 Token 入口

- [x] 1.1 新增 `backend/src/main/resources/db/migration/V28__simplify_local_crash_analysis.sql`（创建 `crash_analysis_report` 表及事件分页与过期清理索引，删除 `crash_analysis_run`、`crash_analysis_task`、`analysis_worker_credential` 表），更新 `AnalysisMigrationPostgresTests` 分别校验 V14 历史门禁与 V28 迁移后的新表结构和旧表清理结果，运行 `bash backend/gradlew -p backend test --tests '*AnalysisMigrationPostgresTests'` 验证通过。
- [x] 1.2 修改 `QueryTokenController`：当 `apm.agent.query.enabled` 或 `apm.agent.analysis.enabled` 任一开启时允许 OWNER/ADMIN 创建应用 Agent Token，两者均关闭时拒绝新建但保留列表与撤销；补充覆盖“仅开启分析开关创建 Token”及“双开关关闭拒绝创建”的后端测试并运行验证通过。

- [x] 1.3 V28 直接删除全部旧报告及过期记录，验证旧表删除、新表为空且应用和应用 Token 保留。

## 2. 后端无任务本地分析接口与报告维护

- [x] 2.1 在 `agent` 域实现 `AnalysisSecurityConfig`（`@Order(0)` 匹配 `/api/analysis/v1/**`，通过 `identity.api.QueryTokenAuthentication` 校验 `apm_qt_` Bearer Token，独立校验 `apm.agent.analysis.enabled` 开关与 2 MiB 请求体上限，拒绝 Cookie 与 `X-App-Key` 混用），删除 `WorkerSecurityConfig`、`WorkerCredentialController`、`WorkerCredentialService`、`WorkerTaskController`，运行 `bash backend/gradlew -p backend test --tests '*ArchitectureBaselineTests'` 验证模块依赖合规。
- [x] 2.2 升级 `AnalysisResult` 至 `schemaVersion=5`（移除 `runId`、新增 `eventId`、`toolVersion=0.6.0`），实现 `AnalysisReportService`、`AnalysisReportView`、`AnalysisClientController`（`GET /api/analysis/v1/crashes/events/{eventId}/evidence`、`POST /api/analysis/v1/crashes/events/{eventId}/reports`）与 `AnalysisReportController`（`GET /api/v1/apps/{appId}/crashes/events/{eventId}/analysis-reports`），精简 `AnalysisMaintenance` 仅保留每批最多 100 条的 30 天报告正文过期清理，删除 `AnalysisTaskController`、`AnalysisTaskService`、`AnalysisRunService`、`AnalysisTaskView`；编写并运行 `AnalysisReportPostgresTests`（替代 `AnalysisTaskPostgresTests`）覆盖证据拉取、脱敏与大小上限、跨应用隔离、非 JVM/非 fatal 拒绝、幂等提交与冲突、结构/引用校验、网页分页、功能开关关闭及 30 天清理。

- [x] 2.3 验证证据 ID 或摘要改变时幂等冲突，以及后台还原前后两次取证独立保存。

## 3. 前端应用设置与本地分析面板精简

- [x] 3.1 删除 `frontend/src/components/AnalysisAdminPanel.vue` 与 `AnalysisAdminPanel.test.ts`，在 `AppSettingsView.vue` 中移除该组件；更新 `QueryTokenPanel.vue` 说明文案明确统一应用 Agent Token 同时支持 MCP 只读查询与 AI分析，说明开启分析后已有 Token 也可提交报告，并更新 `AppSettingsView.test.ts` 与相关查询 Token 测试后运行 `npm --prefix frontend test` 验证通过。
- [x] 3.2 重构 `frontend/src/types/analysis.ts`、`frontend/src/api/analysisApi.ts`、`frontend/src/components/CrashAnalysisPanel.vue` 与 `frontend/src/views/CrashEventDetailView.vue`：移除创建分析任务按钮、任务状态机、5 秒轮询、管理员停止确认表单与旧任务/Run API；改为直接展示一键可复制的本地分析与修复指令（附带完整详情页链接，标签与标题统一为「AI分析」）以及单事件分页历史报告列表（仅接受 `schemaVersion=5`，区分 `contentExpired`），同步更新 `CrashAnalysisPanel.test.ts`、`analysisAccess.test.ts`、`CrashEventDetailView.test.ts`、`CrashEventDetailAuth.test.ts` 并运行 `npm --prefix frontend test && npm --prefix frontend run build` 验证通过。

- [x] 3.3 删除旧版本展示分支，验证正常与过期旧报告均被拒绝。

## 4. Skill、Python 工具与打包脚本精简

- [x] 4.1 重构 `agent-skills/apm-crash-analyze/worker`（版本 `0.6.0`）：更新 `config.py`（`platformUrl`、`agentToken` 及成对环境变量 `APM_ANALYSIS_URL` / `APM_AGENT_TOKEN`，校验 `apm_qt_`）、`platform.py`（`/api/analysis/v1/crashes/events/{eventId}/evidence` 与 `/reports`）、`analysis.py`（`schemaVersion=5`、`eventId`、`toolVersion=0.6.0`）、`state.py`（按 `url:eventId` 绑定并支持 `RESULT_PENDING` 原字节幂等重传）、`host.py` 与 `cli.py`（简化为 `doctor`、`fetch`、`submit`），删除 `lease.py` 及后台看护/租约/停止逻辑；同步更新 `worker/tests/` 全部测试用例并通过 `uv run --project agent-skills/apm-crash-analyze/worker pytest` 验证通过。
- [x] 4.2 更新 `agent-skills/apm-crash-analyze/SKILL.md`、`README.md`、`worker/README.md`、`agents/openai.yaml` 与 `scripts/package-agent-skill.py`（从 `RUNTIME_MODULES` 移除 `lease`、空配置模板改为 `platformUrl`/`agentToken`），运行 `python3 scripts/package-agent-skill.py` 与 `uv run --project agent-skills/apm-crash-analyze/worker pytest tests/test_skill_package.py` 验证打包产出完整且不含真实凭据。

- [x] 4.3 Skill 描述和 fetch 支持裸链接、自然语言分析及明确修复，保留事件 ID 输入。测试站点、路径、参数、片段、重定向、跨应用拒绝及无修复授权时只读。
- [x] 4.4 P1 为证据接口与 fetch 增加按需 section 读取，测试五类分区、脱敏、大小上限、缺失、权限及主证据和幂等键不变。

## 5. 跨端集成回归验证

- [x] 5.1 运行完整后端测试（`bash backend/gradlew -p backend test`）、前端测试与构建（`npm --prefix frontend test && npm --prefix frontend run build`）及 Python Worker 全量测试，验证 `/api/agent/v1/**` 只读查询、统一 Token 鉴权、无任务证据拉取、幂等报告回传与网页展示均无回归。

- [x] 5.2 通过已安装 Skill 验收从浏览器复制完整地址到 Codex，仅粘贴链接完成只读分析、回传及网页历史查看。另验明确修复、重复提交不重复入库、新版报告可见和过期状态，记录未验证边界。

## 6. 先分析后修复挂接记录（B1）与 AI分析界面优化

- [x] 6.1 新增 Flyway 迁移 `backend/src/main/resources/db/migration/V29__analysis_report_repairs.sql`（创建 `crash_analysis_report_repair` 表及按报告查询与 30 天过期清理索引，不修改已执行的 `V28`），在后端新增 `AnalysisRepairResult`、`AnalysisRepairView`、`POST /api/analysis/v1/crashes/events/{eventId}/reports/{reportId}/repairs`、`AnalysisReportView.repairs` 批量查询归组及 `AnalysisMaintenance` 修复正文 30 天清理；补充 `AnalysisMigrationPostgresTests` 与 `AnalysisReportPostgresTests` 覆盖追加修复、幂等重传与冲突、跨应用/过期/超 20 条上限/非法状态拒绝及正文过期清理。
- [x] 6.2 在 `agent-skills/apm-crash-analyze/worker` 新增 `submit-repair <eventId> [--result ...] [--report ...] [--host ...]` 命令与 `REPAIR_PENDING` 断网原字节重传状态，复用路径白名单、脱敏与 `HOST_REPORTED` 校验；更新 `SKILL.md`、`README.md`、`worker/README.md` 与 `agents/openai.yaml`（移除对 Codex 的限定，明确先分析后修复使用 `submit-repair` 挂接原报告），并补充 `worker/tests/` 单元测试与打包测试。
- [x] 6.3 优化 `frontend/src/components/CrashAnalysisPanel.vue`（结构化报告卡片、源码行号与去缩进、双栏建议风险网格、通用 AI Agent 文案），在 `types/analysis.ts`、`analysisApi.ts` 和 `CrashAnalysisPanel.vue` 中接入 `repairs` 合并展示（卡头状态取最新修复/验证、详情区展示最新修复及折叠历史尝试、区分过期状态），补充 `CrashAnalysisPanel.test.ts` 与 `analysisAccess.test.ts` 并通过 `npm run typecheck`、`npm test`、`npm run build`。
- [x] 6.4 执行后端定向及回归测试、Python Worker 全量测试、前端测试构建与本地 Docker Compose 构建部署验证，核对 V29 迁移生效、服务健康与页面效果。

## Workflow follow-up

- 待方案评审通过后，显式进入 OpenSpec apply 流程逐项实施上述任务。
- 实施与验证完成后执行 OpenSpec archive，由归档生命周期自动调用 `$knowledge-sync` 同步知识库与 `docs/api/analysis-api.md`、`docs/api/query-token-api.md` 等配套文档。

## 本次验收边界

- 后端完整测试执行 614 项，跳过 53 项，首次失败 4 项。旧 Worker 路径的框架测试已切换至报告分页接口，随后 32 项专项测试全部通过。其余三个失败断言在未修改的 HEAD 副本中均已复现，分别涉及 AuthenticationHttpPostgresTests 的泄漏次数、ClickHouseMemoryLeakAggregationTests 的聚合结果和 MemoryPeakHttpIntegrationTests 的问题数量。本次未更改内存模块。
- 前端 463 项通过，1 项跳过，类型检查及生产构建通过。Python 105 项通过，包含 6 项打包测试。
- 真实 Chromium 在 1440×900 和 1280×840 下访问隔离服务，验证两个复制按钮、去除查询串与片段、历史报告及过期提示，无页面横向溢出。后端使用隔离 PostgreSQL 和内存事件存储，未在业务库升级。约一万条合成历史数据上的分页和清理查询分别命中两个新索引。
- ZIP 安装到仓库外含中文和空格的目录。将浏览器取得的完整链接直接传给安装包入口，包含 repair=1 查询参数时仍只读，回传前后 Java 样本及暂存区摘要一致。另用明确修复模式在临时 Git 样本复现异常、修改并运行成功，保留预先存在的改动，网页显示两次报告和不同的引用核对结果。原文重传返回同一报告且记录数不变。此次网页样本使用调整前的迁移版本。
- 5.2 已在本机 Docker 示例应用完成。独立 Codex CLI 会话关闭记忆读取，仅输入 Chromium 详情页完整链接，自动读取已安装 Skill，执行 doctor、无修复授权的 fetch、源码核对与 submit。数据库与网页历史由 1 份增至 2 份，回执、数据库及网页最新报告标识一致，Chromium 确认摘要可见。新版报告为版本 5，修复状态 NOT_REQUESTED。会话前后 Git 已跟踪内容差异、未跟踪非忽略文件及暂存区摘要一致。该样本为受控 JVM fatal 崩溃，仅证明本次宿主自动匹配及回传流程。
