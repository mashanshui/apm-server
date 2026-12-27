# Proposal

## Why

当前 Android Release 产物每次打包后仍需人工从构建目录找到 `mapping.txt`、`native-debug-symbols.zip` 与对应的 `buildId`，再登录控制台手工上传。这不仅增加发版操作成本，也容易因同版本多次打包漏传或填错 `buildId` 导致线上 Crash、ANR 和卡顿无法准确还原。需要在 Android 构建流程中引入自动化的符号表关联与上传能力，在不增加额外密钥管理负担的前提下打通“构建生成身份 -> 打包产出符号 -> 自动上传登记 -> 后台异步还原”的闭环。

## What Changes

- 新增独立可发布的 Android Gradle 插件模块（`android/performance-gradle-plugin/`），通过复合构建直接在 `android/app` 接入验证，并支持通过 Maven 坐标供任意宿主 Android 工程接入。
- 插件在启用变体（默认仅非 Debug 变体）构建时自动生成稳定的 `buildId` 并注入打包产物（Manifest `meta-data`），`performance-core` 在初始化事件上下文时自动读取该注入值作为默认 `buildId`（优先级低于宿主代码显式传入的 `ServiceConfig.buildId`，高于原有 `"$versionName-$versionCode"` 回退），确保运行时上报身份与上传的 mapping 构建标识一致。
- 启用原生符号上传时，未指定 `ndk.debugSymbolLevel` 的启用变体默认上传 `FULL` 级别符号。尊重宿主在默认配置、产品渠道和构建类型上的显式选择，单独启用一个 Debug 变体不改变其他渠道。
- 插件为每个启用变体注册显式上传任务，并默认自动挂载在 `assemble<Variant>` / `bundle<Variant>` 之后执行；自动探测并上传 R8 `mapping.txt` 与 AGP `native-debug-symbols.zip`（缺失项自动跳过并记录日志），支持 `503` / 瞬时网络错误有界重试，最终失败时 `failOnError` 默认为 `false`（仅告警不阻断打包，可显式改为 `true` 用于 CI 强卡点），且 `appKey` 绝不输出到日志。
- 后端新增基于现有 `X-App-Key` 认证的无状态构建符号上传入口：`POST /ingest/v1/symbols`（mapping）和 `POST /ingest/v1/symbols/native-batches`（SO ZIP），校验 `packageName` 与 `X-App-Key` 绑定包名一致，复用现有校验、存储、幂等、并发与磁盘预算逻辑；权限严格收紧为**仅允许新建与同内容幂等重试**，禁止列表查询、禁止删除、禁止覆盖（冲突直接返回 `409`），且 mapping 强制要求非空 `buildId`（禁止通过 `X-App-Key` 写入或抢占版本默认 mapping）。
- 新增 Flyway `V27` 迁移，允许符号表及审计记录区分上传来源（网页用户 `WEB` 与构建自动上传 `BUILD_PLUGIN`），构建自动上传不再要求伪造 `apm_user` 外键；Web 控制台符号表详情页兼容展示“构建自动上传”来源标识。
- 调整 `android/app/build.gradle.kts` 接入新插件，移除手工编写的 `generatePerformanceBuildId` 脚手架。

## Capabilities

### New Capabilities

- `build-symbol-upload`: Android 构建期符号表自动上传与 `buildId` 自动对齐能力，覆盖独立 Gradle 插件接入、变体与触发策略、产物自动探测、Manifest `buildId` 注入与 SDK 自动读取、受限构建上传 HTTP 契约、有界重试与失败降级策略。

### Modified Capabilities

- `application-symbol-management`: 调整符号表上传授权边界与审计来源要求——在保持网页管理（查看/替换/删除/版本默认 mapping）仍需 Session + CSRF + OWNER/ADMIN 的前提下，允许 `X-App-Key` 通过受限构建上传入口执行新建与同内容幂等上传（强制校验绑定包名、mapping 必填非空 `buildId`、禁止查询/删除/覆盖），并在元数据与审计中区分网页用户与构建自动上传来源。

## Impact

- **后端 (`backend/`)**：`symbol` 模块新增构建上传控制器与 `NativeUploadFilter` 适配、`SymbolFileEntity` / `SymbolAuditEntity` / `SymbolFileMetadata` 增加 `uploadSource` 且 `uploadedBy`/`changedBy` 按来源可空、新增 Flyway `V27` 迁移及单元/集成/MockMvc 测试。
- **前端 (`frontend/`)**：`types/symbol.ts` 与符号表详情/旧记录页面兼容 `uploadedBy: string | null` 和 `uploadSource`，将构建自动上传清晰展示为“构建自动上传”，补充前端组件测试。
- **Android (`android/`)**：新增 `performance-gradle-plugin` 独立 Gradle 插件模块（含 `GradleRunner` 功能测试与 `maven-publish` 配置）、`performance-core` 读取 Manifest 注入 `buildId` 并补充单元测试、`settings.gradle.kts` 通过 `includeBuild` 接入、`app/build.gradle.kts` 与 `App.kt` 迁移接入插件。
- **网关与运维 (`docker/`)**：`/ingest/v1/symbols` 与 `/ingest/v1/symbols/native-batches` 复用现有 `/ingest/` 无缓冲代理与 `NativeServletConfiguration` 的 60 秒上传读超时边界。
