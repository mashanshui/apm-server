# Design

## Context

当前单事件本地 AI 分析链路（`agent` 域、`apm-crash-analyze` 0.6.0 与 `CrashAnalysisPanel.vue`）围绕单一事件类型 JVM fatal Crash 建设，路由写死 `/api/analysis/v1/crashes/...`、表结构 `crash_analysis_report` 无事件类型区分、证据片段 ID 固定为 `["crash-stack"]`。动机与需求边界见 `proposal.md` 与 `specs/`。

后端为模块化单体架构，ArchUnit 约束 `agent` 域仅能依赖显式放行的领域公开 `api` 包（当前为 `identity`、`crash`、`symbol`、`telemetry`、`platform`）。`crash`、`jank`、`memory` 均已在各自 `api` 包提供只读查询契约（`CrashQueries`、`JankQueries`、`MemoryLeakQueries`），`anr` 尚缺公开只读查询接口。前端 4 类监控详情页中，`AnrEventDetailView`、`MemoryReportContent`（同时被独立报告详情页与问题详情页复用）已使用 `DetailTabs`，`CrashEventDetailView` 与 `JankEventDetailView` 已有成熟的详情标签切换结构。

## Goals / Non-Goals

**Goals:**
- 通过统一的 `AnalysisEventType`（`crash`、`anr`、`jank`、`memory-leak`）与取证适配器体系，在 `agent` 域内以一套报告存储、幂等校验、B1 追加修复、30 天清理与前端展示组件覆盖全部 5 类单事件现场（JVM fatal Crash、Native fatal Crash、ANR、Jank、Memory Leak）。
- 升级统一 Skill 为 `apm-analyze`（`0.7.0`），通过 `SKILL.md` + `references/{crash,anr,jank,memory-leak}.md` 渐进式上下文组织控制单次调用的提示词体积，并兼容规范详情链接、问题页 `?eventId=` 地址栏链接和 `--type` 裸 ID 输入。
- 保持原有安全、脱敏、1 MiB 证据/报告上限、256 KiB 追加修复上限、2 MiB 请求体上限、数据库侧分页与批量 `IN` 查询性能边界不退化。

**Non-Goals:**
- 不兼容旧 `apm-crash-analyze`（`0.6.0`）、旧 `/api/analysis/v1/crashes/**` 路由或旧 `schemaVersion=3/5` 协议，不迁移 `crash_analysis_report` 历史测试数据。
- 不纳入应用总览、版本对比、用户分析、FPS/挂起率、内存运行峰值等无单事件源码现场的聚合指标页面。
- 不改动 Android SDK 上报协议、MCP Server 只读查询工具或引入异步任务队列/云端修复执行器。

## Decisions

### 1. 统一事件类型枚举与数据库通用表（Flyway V30）

定义规范路径与持久化取值 `AnalysisEventType`：
- `crash`（覆盖 JVM fatal 与 Native fatal，主证据内以 `event.crashKind` 区分 `jvm` / `native`）
- `anr`
- `jank`
- `memory-leak`

新建 Flyway `V30__generalize_event_analysis.sql`：
1. `LOCK TABLE crash_analysis_report, crash_analysis_report_repair IN ACCESS EXCLUSIVE MODE` 后直接删除两张旧表。
2. 新建 `analysis_report`：
   - 保留原核心字段与 1 MiB JSONB 约束，新增 `event_type VARCHAR(32) NOT NULL CHECK (event_type IN ('crash','anr','jank','memory-leak'))`。
   - `fingerprint VARCHAR(256)` 改为允许 `NULL`（Memory Leak 单份报告可能含 0 条或多条路径，不伪造聚合指纹）。
   - `schema_version INTEGER NOT NULL CHECK (schema_version = 6)`；JSONB 校验约束 `result->'schemaVersion' = '6'` 且 `result->>'eventType' = event_type`。
   - 分页索引：`analysis_report_event_page_idx (app_id, event_type, event_id, created_at DESC, report_id DESC)`。
   - 过期清理索引：`analysis_report_expiry_idx (created_at, report_id) WHERE content_expired = false`。
3. 新建 `analysis_report_repair`：
   - 新增 `event_type VARCHAR(32) NOT NULL CHECK (event_type IN ('crash','anr','jank','memory-leak'))`，外键关联 `analysis_report(report_id) ON DELETE CASCADE`。
   - `schema_version = 6`，256 KiB 正文上限，`result->>'eventType' = event_type`。
   - 保留 `analysis_report_repair_report_idx (report_id, created_at DESC, repair_id DESC)` 与 `analysis_report_repair_expiry_idx (created_at, repair_id) WHERE content_expired = false`。

*备选方案*：在旧 `crash_analysis_report` 上 `ALTER TABLE ADD COLUMN event_type` 并保留旧表名。放弃原因：表名与多事件语义严重冲突，且旧表历史数据明确无需保留，直接重建更干净并与 `V28` 演进风格一致。

### 2. 跨模块只读取证与取证适配器设计

在 `anr.api` 新增最小公开接口 `AnrQueries`（仅声明 `AnrEventDetailResponse event(UUID appId, String eventId)`，由现有 ANR 查询服务实现），在 `ArchitectureBaselineTests` 为 `agent` 域白名单补充 `anr`、`jank`、`memory`。

在 `agent.internal` 引入按 `AnalysisEventType` 分发的证据构建器（如 `EventEvidenceProvider` 接口 + 4 个实现），统一负责：
1. 校验事件归属本应用且满足分析资格（不存在或跨应用返回 `404 EVENT_NOT_FOUND`；非 fatal 或缺主栈 Crash 返回 `400 UNSUPPORTED_ANALYSIS_EVENT`）。
2. 生成脱敏后的 `schemaVersion=4` 主证据 JSON（含 `schemaVersion=4`、`eventType`、`evidenceId`、`event`、可选 `mapping`/符号化摘要、`fragments` 数组与 `availableSections` 提示列表），并复用现有 `AnalysisEvidence.redact` 递归脱敏与 1 MiB 双重大小校验（UTF-8 + PostgreSQL JSONB）。
3. 校验并提取该事件类型白名单内的单个按需诊断分区（`section` 不在白名单返回 `400 INVALID_PARAMETER`，缺失或为空返回 `404 SECTION_UNAVAILABLE`）。

各事件类型的证据契约与分区切分：

| `eventType` | 触发资格 | 主证据 `fragments` ID（`evidenceRefs` 允许值） | 按需 `section` 白名单 |
|---|---|---|---|
| `crash` (`jvm`) | `fatal=true` 且 `stack != null` | `crash-stack` | `logcat`, `threads`, `memory`, `fd`, `process` |
| `crash` (`native`) | `fatal=true` 且 `stack != null` | `native-stack`；若 `nativeStack.javaStack` 非空再附加 `native-java-stack` | `aux-threads`, `logcat`, `threads`, `memory`, `fd`, `process` |
| `anr` | 存在有效 ANR 详情 | `anr-main-stack`（主线程原始/还原栈、队首消息、前后台、cgroup）；若 `anrInfo` 非空再附加 `anr-info` | `trace`（含 `traceJava` 还原视图）, `dispatch-timeline`, `logcat`, `threads`, `memory`, `fd`, `process` |
| `jank` | 存在有效卡顿个例 | `jank-call-tree`（耗时统计、采样覆盖率、告警、归组关键路径、调用树与栈字典） | `sample-slices` |
| `memory-leak` | 存在有效内存报告（含 0 路径报告） | `memory-leak-paths`（全部已解析引用链、`dumpReason`、`scene`、`processName`） | `running-info`, `leak-objects`, `class-infos`, `threads`, `raw-report` |

**重要一致性规则**：主报告提交校验 `candidates[].evidenceRefs` 时，服务端按当前事件解析该事件类型合法的主证据片段集合进行校验（具体地：`crash` 按事件实际 `crashKind` 校验——JVM 仅允许 `crash-stack`，Native 允许 `native-stack` 及在存在关联 Java 栈时的 `native-java-stack`；`anr` 允许 `anr-main-stack` 及可选 `anr-info`；`jank` 允许 `jank-call-tree`；`memory-leak` 允许 `memory-leak-paths`）。所有事件元数据均剔除 `sessionId`、`processId`、`anonymousDeviceId` 等设备/会话标识。

*备选方案*：把 Native 辅助线程栈、ANR `trace`/`dispatchTimeline`、Jank `sampleSlices` 或 KOOM `raw-report` 全部塞进主证据。放弃原因：这些结构在真实设备上常达数百 KiB 至数 MiB，放进主证据会高频触发 `422 EVIDENCE_TOO_LARGE` 并浪费宿主上下文窗口；拆为按需 `section` 既守住 1 MiB 边界又让 Agent 按需取证。

### 3. 统一 HTTP 路由、协议版本与幂等校验

- **Skill 分析端（`/api/analysis/v1/**`，独立 `AnalysisSecurityConfig` + 2 MiB 请求体硬限）**：
  - `GET /api/analysis/v1/{eventType}/events/{eventId}/evidence[?section=...]`
  - `POST /api/analysis/v1/{eventType}/events/{eventId}/reports`
  - `POST /api/analysis/v1/{eventType}/events/{eventId}/reports/{reportId}/repairs`
- **Web 历史只读端（Session + 应用成员鉴权，`Cache-Control: no-store`）**：
  - `GET /api/v1/apps/{appId}/{eventType}/events/{eventId}/analysis-reports?page=0&size=20`
- **Skill 下载端（Session 鉴权，不受 `apm.agent.analysis.enabled` 关闭拦截）**：
  - `GET /api/v1/agent-skills/apm-analyze/download[?platformUrl=...]`
  - 同步将 `docker/nginx.conf` 中的访问日志脱敏匹配更新为 `~^/api/v1/agent-skills/apm-analyze/download$`。
- **报告与修复协议（`schemaVersion=6`、`execution.toolVersion=0.7.0`）**：
  - `AnalysisResult` 与 `AnalysisRepairResult` 均新增必填 `eventType` 字段并与路径参数严格比对。
  - 主报告幂等冲突检查扩展为比较 `(eventType, eventId, evidenceId, evidenceSha256, resultSha256)`；追加修复幂等冲突检查扩展为比较 `(eventType, reportId, eventId, resultSha256)`；主报告行锁查询条件为 `WHERE app_id=? AND event_type=? AND report_id=? AND event_id=? FOR UPDATE`。

### 4. 统一 Skill `apm-analyze`（0.7.0）的渐进式指引与 URL/状态设计

- **目录与打包**：
  - `agent-skills/apm-crash-analyze/` 整体迁移重命名为 `agent-skills/apm-analyze/`。
  - 结构采用渐进式指引：精简 `SKILL.md` 专注通用主流程（配置校验 -> `fetch` -> 读对应 `references/<eventType>.md` -> 定向查码/按需拉取 `--section` -> `submit` / `submit-repair`），专项分析策略与常见误区分别放入 `references/crash.md`、`references/anr.md`、`references/jank.md`、`references/memory-leak.md`。
  - `scripts/package-agent-skill.py` 与 `backend/build.gradle.kts` 同步切换为 `apm-analyze` 前缀并将 `references/*.md` 纳入显式公开白名单（仍禁止通配遍历或收录本地配置/虚拟环境）。
- **URL 解析与 CLI**：
  - `platform.target(base_url, raw_target, explicit_type)` 解析顺序：
    1. 含 `://` 时严格校验同源协议/主机/有效端口、无用户信息、无控制字符/反斜杠：
       - `/apps/{uuid}/crashes/events/{eventId}` -> `crash`
       - `/apps/{uuid}/anrs/events/{eventId}` -> `anr`
       - `/apps/{uuid}/janks/events/{eventId}` -> `jank`
       - `/apps/{uuid}/memory-leaks/reports/{eventId}` -> `memory-leak`
       - `/apps/{uuid}/crashes|anrs|janks/issues/{fingerprint}` 且查询串包含单个合法 `eventId` -> 映射对应 `eventType` 与 `eventId`（其他查询参数与片段一律忽略；若缺失或重复 `eventId` 则拒绝）。
       - 若同时显式传了 `--type` 且与链接类型不一致，直接拒绝。
    2. 除 submit 唯一匹配外，裸 `eventId` 时要求必填 `--type crash|anr|jank|memory-leak`；校验 `eventId` 安全字符集（`memory-leak` 需为合法 UUID）。
  - `fetch`/`submit`/`submit-repair` 命令：
    - `fetch <URL或eventId> [--type ...] [--section ...] [--project ...] [--repair]`
    - `submit <eventId> [--type <eventType>] [--result ...] [--host ...]`（支持自动推断若本地仅有一个待提交或匹配状态，推荐显式传 `--type` 保持明确；与 `SKILL.md` 一致）
    - `submit-repair <eventId> --type <eventType> [--result ...] [--report ...] [--host ...]`
  - 本地私有状态目录按 `f"{event_type}__{event_id}"`（或子目录 `<eventType>/<eventId>`）隔离暂存证据、最新已保存 `reportId` 以及 `RESULT_PENDING` / `REPAIR_PENDING` 断网原字节重传文件，避免跨模块同 ID 碰撞。
  - `fetch` 拉取主证据后返回给宿主的摘要中明确输出 `eventType`、`availableSections`、`fragmentIds` 与对应 `referenceDoc` 相对路径，指引宿主精准读取对应专项文档和按需分区。

### 5. 前端统一组件与 4 类详情页挂载

- 将 `CrashAnalysisPanel.vue` 重构为通用 `EventAnalysisPanel.vue`，接收 `appId`、`eventType: AnalysisEventType`、`eventId`（及可选 `subtitleHint`），内部：
  - 按 `eventType` 经 Vue Router 命名路由构造规范绝对详情页 URL（`crash-event-detail`、`anr-event-detail`、`jank-event-detail`、`memory-leak-report-detail`），剔除查询串与片段。
  - 生成对应中文复制指令（如“请使用 apm-analyze 分析这个崩溃/ANR/卡顿/内存泄漏事件并回传报告：<URL>”与“分析并修复”版本）。
  - 调用泛化后的 `analysisApi.list(appId, eventType, eventId, page, signal)`，严格校验响应 `schemaVersion === 6`、`execution.toolVersion === '0.7.0'`、`eventType` 与当前面板一致，保留 B1 挂接修复合并展示、翻页/代次中止与 401 清理。
- 挂载点：
  - `CrashEventDetailView.vue`：条件放宽为 `fatal === true && (crashKind === 'jvm' || crashKind === 'native')`（继续隐藏非 fatal Crash）。
  - `AnrEventDetailView.vue`：`detailTabs` 末尾新增 `{ key: 'analysis', label: 'AI分析' }`。
  - `JankEventDetailView.vue`：主详情标签页新增「AI分析」。
  - `MemoryReportContent.vue`：`tabs` 末尾新增 `{ key: 'analysis', label: 'AI分析' }`，自动同时覆盖 `MemoryLeakReportDetailView.vue` 与 `MemoryLeakIssueDetailView.vue`。
  - `QueryTokenPanel.vue`：按钮文案改为「下载 AI 分析 Skill」，调用 `/api/v1/agent-skills/apm-analyze/download` 并更新引导文案中的包名 `apm-analyze`。

## Risks / Trade-offs

- **[Risk] 部分真实事件的单分区或主证据超过 1 MiB（例如超大卡顿调用树或超多引用链的内存泄漏报告）** → Mitigation：将 `sample-slices`、`trace`、`dispatch-timeline`、`aux-threads` 与 KOOM 原始大字段拆分到按需 `section`；主证据超限时继续严格返回 `422 EVIDENCE_TOO_LARGE` 而不截断，避免误导分析结论。
- **[Risk] Native Crash 多帧未符号化或仅部分帧成功时，AI 容易过度臆测源码位置** → Mitigation：主证据保留逐帧 `resolution.status`/`reason` 与 `nativeFrameCounts`，在 `references/crash.md` 明确要求区分已符号化帧、未符号化帧与关联 Java 栈，无法定位时输出 `INSUFFICIENT_EVIDENCE` 并禁止盲目修改。
- **[Risk] 问题页地址栏链接（`/issues/{fp}?eventId=...`）可能携带其他筛选或注入文本** → Mitigation：URL 解析器仅白名单提取单个 `eventId` 参数并校验字符集，严格忽略所有其他查询参数和片段，且严禁将查询参数内容作为修复授权或透传到后端 API。
- **[Risk] 重命名 Skill 与升级协议会导致开发机现有 `apm-crash-analyze (0.6.0)` 失效** → Mitigation：本地与升级说明明确提示替换安装 `apm-analyze (0.7.0)` 并复用既有 `platformUrl` 与 `agentToken`（`config.local.json` 格式保持不变）。

## Migration Plan

1. 升级前停止旧 `0.6.0` 本地写入，按需对数据库做常规升级前备份。
2. 部署包含 Flyway `V30__generalize_event_analysis.sql` 的新版后端、同步更新 `docker/nginx.conf` 与新版前端镜像。
3. 用户从应用设置页「应用 Agent Token」面板点击「下载 AI 分析 Skill」获取 `apm-analyze-0.7.0.zip`，解压安装并将原 `agentToken` 填入 `apm-analyze/config.local.json`（保留 `0600` 权限）后执行 `doctor` 验证。
4. 回滚策略：因 `V30` 为破坏性删表重建（不迁移旧测试报告），若需回滚代码需从升级前备份恢复数据库并切回旧版镜像与 `0.6.0` Skill。
