# Proposal

## Why

当前单事件本地 Crash 分析沿袭了早期独立容器 Worker 架构，开发者必须先在网页端点击“创建分析任务”并复制任务 UUID，再在本地经历领取、90 秒租约、20 秒后台心跳和 10 分钟期限流程；分析完成后还因本地 Python 无法证实宿主 IDE/Agent 已退出而落入 `hostStopState=UNKNOWN` 门禁，需要管理员手动核验停止后才能继续分析下一个事件。同时，应用设置页并存两套面向 Agent 的 Bearer 凭据（`apm_qt_` 查询 Token 与 `apm_aw_` Worker 凭据），增加了配置与维护成本。在宿主 Agent 直接读取与编辑当前工作区的模式下，应去掉预建任务、租约看护、人工停止门禁与重复凭据，简化为凭 `eventId` 直连拉取证据并回传报告的最小闭环。

## What Changes

- JVM fatal 详情页入口统一命名为「AI分析」。安装并配置 Skill 后，用户可直接将详情页链接发给任意已配置该 Skill 的 AI Agent（不限于 Codex），默认只分析并回传报告，明确要求修复才修改当前项目。保留直接输入事件 ID 的方式。
- P1 按需读取同一事件的脱敏日志、线程、内存、FD 和进程信息。默认只获取堆栈证据，报告表只保存证据标识和摘要，不重复存储完整诊断材料。
- **BREAKING**：升级直接删除旧任务及其全部报告，新报告表从空表开始，取消旧任务调度协议。

- **BREAKING**：移除网页预建分析任务、Run 分配、租约续期、后台看护心跳、取消/重检/重试与管理员手动停止确认机制，删除 `crash_analysis_task` 与 `crash_analysis_run` 数据表及对应后端、前端与 Python 实现。
- **BREAKING**：将本地分析凭据与应用查询 Token 合并为唯一应用 Agent Token（`apm_qt_`）；删除独立 Worker 凭据（`apm_aw_`、`analysis_worker_credential` 表、`/api/v1/apps/{appId}/analysis-workers` 接口与前端 `AnalysisAdminPanel`）。
- 新增免预建任务的单事件本地分析闭环（仅限 JVM fatal Crash）：
  - 新增 `/api/analysis/v1/crashes/events/{eventId}/evidence`（`GET`），使用应用 Agent Token 实时读取并脱敏单事件已发布堆栈证据（`schemaVersion=3`），服务端推导所属 `appId`，不创建任务或租约。
  - 新增 `/api/analysis/v1/crashes/events/{eventId}/reports`（`POST`），使用稳定 `idempotencyKey` 幂等持久化宿主提交的结构化报告（`schemaVersion=5`），独立保存当次分析所用证据摘要与报告内容，并保留 30 天内容自动清理。
  - 新增 `/api/analysis/v1/crashes/events/{eventId}/reports/{reportId}/repairs`（`POST`），支持在「先分析、后修复」两步流程中向既有未过期分析报告幂等追加本地修改与验证记录（原分析报告不可变，单份报告最多挂接 20 条，同样保留 30 天正文自动清理）；网页端将主报告与其挂接修复记录合并在同一张报告卡片内展示，保持「先分析后修复 = 1 份报告」。
  - 新增网页只读列表接口 `GET /api/v1/apps/{appId}/crashes/events/{eventId}/analysis-reports`，应用成员可直接按事件分页查看历史分析报告及其挂接修复记录。
  - 应用 Token 创建入口在 `apm.agent.query.enabled` 或 `apm.agent.analysis.enabled` 任一开启时放行；`/api/agent/v1/**` 仍保持严格 `GET` 只读，`/api/analysis/v1/**` 由 `apm.agent.analysis.enabled` 独立控制。
- **BREAKING**：重构事件详情页「本地分析」面板（`CrashAnalysisPanel.vue`），移除“创建分析任务”按钮、任务列表、5 秒轮询与管理员停止核验表单；改为直接展示一键可复制的本地分析/修复指令（附带完整 Crash 详情页链接）及该事件的分页历史报告。
- **BREAKING**：精简 `apm-crash-analyze` Skill 与随附 Python 工具（`0.6.0`）：
  - 本地配置字段改为 `platformUrl` 与 `agentToken`（环境变量成对覆盖为 `APM_ANALYSIS_URL` / `APM_AGENT_TOKEN`，校验 `apm_qt_` 格式）。
  - CLI 简化为 `doctor`、`fetch <详情页URL或eventId> [--project ...] [--repair]`、`submit <eventId> [--result ...] [--host ...]`、`submit-repair <eventId> [--result ...] [--report ...] [--host ...]`，移除 `prepare`/`status`/`stop`、后台看护进程及 `lease` 模块；保留本地结果暂存与网络失败按原幂等键重试。
  - 报告结构升级为 `schemaVersion=5`，移除 `runId`，绑定 `eventId`、`evidenceId`、`evidenceSha256`、`idempotencyKey`，保留 `sourceRefs` 提交时核对及 `repair`/`verification` 的 `HOST_REPORTED` 语义。

## Capabilities

### New Capabilities

（无新增独立能力，直接演进既有规范）

### Modified Capabilities

- `current-code-crash-fix`: 将单事件当前代码崩溃分析与修复由“预建任务 + Worker 租约 + 人工停止门禁”简化为“凭 `eventId` 直连拉取证据 + 幂等回传报告”，切换为统一应用 Agent Token，移除任务状态机、租约、后台看护与停止确认要求。
- `application-query-tokens`: 将应用级 `apm_qt_` Token 升级为同时服务 `/api/agent/v1/**` 只读查询与 `/api/analysis/v1/**` 本地崩溃分析的统一应用 Agent Token，明确两个功能开关、路径级读写边界与原有隔离约束。

## Impact

- **数据库迁移**：新增 Flyway 迁移 `V28__simplify_local_crash_analysis.sql`（创建 `crash_analysis_report` 表并删除旧表）与 `V29__analysis_report_repairs.sql`（创建 `crash_analysis_report_repair` 子表，不修改已执行的 `V28`）。
- **后端工程（`backend/`）**：重构 `agent` 域为证据读取、报告提交/查询、分析安全链与内容到期维护（依赖 `identity.api.QueryTokenAuthentication`）；更新 `identity` 域的 `QueryTokenController` 开关判断与相关测试。
- **前端工程（`frontend/`）**：移除 `AnalysisAdminPanel.vue` 及其 API/测试；更新 `AppSettingsView.vue`、`QueryTokenPanel.vue`、`CrashAnalysisPanel.vue`、`CrashEventDetailView.vue`、`analysisApi.ts`、`types/analysis.ts` 及对应单元测试。
- **Skill 与打包脚本**：更新 `agent-skills/apm-crash-analyze`（含 `SKILL.md`、`README.md`、`agents/openai.yaml`、`worker/` 源码与 pytest 用例）及 `scripts/package-agent-skill.py`。
- **MCP Server（`mcp-server/`）**：`/api/agent/v1/**` 路径、鉴权与 19 个只读工具不受影响。
