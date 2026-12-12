# Tasks

## 1. 后端数据模型与模块基线 (`backend/`)

- [x] 1.1 新增 Flyway 迁移 `backend/src/main/resources/db/migration/V23__app_sdk_config.sql`，创建 `app_sdk_config` 表（`app_id` 主键、`version`、`customized`、`config_json`、`updated_by`、`updated_at`），并在 `ArchitectureBaselineTests` 中注册 `sdkconfig` 模块依赖白名单（仅允许依赖 `identity` 与 `platform`）；通过运行 `bash backend/gradlew -p backend test --tests com.shanshui.apmserver.ArchitectureBaselineTests` 验证架构门禁通过。
- [x] 1.2 在 `com.shanshui.apmserver.sdkconfig` 中实现领域配置模型（Crash、ANR、Jank、FPS、Memory、MemoryLeak 六模块记录与默认值工厂）、严格范围与联动校验器（含拒绝 `crash.sampleRate` 及未知字段、校验 `jank.asyncSampleIntervalMillis >= minSampleIntervalMillis` 与 KOOM 阈值边界）及单测；通过运行 `bash backend/gradlew -p backend test --tests "com.shanshui.apmserver.sdkconfig.*Validator*"` 验证边界与异常用例通过。

## 2. 后端管理端与客户端拉取 API (`backend/`)

- [x] 2.1 实现 `AppSdkConfigRepository` 与 `AppSdkConfigService`，支持默认态读取（`version = 0, customized = false`）、更新保存（校验后 `version + 1` 并记录审计信息）及恢复默认（清空覆盖并 `version + 1`），并补齐持久化/服务层测试；通过运行 `bash backend/gradlew -p backend test --tests "com.shanshui.apmserver.sdkconfig.*Service*"` 验证读写、递增与重置语义。
- [x] 2.2 实现管理端控制器 `GET/PUT/DELETE /api/v1/apps/{appId}/sdk-config`（接入 `AppAccessControl.requireView` / `requireEdit` 与 `canEdit` 返回）及客户端拉取控制器 `GET /ingest/v1/sdk-config`（接入 `AppKeyAuthentication`、`X-Package-Name` 校验、`ETag` 与 `If-None-Match` 304 协商，并核对 `SecurityConfig` 对 `/ingest/v1/sdk-config` 的放行规则），补齐 MockMvc 控制器测试；通过运行 `bash backend/gradlew -p backend test --tests "com.shanshui.apmserver.sdkconfig.*Controller*"` 验证 200/304/400/401/403 全部场景。

## 3. Android SDK KOOM 阈值配置化与确定性采样 (`android/`)

- [x] 3.1 扩展 `MemoryLeakConfig` 暴露 `sampleRate`、`enableHprofDumpAnalysis` 及 7 项 KOOM 监控参数并在 `init` 中加入范围校验，重构 `OOMMonitorInitTask` 由传入的 `MemoryLeakConfig` 构建 `OOMMonitorConfig` 而非硬编码常量，并补充单元测试；通过运行 `bash android/gradlew -p android :performance-leak:testDebugUnitTest` 验证参数透传与越界拦截。
- [x] 3.2 为 `AnrConfig`、`JankConfig`、`FpsConfig`、`MemoryConfig` 增加 `sampleRate: Double = 1.0` 及其 `[0.0, 1.0]` 范围校验（`CrashConfig` 不加 `sampleRate`），实现基于 `anonymousDeviceId + moduleName` 的 `DeterministicSampler`（确保稳定命中与单调扩量），并补充各模块与采样器单测；通过运行 `bash android/gradlew -p android :performance-anr:testDebugUnitTest :performance-jank:testDebugUnitTest :performance-metrics:testDebugUnitTest :performance-core:testDebugUnitTest` 验证测试通过。

## 4. Android SDK 远程配置缓存、合并与异步拉取 (`android/`)

- [x] 4.1 在 `ServiceConfig` 新增 `remoteConfigEnabled: Boolean = true`，实现远程配置 DTO、`RemoteConfigStore`（基于 `AtomicFileWriter` 原子读写 `noBackupFilesDir/performance-sdk/remote-config/<来源指纹>.json`，按服务地址与 App Key 隔离）与 `RemoteConfigMerger`（按“远程配置 > 宿主本地配置 > SDK 默认值”合并并做异常回退），补齐损坏文件、默认态回落、越界回退与合并优先级单测；通过运行 `bash android/gradlew -p android :performance-sdk:testDebugUnitTest` 验证通过。
- [x] 4.2 实现 `RemoteConfigFetcher`（复用 `TransportSession.retrofit` 调用 `GET /ingest/v1/sdk-config`，携带 `X-Package-Name` 与 `If-None-Match`，200 校验通过后原子落盘、304 保持不变、失败静默兜底）并接入 `PerformanceSdk.initializeInternal()` 与 `close()`（冷启动零阻塞读取缓存合并并应用 `DeterministicSampler`，初始化完成后异步拉取供下次冷启动生效，且未命中采样时分离新采集与历史补传），补齐 MockWebServer 集成测试；通过运行 `bash android/gradlew -p android :performance-sdk:testDebugUnitTest` 验证完整生命周期。

## 5. Web 控制台 SDK 配置页面与帮助悬浮框 (`frontend/`)

- [x] 5.1 新增集中式参数元数据定义 `frontend/src/config/sdkConfigSchema.ts`（覆盖 6 模块 42 个配置项的标签、类型、默认值、允许范围、建议取值范围与中文作用说明）及 API 客户端 `frontend/src/api/sdkConfig.ts`（封装 `GET/PUT/DELETE /api/v1/apps/{appId}/sdk-config`），并补充元数据边界与校验函数的单测；通过运行 `npm --prefix frontend run test -- --run sdkConfig` 验证通过。
- [x] 5.2 实现可复用点击式问号悬浮框组件 `frontend/src/components/HelpPopover.vue`（点击 `?` 展开、展示参数作用/建议取值范围/允许范围/默认值，支持点击外部、再次点击、按 `Esc` 关闭及互斥展开）及组件测试；通过运行 `npm --prefix frontend run test -- --run HelpPopover` 验证交互与无障碍行为。
- [x] 5.3 实现 `frontend/src/views/SdkConfigView.vue`（六模块分组表单、前端范围与联动校验、版本与状态栏、保存发布、恢复默认、只读成员禁用态、每个配置项绑定 `HelpPopover`），注册路由 `/apps/:appId/sdk-config` 并在 `AppLayout.vue` 中接入侧栏入口与应用切换保持，补充视图与布局单测，覆盖旧应用写入响应迟到的场景；通过运行 `npm --prefix frontend run test -- --run SdkConfigView AppLayout` 与 `npm --prefix frontend run build` 验证测试与构建通过。
- [x] 5.4 按设计定义六个模块的完整测试预设，在 SDK 配置页加入「测试配置」按钮，接入编辑权限和页面状态。点击时替换当前表单并提示尚未发布，允许继续编辑，复用现有校验和保存发布流程。
- [x] 5.5 补充预设与页面测试，覆盖 42 项字段和值、范围与联动校验、全量替换且无 API 请求、版本和更新时间保留、发布时提交当前表单、只读权限及切换应用丢弃草稿。运行 `npm --prefix frontend run test -- --run sdkConfigSchema SdkConfigView` 与 `npm --prefix frontend run build` 验证。

## 6. 跨端联调验证

- [x] 6.1 运行后端、Android JVM 与前端完整相关测试与构建（`bash backend/gradlew -p backend test`、`bash android/gradlew -p android testDebugUnitTest`、`npm --prefix frontend run test -- --run` 及 `npm --prefix frontend run build`），确认三端无回归且全部校验边界一致。

## Workflow follow-up

- 实现与测试全部通过后，按 `openspec/config.yaml` 归档指导完成校验、主规格同步，并显式调用 `knowledge-sync` 更新平台知识库、API 文档与客户端接入文档后再归档本变更。
