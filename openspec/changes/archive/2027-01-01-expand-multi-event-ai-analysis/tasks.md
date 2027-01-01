# Tasks

## 1. 数据库迁移与跨模块只读契约

- [x] 1.1 新增 Flyway `V30__generalize_event_analysis.sql`，锁表删除旧 `crash_analysis_report_repair` 与 `crash_analysis_report`，新建通用表 `analysis_report`（含 `event_type` 枚举检查、`fingerprint` 可空、`schema_version = 6`、JSONB 大小与一致性约束及分页/过期索引）与 `analysis_report_repair`（含 `event_type`、`schema_version = 6`、256 KiB 上限及索引），并通过后端迁移/数据库测试验证新表约束与索引生效。
- [x] 1.2 在 `anr.api` 新增公开只读接口 `AnrQueries`（提供 `event(UUID appId, String eventId)`）并由现有 ANR 查询服务实现，同步更新 `ArchitectureBaselineTests` 允许 `agent` 域依赖 `anr`、`jank`、`memory` 公开 API，运行 `bash backend/gradlew -p backend test --tests '*ArchitectureBaselineTests*'` 验证模块依赖边界通过。

## 2. 后端多事件取证、报告持久化与统一接口

- [x] 2.1 在 `agent.internal` 定义 `AnalysisEventType`（`crash`、`anr`、`jank`、`memory-leak`）及各事件类型证据构建器，支持 JVM fatal Crash、Native fatal Crash（主证据含 `native-stack` 与可选 `native-java-stack`，按需含 `aux-threads` 与 5 项通用诊断）、ANR（主证据含 `anr-main-stack` 与可选 `anr-info`，按需含 `trace`、`dispatch-timeline` 与 5 项通用诊断）、Jank（主证据含 `jank-call-tree`，按需含 `sample-slices`）与 Memory Leak（主证据含 `memory-leak-paths`，按需含 `running-info`、`leak-objects`、`class-infos`、`threads`、`raw-report`），统一输出 `schemaVersion=4` 脱敏主证据（剔除 `sessionId`/`processId`/`anonymousDeviceId`）并强制 1 MiB 双重大小校验与各类型 `section` 白名单；补充对应单元测试覆盖五类取证、脱敏、非法分区 `400`、缺失分区 `404`、非 fatal `400` 与超限 `422`。
- [x] 2.2 泛化 `AnalysisResult`、`AnalysisRepairResult`、`AnalysisReportView`、`AnalysisRepairView`、`AnalysisReportService` 与 `AnalysisMaintenance`：协议升级为 `schemaVersion=6`（含必填 `eventType` 与 `execution.toolVersion=0.7.0`），按目标事件实际主证据片段 ID 集合校验 `candidates[].evidenceRefs`，主报告与追加修复的幂等冲突检查、数据库侧分页、行锁校验与 30 天分批过期清理均切换至 `analysis_report` 与 `analysis_report_repair`；补充后端服务与集成测试验证五类事件提交、幂等重传/冲突 `409`、B1 挂接修复（上限 20 条、过期拒绝 `409`、错类型 `404`）与过期掩码/分批清理。
- [x] 2.3 泛化 HTTP 控制器路由为 `/api/analysis/v1/{eventType}/events/{eventId}/evidence`、`.../reports`、`.../reports/{reportId}/repairs` 与 `/api/v1/apps/{appId}/{eventType}/events/{eventId}/analysis-reports`，保持 `AnalysisSecurityConfig` 2 MiB 请求体硬限、独立 `apm.agent.analysis.enabled` 开关与 `Cache-Control: no-store`；更新并运行 `agent` 域全量后端测试（`bash backend/gradlew -p backend test --tests 'com.shanshui.apmserver.agent.*'`）确认全部通过。

## 3. 统一 Skill `apm-analyze`（0.7.0）与安装包分发链路

- [x] 3.1 将 `agent-skills/apm-crash-analyze/` 迁移重命名为 `agent-skills/apm-analyze/`，升级 `worker/pyproject.toml` 与锁文件至 `0.7.0`；重构精简主 `SKILL.md`、`README.md`、`agents/openai.yaml`、`worker/README.md` 与 `scripts/apm_analysis.py`，并新增按事件类型拆分的渐进式专项指引 `references/crash.md`（覆盖 JVM 与 Native 双栈/未符号化帧）、`references/anr.md`、`references/jank.md`、`references/memory-leak.md`；核对所有文件完整且无私有配置泄露。
- [x] 3.2 更新 Python 工具（`platform.py`、`analysis.py`、`cli.py`、`state.py`、`source.py` 等）：支持识别 4 类规范详情页链接与 Crash/ANR/Jank 问题页 `?eventId=` 链接自动推导 `eventType` 与 `eventId`、仅 submit 唯一匹配可推断类型，其余裸 `eventId` 强制校验 `--type`、按事件类型请求新路由与按需 `--section`、校验 `schemaVersion=4/6` 与 `toolVersion=0.7.0`、按 `(eventType, eventId)` 隔离本地状态与 `RESULT_PENDING`/`REPAIR_PENDING` 断网重传，并在 `fetch` 输出中返回 `eventType`、`fragmentIds`、`availableSections` 与 `referenceDoc`；更新并运行 `uv run --locked pytest`（在 `agent-skills/apm-analyze/worker/`）验证全部用例通过。
- [x] 3.3 更新 `scripts/package-agent-skill.py`（目录前缀改为 `apm-analyze/` 并将 `references/{crash,anr,jank,memory-leak}.md` 纳入显式公开白名单）、`backend/build.gradle.kts` 构建打包任务、后端 Skill 分发服务/控制器（路由切换为 `GET /api/v1/agent-skills/apm-analyze/download`）以及 `docker/nginx.conf` 访问日志脱敏匹配规则；运行后端 Skill 打包分发测试与打包脚本测试确认 ZIP 内容、白名单、`platformUrl` 预填与 `0600` 权限校验通过。

## 4. 前端通用分析面板、多详情页接入与 Skill 下载更新

- [x] 4.1 泛化 `frontend/src/types/analysis.ts` 与 `frontend/src/api/analysisApi.ts`：新增 `AnalysisEventType`，切换查询路由至 `/api/v1/apps/{appId}/{eventType}/events/{eventId}/analysis-reports` 与下载路由至 `/api/v1/agent-skills/apm-analyze/download`，严格校验 `schemaVersion === 6`、`toolVersion === '0.7.0'` 及 `eventType` 一致性；更新 `analysisApi` 与 `analysisSkillApi` 单元测试并运行通过。
- [x] 4.2 将 `CrashAnalysisPanel.vue` 重构为通用 `EventAnalysisPanel.vue`，按 `eventType` 经命名路由构造规范绝对详情页链接与对应的 `apm-analyze` 仅分析/分析并修复复制指令，保留分页列表、B1 挂接修复合并展示、代次取消与 401 清理；更新对应组件单元测试并运行通过。
- [x] 4.3 将 `EventAnalysisPanel.vue` 挂载至 4 类事件详情页并更新设置页下载入口：`CrashEventDetailView.vue` 对 JVM 与 Native fatal 均显示「AI分析」页签（非 fatal 保持隐藏）、`AnrEventDetailView.vue` 新增「AI分析」页签、`JankEventDetailView.vue` 新增「AI分析」页签、`MemoryReportContent.vue` 新增「AI分析」页签（同时覆盖独立报告页与问题详情页），`QueryTokenPanel.vue` 更新按钮为「下载 AI 分析 Skill」及 `apm-analyze` 引导文案；补充/更新相关视图 Vitest 测试并运行 `npm test` 与 `npm run build` 验证类型检查、构建与测试全部通过。

## 5. 跨端集成验收

- [x] 5.1 执行全量回归验证：运行后端完整测试（`bash backend/gradlew -p backend test`）、前端测试与构建（`npm test && npm run build`）、Python Worker 全量测试（`uv run --locked pytest`），并验证从共享脚本导出的 `apm-analyze-0.7.0.zip` 解压到独立含空格/中文目录后 `doctor` 检查与公开文件完整性通过。

## 本次验收边界

- 2027-01-01，Codex 在隔离环境使用本地 PostgreSQL 副本执行 V29 到 V30 升级，并从独立 ClickHouse 实例读取 Performance 已采集的演示事件。原库保持 V29。验收报告和应用令牌仅存在于隔离环境，未向线上写入。
- 使用登录会话下载 `apm-analyze 0.7.0`，核对共享脚本与下载包的 24 个公开文件、配置预填、空令牌及 0600 权限。在仓库外含中文和空格的路径解压，配置隔离应用令牌后通过 `doctor`。显式空值、空白和跨源地址均返回 400，成功和拒绝日志中未出现测试路径标记。
- 宿主直接调用已安装的脚本，分别传入五条规范详情链接。JVM 主动抛错、Native 空地址写入、ANR 循环持锁、Jank 主线程计算和 Memory Leak 单例持有 Activity 均成功取证并提交。额外读取了 `aux-threads`、`dispatch-timeline`、`sample-slices`、`running-info`、`leak-objects`、`class-infos` 和 `raw-report`。浏览器在生产构建的五个详情页展开了报告，逐一核对候选、回执标识及历史接口的 `no-store`。10 处提交时引用均为 `CURRENT_MATCH`，其中包含工作区未提交的符号上传配置。
- 在独立 Git 工作区编译并调用 JVM 示例函数，修改前复现第 7 行异常，仅在副本中关闭主动抛错后正常返回。原有构建脚本逐字节保持不变。通过 `submit-repair` 回传后，网页仍只有一份 JVM 主报告，展开可见追加修复，验证状态为 `PASSED`。
- 本次验证覆盖宿主直接调用、真实 HTTP 服务与浏览器展示。未验证新会话裸链接自动选用技能、重新安装 APK 或真机复现，也不证明历史 APK 等同于当前源码、业务故障定位率或其他宿主兼容性。

## Workflow follow-up

- 全部实现与验收任务完成后，执行 OpenSpec 归档并触发 `$knowledge-sync` 同步平台、后端、前端知识库及 `docs/api/analysis-api.md` 等公开契约文档。
