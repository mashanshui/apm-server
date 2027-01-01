# Proposal

## Why

当前本地 AI 分析与修复闭环（`apm-crash-analyze` 0.6.0、`/api/analysis/v1/crashes/**` 与 `crash_analysis_report`）仅支持 JVM fatal Crash，不仅拦截了同页面的 Native fatal Crash，也让 ANR、卡顿（Jank）和内存泄漏报告（Memory Leak）缺少统一的本地 AI 分析与可选修复能力。现在将 Skill、后端存储/取证接口、协议与前端面板统一泛化为多事件模型，可以用一套架构覆盖平台全部单事件现场，避免为每个模块重复建设平行的分析链路与独立 Skill。

## What Changes

- **BREAKING**：将统一分析 Skill 由 `apm-crash-analyze`（`0.6.0`）升级并重命名为 `apm-analyze`（`0.7.0`），目录迁移至 `agent-skills/apm-analyze/`；采用渐进式指引结构（主 `SKILL.md` 保留通用流程，专项分析要点拆分为 `references/{crash,anr,jank,memory-leak}.md` 按事件类型按需加载）。
- **BREAKING**：泛化后端数据库持久化模型（新增 Flyway `V30__generalize_event_analysis.sql`），不迁移保留旧测试报告，直接删除 `crash_analysis_report_repair` 与 `crash_analysis_report`，新建通用表 `analysis_report`（新增 `event_type` 列，`fingerprint` 允许为空以兼容无路径或多路径内存报告）与 `analysis_report_repair`，保留不可变主报告、B1 追加修复记录（单份报告最多 20 条）与 30 天分批正文清理。
- **BREAKING**：泛化分析 HTTP 契约与协议版本，不兼容旧 `0.6.0`（证据版本 3 / 报告版本 5）：
  - Skill 端直连取证与提交入口统一为 `/api/analysis/v1/{eventType}/events/{eventId}/evidence[?section=...]`、`/api/analysis/v1/{eventType}/events/{eventId}/reports` 与 `/api/analysis/v1/{eventType}/events/{eventId}/reports/{reportId}/repairs`，其中 `eventType` 取值为 `crash`、`anr`、`jank`、`memory-leak`。
  - 网页端只读历史查询入口统一为 `/api/v1/apps/{appId}/{eventType}/events/{eventId}/analysis-reports`。
  - 网页端 Skill 安装包下载入口切换为 `/api/v1/agent-skills/apm-analyze/download`（同步更新 Gradle 构建打包任务、共享脚本 `scripts/package-agent-skill.py` 与 `docker/nginx.conf` 访问日志脱敏路径）。
  - 证据协议升至 `schemaVersion=4`，主报告与追加修复协议升至 `schemaVersion=6`（均包含 `eventType`，`execution.toolVersion=0.7.0`）；`candidates[].evidenceRefs` 按目标事件实际主证据片段 ID 集合严格校验。
- 扩展单事件取证与按需诊断分区，全覆盖 5 类单事件现场（聚合指标类页面暂不纳入）：
  - `crash`（JVM fatal 与 Native fatal）：JVM fatal 延续主证据 `crash-stack` 与 5 项通用诊断分区（`logcat`/`threads`/`memory`/`fd`/`process`）；放开 Native fatal Crash 取证，主证据包含 `native-stack`（信号、寄存器、模块、物理帧与 SO 符号化状态）及可选 `native-java-stack`（关联 Java 栈），按需分区支持 `aux-threads`（Native 辅助线程栈）及 5 项通用诊断分区；继续拒绝非 fatal Crash。
  - `anr`：在 `anr.api` 新增只读 `AnrQueries.event`，主证据包含 `anr-main-stack`（主线程原始/还原栈、队首消息、前后台状态与 cgroup）及可选 `anr-info`，按需分区支持 `trace`（含 `traceJava` 还原）、`dispatch-timeline`（主线程调度时序）及 5 项通用诊断分区。
  - `jank`：复用 `JankQueries.event`，主证据包含 `jank-call-tree`（耗时统计、覆盖率、告警、归组关键路径、调用树与栈字典），按需分区支持 `sample-slices`（时间片明细）。
  - `memory-leak`：复用 `MemoryLeakQueries.report`，主证据包含 `memory-leak-paths`（全部已解析 GC Root 引用链、触发原因与场景），按需分区支持 `running-info`、`leak-objects`、`class-infos`、`threads` 与 `raw-report`（KOOM 原文）。
- 增强统一 Skill 的链接解析与 CLI 交互：
  - 支持直接粘贴 4 类规范详情页链接（`/apps/{appId}/crashes/events/{id}`、`/apps/{appId}/anrs/events/{id}`、`/apps/{appId}/janks/events/{id}`、`/apps/{appId}/memory-leaks/reports/{id}`）自动识别 `eventType` 与 `eventId`。
  - 兼容浏览器地址栏常见的 3 类问题页样本链接（`/apps/{appId}/crashes|anrs|janks/issues/{fingerprint}?eventId={id}`），仍执行严格同源、路径与 UUID 校验。
  - 除 submit 唯一匹配可推断类型外，传入裸 `eventId` 时通过 `--type crash|anr|jank|memory-leak` 显式指定事件类型；本地状态与断网重传按 `(eventType, eventId)` 隔离管理。
- 前端泛化与多详情页接入：
  - 将 `CrashAnalysisPanel.vue` 泛化为 `EventAnalysisPanel.vue`，按事件类型构造规范详情页链接与对应提示文案，挂载至 Crash（JVM 与 Native fatal 均显示）、ANR（`AnrEventDetailView.vue`）、Jank（`JankEventDetailView.vue`）及 Memory Leak（通过 `MemoryReportContent.vue` 同时覆盖独立报告详情页与问题详情页）的「AI分析」标签页。
  - 应用设置页 `QueryTokenPanel.vue` 的安装包下载入口更新为「下载 AI 分析 Skill」（请求 `/api/v1/agent-skills/apm-analyze/download`）。

## Capabilities

### New Capabilities

（无新增独立能力，沿用既有能力边界演进）

### Modified Capabilities

- `current-code-crash-fix`: 将单事件本地 AI 分析与修复由仅支持 JVM fatal Crash 拓展为覆盖 JVM/Native fatal Crash、ANR、Jank 与 Memory Leak 五类单事件现场的统一多事件能力，升级 Skill 为 `apm-analyze`（`0.7.0`），统一泛化数据库表、HTTP 契约、协议版本与 Web 多详情页「AI分析」入口。
- `application-query-tokens`: 将 `/api/analysis/v1` 凭据作用域由“单事件崩溃证据与分析报告”拓展为“受支持的单事件证据、按需诊断分区、分析报告与挂接修复记录”，保持原有开关与隔离约束不变。

## Impact

- **数据库迁移**：新增 `backend/src/main/resources/db/migration/V30__generalize_event_analysis.sql`，重建 `analysis_report` 与 `analysis_report_repair` 表并删除旧 `crash_analysis_report*` 表。
- **后端工程（`backend/`）**：
  - `anr` 域新增公开只读接口 `AnrQueries`；`ArchitectureBaselineTests` 为 `agent` 域增加 `anr`、`jank`、`memory` 公开依赖白名单。
  - `agent` 域泛化 `AnalysisClientController`、`AnalysisReportController`、`AnalysisReportService`、`AnalysisEvidence`、`AnalysisResult`、`AnalysisRepairResult`、`AnalysisMaintenance` 及 Skill 打包分发服务/控制器（重命名为通用名称），更新 `backend/build.gradle.kts` 打包任务及对应自动化测试。
- **前端工程（`frontend/`）**：
  - 泛化 `types/analysis.ts`、`api/analysisApi.ts` 与 `EventAnalysisPanel.vue`（替代 `CrashAnalysisPanel.vue`）。
  - 接入 `CrashEventDetailView.vue`、`AnrEventDetailView.vue`、`JankEventDetailView.vue`、`MemoryReportContent.vue` 与 `QueryTokenPanel.vue`，并补充/更新 Vitest 组件与 API 测试。
- **Skill 与构建/部署配置**：
  - 将 `agent-skills/apm-crash-analyze/` 迁移升级为 `agent-skills/apm-analyze/`（含 `SKILL.md`、`references/*.md`、Python `worker` 源码与 pytest 用例）。
  - 更新 `scripts/package-agent-skill.py`（纳入 `references/*.md` 并改为 `apm-analyze` 前缀）与 `docker/nginx.conf`（更新访问日志脱敏路径匹配）。
- **MCP Server（`mcp-server/`）与 Android SDK（`android/`）**：不受影响。
