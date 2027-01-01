# Design

## Context

动机与破坏性变更范围见 [proposal.md](proposal.md)，外部行为契约见两份规范增量（[current-code-crash-fix](specs/current-code-crash-fix/spec.md)、[application-query-tokens](specs/application-query-tokens/spec.md)）。

当前代码基线核对结论：

- 后端 `agent` 模块（`com.shanshui.apmserver.agent.internal`）包含 11 个类，维护 `crash_analysis_task`、`crash_analysis_run`、`analysis_worker_credential` 三张表（V6–V15 迁移）以及独立的 `/api/worker/v1/**` 安全链。
- `ArchitectureBaselineTests` 已允许 `agent` 依赖 `identity`、`crash`、`symbol`、`telemetry`、`platform` 的公开 `api`；`identity.api.QueryTokenAuthentication` 已提供无状态校验 `apm_qt_` Token 并返回 `AuthenticatedQueryToken(tokenId, appId, scope)` 的公开接口。
- `/api/agent/v1/**` 由 `SecurityConfig`（`@Order(1)`）和 `QueryTokenFilter` 保护，受 `apm.agent.query.enabled` 控制且严格拦截非 `GET` 请求；`mcp-server` 仅访问该路径。
- 前端在 `AppSettingsView.vue` 同时挂载 `AnalysisAdminPanel.vue`（管理 `apm_aw_`）与 `QueryTokenPanel.vue`（管理 `apm_qt_`）；在 `CrashEventDetailView.vue` 的「本地分析」分页挂载 `CrashAnalysisPanel.vue`。
- `agent-skills/apm-crash-analyze`（`.agents/skills/apm-crash-analyze` 与 `agent-worker` 均指向该目录）内置 Python 3.12 运行时（`0.5.0`），目前依赖 `prepare`/`submit`/`status`/`stop`、后台 `guardian` 看护进程和 `lease.py`。

项目处于初次开发阶段，按仓库协作规则不保留旧任务/Run 协议兼容，直接切换为精简模型。

## Goals / Non-Goals

**Goals:**

- 取消网页预建分析任务、Run 分配、租约、后台看护心跳和管理员停止确认，让开发者发送详情页链接或提供 `eventId` 即可直接拉取证据、在本地工作区分析/修复并将报告回传到网页沉淀。
- 合并双套凭据为唯一应用 Agent Token（`apm_qt_`），同时保持 `/api/agent/v1/**` 只读查询与 MCP 行为零回归。
- 保持单事件脱敏证据、提交时源码位置核对、`HOST_REPORTED` 边界语义、幂等提交、请求/正文字节上限、数据库侧分页及 30 天内容自动清理。

**Non-Goals:**

- 扩展到 Native Crash 或非 fatal Crash 的本地分析（仍限定 JVM fatal Crash）。
- 为 `app_query_token` 引入细粒度多 scope 勾选或复杂 RBAC 权限管理。
- 实现网页主动触发本地进程、云端执行器、自动 Git 提交/MR 或独立 CI 鉴证。

## Decisions

### 1. 统一应用 Agent Token 与双安全链隔离

- **决策**：复用 `identity` 域现有的 `app_query_token`（`apm_qt_`）及公开接口 `QueryTokenAuthentication`。保留 `SecurityConfig` 中 `/api/agent/v1/**`（`@Order(1)`）的严格 `GET` 只读安全链；在 `agent` 域新增 `AnalysisSecurityConfig`（`@Order(0)`）专门拦截 `/api/analysis/v1/**`，通过 `QueryTokenAuthentication` 校验 `Authorization: Bearer <apm_qt_...>`，检查 `apm.agent.analysis.enabled`（关闭时返回 `503 ANALYSIS_DISABLED`），并在反序列化 JSON 前强制 2 MiB 请求体上限（超限返回 `413 ANALYSIS_REQUEST_TOO_LARGE`）。
- **Token 创建入口调整**：`QueryTokenController.create` 改为当 `apm.agent.query.enabled || apm.agent.analysis.enabled` 任一开启时放行，避免仅开启本地分析时无法创建 Token；两项均关闭时返回 `503 AGENT_TOKEN_DISABLED`（或保留稳定 503 语义，列表与撤销仍可用）。
- **认证错误处理**：`AnalysisSecurityConfig` 捕获 `InvalidQueryTokenException` 返回 `401 QUERY_TOKEN_INVALID`，捕获 `QueryAuthenticationUnavailableException` 返回 `503 QUERY_AUTH_UNAVAILABLE`；同样拒绝 Cookie 与 `X-App-Key` 混用。
- **替代方案**：把 `/api/analysis/v1/**` 合并进 `QueryTokenFilter` 并放开 POST → 会削弱 `/api/agent/v1/**` 严格只读过滤器的简洁性，并使只读限流/开关与分析写入耦合。保留独立 `AnalysisSecurityConfig` 既满足 ArchUnit 模块边界，又能独立控制开关与 2 MiB 请求体保护。

### 2. 精简数据模型（Flyway `V28__simplify_local_crash_analysis.sql`）

- **决策**：新增 `V28__simplify_local_crash_analysis.sql`：
  1. 新建 `crash_analysis_report` 表，以单条报告为核心实体，字段精简为：
     - `report_id UUID PRIMARY KEY`
     - `app_id UUID NOT NULL REFERENCES apm_app(app_id) ON DELETE CASCADE`
     - `event_id VARCHAR(128) NOT NULL`
     - `fingerprint VARCHAR(256) NOT NULL`
     - `token_id UUID REFERENCES app_query_token(id) ON DELETE SET NULL`（记录来源 Token 便于审计，撤销不影响历史报告查看）
     - `idempotency_key UUID NOT NULL`（配合 `UNIQUE (app_id, idempotency_key)` 保障网络重试幂等）
     - `evidence_id UUID NOT NULL`
     - `evidence_sha256 VARCHAR(64) NOT NULL`
     - `conclusion VARCHAR(32) NOT NULL CHECK (conclusion IN ('ROOT_CAUSE_CANDIDATE', 'INSUFFICIENT_EVIDENCE'))`
     - `repair_status VARCHAR(24) NOT NULL`
     - `verification_status VARCHAR(16) NOT NULL`
     - `result JSONB`、`result_text TEXT`、`result_sha256 VARCHAR(64) NOT NULL`（1 MiB 大小与等价约束，过期清理时仅置空 `result` 与 `result_text`）
     - `content_expired BOOLEAN NOT NULL DEFAULT false`
     - `created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT clock_timestamp()`
  2. 建立两类查询/维护索引：
     - `crash_analysis_report_event_page_idx ON crash_analysis_report (app_id, event_id, created_at DESC, report_id DESC)`（支撑单事件分页查询，不把历史拉入内存）
     - `crash_analysis_report_expiry_idx ON crash_analysis_report (created_at, report_id) WHERE content_expired = false`（支撑 30 天分批清理）
  3. 新表仅接受 schema_version=5，不导入任何旧报告，直接删除 `crash_analysis_run`、`crash_analysis_task`、`analysis_worker_credential` 三张旧表（先解除 `crash_analysis_task.current_run_id` 外键，显式移除依赖）。
- **替代方案**：复用 `crash_analysis_task` / `crash_analysis_run` 并靠状态字段绕过 → 会残留大量无用的租约、代次、停止审计列和迁移检查，维护成本高。

### 3. 无任务直连 HTTP 契约

- **本地工具入口（`/api/analysis/v1/**`，Bearer `apm_qt_`）**：
  1. `GET /api/analysis/v1/crashes/events/{eventId}/evidence`
     - `appId` 仅从已认证 Token 推导；
     - 调用 `CrashQueries.analysisSnapshot(appId, eventId)` 读取单事件详情（不存在返回 `404`，非 JVM 或非 fatal 返回 `400 UNSUPPORTED_ANALYSIS_EVENT`）；
     - 复用 `AnalysisEvidence.create(...)` 生成脱敏 `schemaVersion=3` JSON（含新生成 `evidenceId`、单份 `crash-stack` 片段与实际 mapping 元数据）；检查 UTF-8 与 JSONB 投影均不超过 `maxEvidenceBytes`（默认 1 MiB，超限返回 `422 EVIDENCE_TOO_LARGE`）；
     - 返回 `application/json` 原字节正文，附响应头 `X-Analysis-Evidence-Sha256`（UTF-8 SHA-256）及 `Cache-Control: no-store`。全程无数据库写操作。
  2. `POST /api/analysis/v1/crashes/events/{eventId}/reports`
     - 请求体：`{ "idempotencyKey": "<UUID>", "evidenceId": "<UUID>", "evidenceSha256": "<64-hex>", "resultJson": "<紧凑 UTF-8 JSON 字符串>", "resultSha256": "<64-hex>" }`；
     - 校验 `resultJson` UTF-8 长度 <= 1 MiB、JSONB 投影 <= 1 MiB、`sha256(resultJson) == resultSha256`，严格反序列化为 `AnalysisResult`（`schemaVersion=5`，拒绝未知字段），校验 `result.eventId == path eventId`、`result.evidenceId == request.evidenceId` 及业务语义（候选/未知项、路径白名单、修改/验证一致性）；
     - 校验事件归属 `appId` 且为 JVM fatal Crash（获取当前 `fingerprint` 持久化）；
     - 在应用事务锁（或 `UNIQUE (app_id, idempotency_key)` 冲突处理）下执行幂等写入：若 `(app_id, idempotency_key)` 已存在，核对 `event_id`、`result_sha256`、`evidence_id` 和 `evidence_sha256` 完全一致则返回原报告元数据（200），不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`；否则插入并返回新建报告元数据（200，`Cache-Control: no-store`）。
- **网页只读入口（`/api/v1/apps/{appId}/...`，Session 登录态）**：
  - `GET /api/v1/apps/{appId}/crashes/events/{eventId}/analysis-reports?page=0&size=20`：调用 `AppAccessControl.requireView(appId, authentication)`，校验 `page ∈ [0, 1000]`、`size ∈ [1, 100]`，数据库侧按 `created_at DESC, report_id DESC` 分页返回 `AnalysisReportView` 列表（含元数据、`contentExpired`、`tokenName` 可选展示名及未过期时的 `result`）。
  - 删除原 `/analyses`（POST/GET）、`/analysis-tasks/**`、`/analysis-runs/**`、`/analysis-workers/**` 全部旧接口。

### 4. 报告结构升级为 `schemaVersion=5`

- **决策**：从 `AnalysisResult` 移除 `runId`，新增 `eventId`（长度 1–128），版本号固定为 `schemaVersion=5`，`execution.toolVersion` 更新为 `0.6.0`。保留：
  - `evidenceId`、`conclusion`、`summary`、`candidates`（片段引用限 `crash-stack`）
  - `sourceRefs`（宿主提供相对路径、行范围与片段，Python 脱敏并计算 `snippetSha256`，提交时核对当前文件并标记 `CURRENT_MATCH`/`CURRENT_DIFFERENT`/`UNAVAILABLE` 及 `metadataSource=HOST_REPORTED`）
  - `unknowns`、`risks`、`fixSuggestions`、`validationSuggestions`
  - `execution`（`mode=HOST_AGENT`、`toolVersion=0.6.0`、自报 `host`）、`usage`（全 `null`）
  - `repair` 与 `verification`（均为 `HOST_REPORTED`）
- **理由**：去掉 `runId` 彻底消除任务/Run 痕迹，增加 `eventId` 使报告自包含归属校验；写入和展示均只接受版本 5。

### 5. 精简 Skill 与 Python 工具（`0.6.0`）

- Skill 描述覆盖仅粘贴 Crash 详情页链接、自然语言分析及明确修复。Python 在 fetch 入口解析 `/apps/{appId}/crashes/events/{eventId}`，校验配置平台的协议、主机、有效端口和部署前缀，拒绝用户信息、路径穿越、编码分隔符及非事件路由。忽略查询串与片段，不将其写入日志、状态或授权依据。请求仅发往配置平台的固定 API，禁止跟随重定向。核对证据中的应用和事件与链接一致后才读取源码，后续 submit 使用解析出的事件 ID。单独发送链接默认只读分析并回传。
- P1 在证据 GET 上增加可选单值参数 `section=logcat|threads|memory|fd|process`，复用事件详情的读取及脱敏逻辑，按需返回单个分区，沿用事件归属、类型、功能开关和禁止缓存规则。无参数保持 v3。Python fetch 追加同名选项，仅在已有分析上下文中读取，不重新生成幂等键或替换主证据。每份最多 1 MiB，每次分析每类最多成功读取一次。缺失或超限记录局限，鉴权或归属失败停止。报告仅记录必要脱敏引用，不上传整份诊断。

- **配置**：`config.local.json` 固定两字段 `platformUrl` 和 `agentToken`（校验 `^apm_qt_[A-Za-z0-9_-]{43}$`），权限仍要求 `600`；成对环境变量为 `APM_ANALYSIS_URL` 和 `APM_AGENT_TOKEN`。
- **CLI 子命令**：
  - `doctor`：校验本地配置格式与权限，不访问网络。
  - `fetch <详情页URL或eventId> [--project <abs-path>] [--repair] [--state-dir <dir>]`：定位 Git 根，请求 `/evidence` 并核验 `X-Analysis-Evidence-Sha256` 和 `schemaVersion=3`，为本次分析生成新的 `idempotencyKey`，写入私有状态文件（按 `sha256(url + ":" + eventId)` 命名，保留文件锁防同事件并发写状态），返回 `eventId`、`evidence`、`projectRoot`、`sourceMode=HOST_DIRECT`、`repairAuthorized`。允许对同一 `eventId` 再次执行 `fetch` 开启新一轮分析（若存在未确认的 `RESULT_PENDING`，先提示或要求显式完成/覆盖，防止误丢待传报告；默认 `--force` 或先重试提交）。
  - `submit <eventId> [--result <file>] [--host <name>] [--state-dir <dir>]`：若处于 `RESULT_PENDING` 且未传 `--result`，直接复用原 `idempotencyKey` 与原 `resultJson` 幂等重传；否则核验报告、计算脱敏摘要与当前文件引用匹配，落盘 `RESULT_PENDING` 后 `POST /reports`，成功后标记 `DONE` 并清除正文缓存。
- **删除内容**：删除 `lease.py`、`host.py` 中的 `guardian` 后台进程、`active()` 心跳、`stop()`、`status`、`prepare`/`claim`；更新 `scripts/package-agent-skill.py` 的 `RUNTIME_MODULES`（去掉 `lease`）与空配置模板（`platformUrl` / `agentToken`）。

### 6. 前端界面精简

- **应用设置页（`AppSettingsView.vue`）**：移除 `AnalysisAdminPanel.vue` 引用及文件；更新 `QueryTokenPanel.vue` 标题与说明，明确应用 Agent Token 同时供 MCP 查询与本地崩溃分析使用，不再声称仅只读且无其他用途，但仍标明 MCP 入口为只读、完整值仅创建时展示。
- **事件详情页「本地分析」分页（`CrashAnalysisPanel.vue`）**：
  - 不再需要 `canCreate`、`canManage`、`userId` 等任务控制属性，仅接收 `appId` 和 `eventId`。
  - 详情页标签和标题统一显示「AI分析」，通过命名路由 crash-event-detail 和当前站点生成绝对链接，去除查询串和片段。顶部直接展示该事件的快捷自然语言指令（附带一键复制按钮）：
    - 仅分析：`分析这个崩溃 <完整详情页链接>`
    - 分析并修复：`分析并修复这个崩溃 <完整详情页链接>`
  - 下方直接按页展示历史分析报告列表（提供「刷新」「上一页」「下一页」），默认展开/列出报告详情（提交时间、来源 Token 名称、结论、摘要、本地修改、验证命令、根因候选、源码引用与核对状态、未知项/风险/建议）；彻底移除创建任务按钮、任务状态机、5 秒定时器轮询与管理员停止核验表单。

### 7. 后台内容维护精简

- `AnalysisMaintenance` 仅保留每批最多 100 条的 30 天报告正文过期清理（按 `crash_analysis_report_expiry_idx` 扫描 `content_expired=false AND created_at < clock_timestamp() - INTERVAL '30 days'`，在单条短事务中置 `content_expired=true, result=NULL, result_text=NULL`），并同步按 `crash_analysis_report_repair_expiry_idx` 分批清理超过 30 天的 `crash_analysis_report_repair` 正文，移除租约超时扫描和功能关闭取消任务逻辑。

### 8. 先分析后修复挂接模型（B1：主报告不可变 + 子表修复记录）

- **动机**：真实使用中常见「先只读分析 → 确认根因 → 再要求 Agent 修复」两步流程。若修复时再次新建平行报告，页面会出现两张几乎重复的卡片，且早先卡片永远停留在「未请求修复 · 尚未验证」。同时原分析报告已落库且包含 `result_sha256` 不可变校验，不宜原地篡改。
- **数据模型（Flyway `V29__analysis_report_repairs.sql`）**：
  - 不改已执行的 `V28`，新增 `V29__analysis_report_repairs.sql` 创建子表 `crash_analysis_report_repair`：
    - `repair_id UUID PRIMARY KEY`
    - `report_id UUID NOT NULL REFERENCES crash_analysis_report(report_id) ON DELETE CASCADE`
    - `app_id UUID NOT NULL REFERENCES apm_app(app_id) ON DELETE CASCADE`
    - `event_id VARCHAR(128) NOT NULL`
    - `token_id UUID REFERENCES app_query_token(id) ON DELETE SET NULL`
    - `idempotency_key UUID NOT NULL`（配合 `UNIQUE (app_id, idempotency_key)` 保证幂等重传）
    - `schema_version INTEGER NOT NULL CHECK (schema_version = 5)`
    - `repair_status VARCHAR(24) NOT NULL`、`verification_status VARCHAR(16) NOT NULL`
    - `result JSONB`、`result_text TEXT`、`result_sha256 VARCHAR(64) NOT NULL`（单条正文上限 256 KiB，过期清理时置空 `result` 与 `result_text`）
    - `content_expired BOOLEAN NOT NULL DEFAULT false`、`created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()`
  - 索引：
    - `crash_analysis_report_repair_report_idx ON crash_analysis_report_repair (report_id, created_at DESC, repair_id DESC)`
    - `crash_analysis_report_repair_expiry_idx ON crash_analysis_report_repair (created_at, repair_id) WHERE content_expired = false`
- **HTTP 契约扩展**：
  1. `POST /api/analysis/v1/crashes/events/{eventId}/reports/{reportId}/repairs`（沿用 `AnalysisSecurityConfig` Bearer `apm_qt_` 鉴权与 2 MiB 请求体上限）：
     - 请求体 `RepairSubmission`：`{ "idempotencyKey": "<UUID>", "resultJson": "<紧凑 UTF-8 JSON>", "resultSha256": "<64-hex>" }`，拒绝额外字段与查询参数。
     - `resultJson` 反序列化为 `AnalysisRepairResult`（`schemaVersion=5`、`reportId`、`eventId`、`summary`、`execution`、`repair`、`verification`，拒绝未知字段），校验 `result.reportId == path reportId`、`result.eventId == path eventId`、`sha256(resultJson) == resultSha256`、`repair.status != NOT_REQUESTED`、路径白名单及修改/验证事实一致性。
     - 核对目标 `report_id` 属于当前 `app_id` 与 `event_id`（不存在或跨应用返回 `404 REPORT_NOT_FOUND`）；主报告已过期返回 `409 ANALYSIS_REPORT_EXPIRED`；单份主报告挂接记录数达 20 条上限返回 `409 ANALYSIS_REPAIR_LIMIT_REACHED`。
     - 幂等写入：相同 `(app_id, idempotency_key)` 且 `report_id`、`event_id`、`result_sha256` 一致时返回原记录；任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`。
  2. `GET /api/v1/apps/{appId}/crashes/events/{eventId}/analysis-reports`：
     - `AnalysisReportView` 新增 `repairs: List<AnalysisRepairView>`（无追加修复时为空列表 `[]`）。后端先分页查询主报告，再按当前页 `report_id` 列表做一次批量 `IN` 查询并按 `created_at DESC, repair_id DESC` 归组，避免 N+1 查询。
     - 原一步到位 `POST /reports` 直接提交 `repair` / `verification` 完整保留。
- **Worker CLI 与 Skill 协作**：
  - `cli.py` / `host.py` 新增 `submit-repair <eventId> [--result <file>] [--report <reportId>] [--host <name>] [--state-dir <dir>]`：
    - 默认自动读取本事件私有状态文件（`EventState`）中最近成功提交的 `reportId`（也可通过 `--report` 显式指定有效 UUID）。
    - 在提交前独立保存 `repairPhase="REPAIR_PENDING"`、`repairReportId`、`repairIdempotencyKey`、`repairResultJson`、`repairResultSha256`；网络失败或响应丢失时无 `--result` 执行 `submit-repair <eventId>` 即可按原字节幂等重传，成功后清理正文缓存并置 `repairPhase="DONE"`。
    - `analysis.py` 对追加修复输入执行同样的严格模型校验、路径白名单检查、脱敏和 `HOST_REPORTED` 标记，拒绝 `NOT_REQUESTED`。
  - `SKILL.md` 与 `CrashAnalysisPanel.vue` 去除对 Codex 的限定，明确支持任意已配置 `apm-crash-analyze` 的 AI Agent；明确「先分析后修复」使用 `submit-repair` 追加至原报告而非新建平行报告。
- **前端展示（`CrashAnalysisPanel.vue`）**：
  - 仍只展示 1 张报告卡片；当 `item.repairs` 非空时，卡头的修复与验证状态徽章取最新一条追加修复记录的状态（并展示修复记录次数），不再停留在「未请求修复 · 尚未验证」。
  - 详情区的「本地修改」和「验证结果」默认呈现最新一条追加修复记录（含摘要、提交时间、宿主/Token、改动文件与验证命令退出码），若存在多条历史修复尝试则在下方提供折叠列表展开查看；已过期修复记录明示正文已过期。

## Risks / Trade-offs

- **单 Token 同时具备只读查询与报告提交能力** → 通过独立安全链（`/api/agent/v1/**` 仍强制 `GET` 只读）和独立功能开关（`apm.agent.analysis.enabled` 默认关闭）隔离风险；报告写入仅追加结构化分析记录，不修改应用配置、符号表或原始崩溃数据，且保留 `token_id` 审计、可随时撤销。
- **无网页预建任务与并发锁，多人同时分析同一事件可能提交多条报告** → 报告以 `report_id` 独立保存并按时间倒序展示，每条报告绑定各自拉取时的 `evidenceId`/`evidenceSha256`，天然支持同一事件多次分析对比（如符号还原前后、代码修改前后）。
- **无租约与后台看护，本地分析没有硬超时限制** → 本地宿主原本就不受 Python 强杀控制；移除假象门禁后，仍由服务端请求体 2 MiB、正文 1 MiB 上限与 30 天清理保障平台侧资源有界。
- **旧报告删除**：上线前备份并停止旧写入。V28 随旧表删除全部旧报告及过期记录，升级后仅展示新提交的版本 5 报告。

## Migration Plan

1. 后端新增 `V28__simplify_local_crash_analysis.sql` 与 `V29__analysis_report_repairs.sql`，同步替换 `agent` 域实现、`QueryTokenController` 开关逻辑与 PostgreSQL/ArchUnit 测试。
2. 前端删除 `AnalysisAdminPanel`，更新 `QueryTokenPanel`、`CrashAnalysisPanel`、`CrashEventDetailView`、`analysisApi`、`types/analysis.ts` 与前端单测。
3. 更新 `agent-skills/apm-crash-analyze` 源码、说明、测试及 `scripts/package-agent-skill.py`，重新导出自包含 Skill ZIP 验证安装与打包测试。
4. 后端、前端与本地 Skill 同步部署切换；旧 `config.local.json` 用户将 `workerCredential` 替换为应用 Agent Token（`agentToken`）即可使用。
