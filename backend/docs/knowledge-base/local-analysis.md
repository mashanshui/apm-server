# 单事件当前代码分析与本地修复

## 免任务直连取证与统一身份

`agent` 域提供单事件 JVM fatal Crash 证据读取、按需诊断分区、不可变主报告（v5）持久化、先分析后修复追加记录（B1 子表）、网页只读历史分页及 30 天双表分批正文清理。跨域仅通过 `identity`、`crash`、`symbol`、`telemetry`、`platform` 公开 API 访问，不访问内部实体。

本地分析复用 `identity` 域的统一应用 Agent Token（`apm_qt_`），由独立的无状态 `AnalysisSecurityConfig`（`@Order(0)`，匹配 `/api/analysis/v1/**`）校验 `Authorization: Bearer` 并推导唯一 `appId`：

- 受 `apm.agent.analysis.enabled`（默认 `false`）独立控制，关闭时返回 `503 ANALYSIS_DISABLED`，不影响 `/api/agent/v1/**` 只读查询；应用 Token 创建入口在 `apm.agent.query.enabled` 或 `apm.agent.analysis.enabled` 任一开启时放行。
- 拒绝混用 `Cookie` 与 `X-App-Key`，禁止通过查询参数或请求体覆盖 `appId`；请求体在反序列化前硬限 2 MiB（超限 `413 ANALYSIS_REQUEST_TOO_LARGE`）。
- 原网页预建任务、Run、90 秒租约、后台看护心跳、管理员停止确认门禁与独立 `apm_aw_` Worker 凭据已随 Flyway V28 移除。

`AnalysisReportService.evidence` 实时读取已发布的单事件详情（不调用 Retrace、不写数据库），仅支持 JVM fatal Crash（Native 或非 fatal 返回 `400 UNSUPPORTED_ANALYSIS_EVENT`，跨应用返回 `404 EVENT_NOT_FOUND`）：

- 主证据（无 `section` 参数）：生成 `schemaVersion=3` 脱敏 JSON，含新 `evidenceId`、持久化状态、实际 mapping 元数据与单份 `crash-stack` 片段（`raw_chain` 或固定 `retrace_text`）。`pending`/`failed`/`symbolicated` 均可拉取，不要求构建源码登记或 mapping；原始 UTF-8 与 JSONB 投影均不超过 `apm.agent.analysis.max-evidence-bytes`（默认 1 MiB），超限返回 `422 EVIDENCE_TOO_LARGE` 而不截断。
- 按需诊断分区（单值 `section=logcat|threads|memory|fd|process`）：对对应诊断对象递归脱敏后返回，缺失返回 `404 SECTION_UNAVAILABLE`，同样执行 1 MiB 大小限制；报告表不保存完整诊断材料。

## 不可变主报告与挂接修复记录

主报告写入（`POST /api/analysis/v1/crashes/events/{eventId}/reports`）仅接受 `schemaVersion=5`（`execution.toolVersion=0.6.0`），移除 `runId` 并绑定 `eventId`、`evidenceId`、`evidenceSha256`、`idempotencyKey`：

- 在 `crash_analysis_report` 表以 `(app_id, idempotency_key)` 唯一约束保障断网幂等重传：事件 ID、证据 ID、证据摘要和结果摘要完全一致时返回原报告元数据，任一不一致返回 `409 ANALYSIS_IDEMPOTENCY_CONFLICT`。
- 服务端校验 `resultJson` UTF-8/JSONB 均不超过 1 MiB、摘要匹配、源码引用相对路径白名单（排除绝对路径、穿越、`.git`/工具目录/凭据文件及二进制后缀）、片段行数与 `snippetSha256`，以及修改与验证状态一致性；允许拉取 `pending` 证据后后台完成还原再提交原分析，后续分析可独立保存新报告。

先分析后修复采用 **B1 主报告不可变 + 子表追加记录** 模型（Flyway `V29__analysis_report_repairs.sql` 新增 `crash_analysis_report_repair`）：

- `POST /api/analysis/v1/crashes/events/{eventId}/reports/{reportId}/repairs` 对本应用同事件主报告行加 `FOR UPDATE` 锁，校验未过期（否则 `409 ANALYSIS_REPORT_EXPIRED`）、挂接数量未达 20 条上限（否则 `409 ANALYSIS_REPAIR_LIMIT_REACHED`）、正文不超过 256 KiB 且 `repair.status != NOT_REQUESTED`，以 `(app_id, idempotency_key)` 幂等落库，原主报告正文与 `result_sha256` 保持不可变。
- 网页列表 `GET /api/v1/apps/{appId}/crashes/events/{eventId}/analysis-reports` 按 `crash_analysis_report_event_page_idx` 在数据库侧分页（`page ∈ [0, 1000]`、`size ∈ [1, 100]`），再通过一次批量 `IN` 查询按 `created_at DESC, repair_id DESC` 装配当前页全部挂接修复记录，避免 N+1 查询，并统一返回 `Cache-Control: no-store`。

## 宿主工具边界

任意已配置 `apm-crash-analyze`（0.6.0）的 AI Agent 宿主从当前目录或显式 `--project` 定位 Git 根，直接搜索/读取项目源码，仅在用户明确要求修复时编辑和测试。Python 工具支持直接解析同平台 Crash 详情页绝对链接（校验协议、主机、端口与路径前缀，忽略查询串与片段，禁止跟随重定向）或事件 ID，不遍历或复制源码，只负责 `doctor`/`fetch`/`submit`/`submit-repair`、提交时引用核对与 `RESULT_PENDING`/`REPAIR_PENDING` 断网原字节重传。

- 源码引用、修改与验证均标记 `HOST_REPORTED`；`CURRENT_MATCH`/`CURRENT_DIFFERENT`/`UNAVAILABLE` 仅表示提交时位置核对，不证明历史 APK 一致或独立 CI 验证。
- Android 合仓后，从 `android/` 启动工具仍定位平台 Git 根，源码引用使用 `android/...` 根相对路径，构建使用 `bash android/gradlew -p android ...`。配置与重传细节见[Worker 说明](../../../agent-skills/apm-crash-analyze/worker/README.md)。

## 网页端 Skill 安装包分发

- 后端 Gradle 构建通过 `packageCrashAnalyzeSkill` 任务在 `processResources` 阶段调用共享脚本 `scripts/package-agent-skill.py`，仅按公开白名单将 `apm-crash-analyze` 模板 ZIP 生成至类路径 `agent-skills/apm-crash-analyze.zip`（不纳入开发机本地 `config.local.json`、虚拟环境或测试）。
- `CrashAnalyzeSkillController` 暴露 `GET /api/v1/agent-skills/apm-crash-analyze/download`（走既有网页 Session 安全链，未登录返回 `401 AUTH_REQUIRED`，不受 `apm.agent.analysis.enabled` 关闭拦截），`CrashAnalyzeSkillService` 启动时加载只读模板字节并从 `worker/pyproject.toml` 解析版本号组装附件名。
- 下载时在内存中重写 `apm-crash-analyze/config.local.json`（保留 `0600` POSIX 权限、`agentToken` 固定留空，其余公开条目字节与权限原样复制）；`platformUrl` 缺省按经转发头还原的请求外部来源推导，显式传入时按 Python 端同口径校验格式并核对协议、主机与有效端口完全一致，拒绝日志不输出原始 URL。

## 内容保留与升级边界

- `AnalysisMaintenance` 按定时任务（默认每 10 秒、启动延迟 60 秒）分别依据 `crash_analysis_report_expiry_idx` 与 `crash_analysis_report_repair_expiry_idx`，使用 `LIMIT 100 FOR UPDATE SKIP LOCKED` 分批置空超过 30 天的主报告与追加修复记录正文（`content_expired=true, result=NULL, result_text=NULL`），保留元数据与哈希供幂等对账和网页过期展示；功能关闭后清理仍持续运行。查询视图同时应用 30 天实时过期掩码，不等待清理批任务。
- V28 锁表建新表并直接删除旧 `crash_analysis_run`、`crash_analysis_task` 与 `analysis_worker_credential` 三张表及全部旧报告，保留应用与 `app_query_token`；V29 追加创建修复子表。升级前须备份并停止旧写入，旧二进制与旧 Skill（0.5.0）不能连接新库；本地旧配置需将 `workerCredential` 更换为 `agentToken`。

环境状态见[平台状态](../../../docs/knowledge-base/00-当前实现与验证边界.md)，正式契约见[分析 API](../../../docs/api/analysis-api.md)，安装见[Skill 说明](../../../agent-skills/apm-crash-analyze/README.md)，自动化方法见[后端测试](06-测试与质量保障.md)。
