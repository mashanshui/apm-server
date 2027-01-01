# 单事件分析 API

当前实现免预建任务的单事件 JVM fatal Crash 本地分析与先分析后修复挂接闭环：本地工具持有应用 Agent Token（`apm_qt_`）按 `eventId` 直连读取脱敏证据（`schemaVersion=3`）与按需诊断分区，并在本地完成分析或明确授权修复后幂等提交主分析报告（`schemaVersion=5`）或向既有未过期主报告追加修复记录。

默认 `apm.agent.analysis.enabled=false`，关闭时 `/api/analysis/v1/**` 统一返回 `503 ANALYSIS_DISABLED`，不影响 `/api/agent/v1/**` 只读查询。网页历史读取使用既有 Session 和应用成员授权，不接受 App Key 或 Agent Token 替代登录。历史旧协议（任务/Run/租约/独立 `apm_aw_` Worker 凭据与报告版本 4）已随 Flyway V28 移除。

## 身份、安全链与请求限制

- `/api/analysis/v1/**` 由独立无状态安全链（`AnalysisSecurityConfig`，`@Order(0)`）保护，仅接受单个 `Authorization: Bearer apm_qt_...` 请求头。
- 复用[应用 Agent Token](query-token-api.md)，服务端仅从 Token 推导唯一 `appId`，不接受查询参数或请求体覆盖应用身份；同时携带 `Cookie` 或 `X-App-Key` 时直接拒绝。
- 缺失、未知、撤销或到期 Token 返回 `401 QUERY_TOKEN_INVALID`；凭据存储不可用返回 `503 QUERY_AUTH_UNAVAILABLE`。
- JSON 请求体在反序列化前硬限 2 MiB（覆盖 chunked 与伪造 `Content-Length`），超限返回 `413 ANALYSIS_REQUEST_TOO_LARGE`。
- 所有 `/api/analysis/v1/**` 与网页报告列表响应均返回 `Cache-Control: no-store`。

## 直连获取单事件证据与按需诊断

`GET /api/analysis/v1/crashes/events/{eventId}/evidence`（可选单值查询参数 `section=logcat|threads|memory|fd|process`；不允许重复参数或其他参数，否则返回 `400 INVALID_PARAMETER`）：

- 仅读取当前 Token 归属应用的单个 JVM fatal Crash 当前已发布状态，不创建任务，不在请求内调用 Retrace，无数据库写操作。
- 跨应用或不存在的 `eventId` 统一返回 `404 EVENT_NOT_FOUND`；Native Crash、非 fatal 或无主栈事件返回 `400 UNSUPPORTED_ANALYSIS_EVENT`。
- 响应体为 UTF-8 原始 JSON 字节，响应头附带 `X-Analysis-Evidence-Sha256`（对响应原字节计算的 64 位小写十六进制 SHA-256）。
- 正文原始 UTF-8 与 PostgreSQL JSONB 投影均限制不超过 `apm.agent.analysis.max-evidence-bytes`（默认 1 MiB，合法范围 1～1048576），超限返回 `422 EVIDENCE_TOO_LARGE`，不截断发布。

### 主证据（无 `section` 参数）

返回 `schemaVersion=3` 脱敏证据 JSON：包含本次新生成的 `evidenceId`、事件必要事实（`appId`、`eventId`、`crashKind`、`fatal`、`groupingKind`、`buildId` 等）、持久化状态与实际 mapping 元数据（ID/revision/SHA-256/处理时间），以及单个 `fragments` 项（`id=kind=crash-stack`，`format=raw_chain|retrace_text`）。`pending`、`failed`、`symbolicated` 均允许拉取，原始链与固定还原文本显式区分，不要求构建源码登记或 mapping。排除 `sessionId`、`processId`、设备唯一 ID 等字段，并对明确凭据、邮箱等执行模式脱敏。

### 按需诊断分区（携带 `section` 参数）

按需返回同应用同事件的单个脱敏诊断分区，结构为 `{"appId":"...","eventId":"...","section":"...","content":...}`。事件未采集或该分区为空时返回 `404 SECTION_UNAVAILABLE`。工具仅在已有分析上下文中按需读取，不替换主证据，不改变主报告幂等键。

## 幂等提交主分析报告

`POST /api/analysis/v1/crashes/events/{eventId}/reports`（不接受任何查询参数）：

```json
{
  "idempotencyKey": "11111111-1111-4111-8111-111111111111",
  "evidenceId": "22222222-2222-4222-8222-222222222222",
  "evidenceSha256": "<64位小写十六进制>",
  "resultJson": "<紧凑 UTF-8 JSON 字符串>",
  "resultSha256": "<resultJson 的 64位小写十六进制 SHA-256>"
}
```

- 拒绝信封额外字段；校验 `resultJson` UTF-8 长度与 JSONB 投影均不超过 1 MiB（超限 `422 RESULT_TOO_LARGE`）、不含 `\u0000`、摘要与 `resultSha256` 一致。
- 幂等键按 `(app_id, idempotency_key)` 唯一：重复提交时若 `eventId`、`resultSha256`、`evidenceId` 和 `evidenceSha256` 完全一致，返回原已确认报告元数据（HTTP 200）；任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`。
- 允许拉取 `pending` 证据后后台完成还原：本次分析仍可凭原 `evidenceId`/`evidenceSha256` 提交，后续新发起的分析可获取新的已还原证据并保存为独立报告。
- 报告表不保存完整证据快照，只保存 `evidenceId`/`evidenceSha256`、`tokenId`、摘要哈希与报告正文。

`resultJson` 严格反序列化为 `schemaVersion=5` 报告对象（拒绝未知字段与尾随内容）：

| 字段 | 约束 |
|---|---|
| `schemaVersion` / `eventId` / `evidenceId` | 固定版本 `5`，`eventId` 与路径一致，`evidenceId` 与信封一致；不含 `runId` |
| `conclusion` / `summary` | `ROOT_CAUSE_CANDIDATE` 或 `INSUFFICIENT_EVIDENCE`；摘要 1～4000 字符 |
| `candidates` | 最多 5 个，含 `title`/`reason`/`evidenceRefs`（固定限定 `["crash-stack"]`）；根因候选结论至少 1 项 |
| `sourceRefs` | 最多 20 个，含 `path`/`startLine`/`endLine`/`snippet`/`snippetSha256`/`metadataSource`/`currentCheck`；安全相对路径（禁止绝对路径、穿越、`.git`/工具目录/凭据名及二进制后缀）、1 起始、最多 200 行、片段 UTF-8 最多 8192 字节且与 `snippetSha256` 一致；`metadataSource=HOST_REPORTED`，`currentCheck=CURRENT_MATCH\|CURRENT_DIFFERENT\|UNAVAILABLE` |
| `unknowns` / `risks` / `fixSuggestions` / `validationSuggestions` | 各最多 20 条、每条 1～1000 字符；证据不足结论要求 `unknowns` 非空 |
| `execution` | `mode=HOST_AGENT`、`toolVersion=0.6.0`、`metadataSource=HOST_REPORTED\|UNKNOWN`；`host`/`hostVersion` 最多 100 字符（`UNKNOWN` 时必须全为 `null`），`providerId`/`modelId` 为 `null` |
| `usage` | `inputTokens`/`outputTokens`/`cacheReadTokens`/`cacheWriteTokens`/`cost` 均为 `null` |
| `repair` | `status=NOT_REQUESTED\|NOT_APPLICABLE\|APPLIED\|PARTIAL\|CONFLICT\|FAILED`，`metadataSource=HOST_REPORTED`，`files` 最多 20 条（安全相对 `path`、去重、`summary`），`reason` 最多 2000 字符 |
| `verification` | `status=PASSED\|FAILED\|NOT_RUN`，`metadataSource=HOST_REPORTED`，`commands` 最多 10 条（`command`/`exitCode`/`summary`），`reason` 最多 2000 字符 |

语义一致性：`NOT_REQUESTED`/`NOT_APPLICABLE` 要求 `files` 为空，`APPLIED`/`PARTIAL` 要求 `files` 非空；`NOT_RUN` 要求 `commands` 为空且 `reason` 非空，`PASSED` 要求命令非空且退出码全为 `0`，`FAILED` 要求至少一条非零退出码。源码引用、修改与验证均属宿主自报，报告保存成功不证明修复已生效或历史 APK 与当前工作区一致。

## 向原报告幂等追加修复记录

`POST /api/analysis/v1/crashes/events/{eventId}/reports/{reportId}/repairs`（不接受任何查询参数），用于「先只读分析、后明确授权修复」两步流程，保持原主报告正文与摘要哈希不可变：

```json
{
  "idempotencyKey": "33333333-3333-4333-8333-333333333333",
  "resultJson": "<紧凑 UTF-8 JSON 字符串>",
  "resultSha256": "<resultJson 的 64位小写十六进制 SHA-256>"
}
```

- 拒绝信封额外字段；单条追加修复正文（UTF-8 与 JSONB 投影）上限为 256 KiB（超限 `422 RESULT_TOO_LARGE`）。
- `resultJson` 反序列化为 `AnalysisRepairResult`（`schemaVersion=5`、`reportId`、`eventId`、`summary`、`execution`、`repair`、`verification`，拒绝未知字段），校验 `reportId`/`eventId` 与路径一致、`execution.toolVersion=0.6.0`，拒绝 `repair.status=NOT_REQUESTED`，并复用修改路径白名单与修改/验证一致性校验。
- 服务端对本应用同事件目标主报告加行锁核验：跨应用或不存在返回 `404 REPORT_NOT_FOUND`；主报告已过期返回 `409 ANALYSIS_REPORT_EXPIRED`；单份主报告最多挂接 20 条修复记录，超限返回 `409 ANALYSIS_REPAIR_LIMIT_REACHED`。
- 按 `(app_id, idempotency_key)` 幂等：重传时 `reportId`、`eventId` 与 `resultSha256` 均一致返回原修复记录（HTTP 200），任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`。

## 网页只读查询与 30 天内容保留

`GET /api/v1/apps/{appId}/crashes/events/{eventId}/analysis-reports?page=0&size=20`：

- 要求网页 Session 且属于目标应用成员（`OWNER`/`ADMIN`/`DEVELOPER`/`VIEWER` 均可读）；无成员返回 `404 APP_NOT_FOUND`。
- `page` 范围 0～1000、`size` 范围 1～100，超界返回 `400 INVALID_PARAMETER`。
- 数据库侧按 `created_at DESC, report_id DESC` 分页返回主报告数组，并通过一次批量 `IN` 查询按 `created_at DESC, repair_id DESC` 装配每份主报告的 `repairs` 数组（无追加修复时为空数组 `[]`）。
- 主报告字段：`reportId`、`appId`、`eventId`、`tokenName`（来源 Token 撤销不影响查看，删除后为 `null`）、`createdAt`、`schemaVersion`（固定 `5`）、`evidenceId`、`evidenceSha256`、`resultSha256`、`conclusion`、`repairStatus`、`verificationStatus`、`contentExpired`、`result`（过期为 `null`）、`repairs`。
- 挂接修复记录字段：`repairId`、`reportId`、`appId`、`eventId`、`tokenName`、`createdAt`、`schemaVersion`（固定 `5`）、`resultSha256`、`repairStatus`、`verificationStatus`、`contentExpired`、`result`（过期为 `null`）。
- 主报告与挂接修复记录均在 30 天后自动隐藏正文并由后台任务（`AnalysisMaintenance`，单批各最多 100 条、`FOR UPDATE SKIP LOCKED`）置空 `result`/`result_text` 并置 `content_expired=true`，保留元数据与摘要供幂等对账和网页过期展示。功能关闭后清理任务继续执行。

## 网页端下载 Crash 分析 Skill 安装包

`GET /api/v1/agent-skills/apm-crash-analyze/download`（可选单值查询参数 `platformUrl`；不接受未知参数或重复 `platformUrl`，否则返回 `400 INVALID_PARAMETER`）：

- 要求已登录网页 Session（未登录返回 `401 AUTH_REQUIRED`），不受 `apm.agent.analysis.enabled` 关闭拦截，便于提前准备本地宿主环境。
- 基于后端构建期内置的 `apm-crash-analyze` 模板 ZIP（由共享脚本打包、不含开发机私有凭据）在内存中重写 `apm-crash-analyze/config.local.json`，自动预填当前访问站点的 `platformUrl` 并固定将 `agentToken` 留空，同时保留该文件的 POSIX `0600` 权限与其余公开文件字节。
- `platformUrl` 省略时由服务端按请求外部来源推导默认地址；显式传入时按与 Python 客户端一致的规则校验格式（HTTP/HTTPS、长度 ≤ 2048、无控制字符/空白/反斜杠、无用户信息 `@`、端口 `1～65535`、无查询串与片段、合法路径前缀），并强制校验协议、主机和有效端口（显式默认端口与省略端口等价）与当前访问站点一致，不一致或格式非法返回 `400 INVALID_PLATFORM_URL`（服务端拒绝日志不输出原始 URL）。
- 响应返回 `Content-Type: application/zip`、`Content-Disposition: attachment; filename="apm-crash-analyze-<版本>.zip"`、`Cache-Control: no-store` 与 `X-Content-Type-Options: nosniff`。Nginx 访问日志对该路径仅记录请求方法与路径，避免误传查询参数进入访问日志。

## 错误码速查

| 错误码 | HTTP | 说明 |
|---|---|---|
| `ANALYSIS_DISABLED` | 503 | 本地分析功能未开启（`apm.agent.analysis.enabled=false`） |
| `QUERY_TOKEN_INVALID` | 401 | 缺失、格式非法、未知、撤销或到期 Token，或混用 Cookie/`X-App-Key` |
| `QUERY_AUTH_UNAVAILABLE` | 503 | 凭据存储暂不可用（可重试） |
| `ANALYSIS_REQUEST_TOO_LARGE` | 413 | 请求体超过 2 MiB |
| `EVENT_NOT_FOUND` / `REPORT_NOT_FOUND` | 404 | 目标事件或主报告不存在，或不属于当前 Token 对应应用 |
| `SECTION_UNAVAILABLE` | 404 | 请求的诊断分区未采集或为空 |
| `UNSUPPORTED_ANALYSIS_EVENT` | 400 | 事件不是 JVM fatal Crash 或缺少主栈 |
| `INVALID_PARAMETER` | 400 | 分页越界、未知诊断分区、提交接口传入多余查询参数，或 Skill 下载接口传入未知/重复查询参数 |
| `INVALID_PLATFORM_URL` | 400 | Skill 下载接口的 `platformUrl` 格式非法，或协议、主机、端口与当前访问站点不一致 |
| `INVALID_ANALYSIS_RESULT` | 400 | 报告/修复 JSON 语法、字段、编码、摘要或归属校验失败 |
| `EVIDENCE_TOO_LARGE` / `RESULT_TOO_LARGE` / `INVALID_ANALYSIS_CONTENT` | 422 | 证据/诊断超过上限、主报告超过 1 MiB、追加修复超过 256 KiB 或包含数据库不支持字符 |
| `ANALYSIS_IDEMPOTENCY_CONFLICT` | 409 | 相同 `idempotencyKey` 关联的事件、报告、证据或结果摘要不一致 |
| `ANALYSIS_REFERENCE_INVALID` / `ANALYSIS_CONFIG_MISMATCH` | 409 | 证据片段引用、源码路径/行范围、修改/验证一致性、追加修复 `NOT_REQUESTED` 或执行配置校验失败 |
| `ANALYSIS_REPORT_EXPIRED` / `ANALYSIS_REPAIR_LIMIT_REACHED` | 409 | 目标主报告已过期，或单份报告挂接修复记录已达 20 条上限 |

## 数据库迁移与升级边界

- Flyway `V28__simplify_local_crash_analysis.sql` 锁表并新建 `crash_analysis_report` 表（仅接受 `schema_version=5`）及事件分页、过期清理索引，随后删除旧 `crash_analysis_run`、`crash_analysis_task` 与 `analysis_worker_credential` 三张表（含全部旧报告与过期记录），不导入旧数据，保留应用与 `app_query_token`。
- Flyway `V29__analysis_report_repairs.sql` 新建 `crash_analysis_report_repair` 子表及按报告查询、过期清理索引（单条正文上限 256 KiB）。
- 升级前须备份并停止旧写入；旧二进制与旧 Skill（0.5.0）不能接入迁移后的数据库或接口。跨端实现与验收记录见[后端分析专题](../../backend/docs/knowledge-base/local-analysis.md)、[前端分析页面](../../frontend/docs/knowledge-base/local-analysis.md)与[验收索引](../validation/analysis/README.md)。

框架正文、参数绑定、缺失项及字段校验失败以[框架请求错误](request-errors.md)为准；安全过滤链与领域专项错误保留原语义。
