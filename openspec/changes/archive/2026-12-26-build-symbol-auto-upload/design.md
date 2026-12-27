# Design

## Context

变更动机和目标范围见 [proposal.md](proposal.md)，外部行为契约见 `specs/build-symbol-upload/spec.md` 与 `specs/application-symbol-management/spec.md`。

当前系统关键约束如下：
- **后端**：`symbol` 模块已具备 R8 校验、AGP `native-debug-symbols.zip`（`.so`/`.so.sym`/`.so.dbg`）ELF 校验、同 SHA-256 幂等、`409` 冲突保护、单并发 `NativeUploadFilter`（60 秒期限 + 768 MiB 暂存余量）与后台符号化唤醒；但管理路由（`/api/v1/apps/{appId}/symbols*`）仅允许网页 Session + CSRF + `OWNER/ADMIN`，且 `app_symbol_file.uploaded_by` 与 `app_symbol_file_audit.changed_by` 带有 `NOT NULL REFERENCES apm_user(id)` 外键约束。
- **网关与容器**：`docker/nginx.conf` 已对 `/ingest/` 关闭请求体缓冲并允许 `260m` 正文；`NativeServletConfiguration` 已对以 `/symbols/native-batches` 结尾的 `POST` 请求启用 60 秒上传读超时并在 `>= 400` 时关闭剩余正文吞读；`SecurityConfig` 已对 `/ingest/**` 采用无状态且免 CSRF 配置。
- **Android**：工程使用 AGP `8.13.2`、Kotlin `1.9.25`、构建运行 JDK 17、字节码目标 Java 11；`performance-core` 的 `PerformanceEventContextFactory` 目前按 `metadataConfig.buildId ?: metadata.defaultBuildId` 解析 `buildId`；示例应用 `android/app/build.gradle.kts` 通过手工脚手架生成 `performanceBuildId` 并写入 `BuildConfig`。

## Goals / Non-Goals

**Goals:**
- 以最小接入成本打通 Android Release 构建期 `buildId` 自动注入、SDK 自动读取与 `mapping.txt` / `native-debug-symbols.zip` 自动上传闭环。
- 复用既有 `X-App-Key` 认证、Nginx `/ingest/` 流式转发和 `symbol` 模块核心校验/存储/并发治理能力，避免引入冗余密钥体系或重复实现校验引擎。
- 在数据库与管理界面清晰区分网页用户上传与构建自动上传来源，保持既有网页管理、审计和冲突确认行为不变。
- Gradle 插件可独立发布到 Maven，且通过复合构建在 `android/app` 零发布前置即可联调与验证。

**Non-Goals:**
- 不新增独立 Upload Token 体系或网页 Token 管理界面。
- 不开放基于 `X-App-Key` 的符号表查询、版本默认 mapping 登记、强制替换覆盖或删除能力。
- 不提供独立于 Gradle 之外的 CLI 上传工具。
- 不在本次变更中实现符号表下载或 App Key 轮换/撤销（归属既有路线图 R01）。

## Decisions

### 1. 后端构建上传路由与安全收紧边界

- **选择**：新增无状态构建上传控制器，暴露 `POST /ingest/v1/symbols`（mapping）和 `POST /ingest/v1/symbols/native-batches`（SO ZIP），使用 `X-App-Key` 请求头 + multipart `packageName` 字段鉴权，内部直接复用 `AppKeyAuthentication`、`SymbolManagementService`、`NativeBatchService` 和 `NativeUploadFilter`。
- **理由**：
  - `/ingest/**` 天然归属 `X-App-Key` 无状态链路，免 Session/CSRF，与 SDK 上报共用同一 `baseUrl` 和凭据。
  - `/ingest/v1/symbols/native-batches` 天然命中 `docker/nginx.conf` 的 `/ingest/` 无缓冲流式代理和 `NativeServletConfiguration` 的 `endsWith("/symbols/native-batches")` 60 秒上传超时与提前断流保护。
  - 与网页管理路由 `/api/v1/apps/{appId}/symbols*` 物理隔离，避免在网页控制器内混杂 Session 与 App Key 双鉴权分支。
- **权限与参数收紧**：
  - `POST /ingest/v1/symbols`：必填 `packageName`、`appVersion`、`buildId`（拒绝空或纯空白，返回 `400 INVALID_BUILD_ID`，禁止写入版本默认 mapping）、`file`；仅执行创建与同 SHA-256 幂等，内容不同返回 `409 SYMBOL_CONFLICT`。
  - `POST /ingest/v1/symbols/native-batches`：必填 `packageName`、`appVersion`、`file`；显式拒绝 `buildId`、`expectedEntries`、`targetAbi`、`targetElfBuildId`（返回 `400`）；向 `NativeBatchService` 传入 `expected = null`，确保任意已有模块内容不同时整批返回 `409 SYMBOL_BATCH_CONFLICT` 且不产生部分写入。
  - `NativeUploadFilter` 同步拦截 `POST /ingest/v1/symbols/native-batches`：**在取得 `NativeUploadLimiter` 单并发许可和解析大文件正文之前**先用 `AppKeyAuthentication` 校验 `X-App-Key`，避免无效凭据占用单并发槽位或消耗暂存磁盘；将已认证的 `AuthenticatedApp` 挂载为请求属性供控制器核对 `packageName`。
- **备选方案与取舍**：
  - *独立 Upload Token*：安全隔离更强，但要求用户额外面板创建和维护第二套凭据，不符合本次“沿用 SDK 初始化凭据、零多余参数”的目标。

### 2. 数据库模型与审计来源（Flyway `V27`）

- **选择**：新增迁移 `V27__symbol_upload_source.sql`：
  - `app_symbol_file`：`uploaded_by` 放宽为可空，新增 `upload_source VARCHAR(16) NOT NULL DEFAULT 'WEB'`，增加 CHECK 约束保证 `('WEB' 且 uploaded_by IS NOT NULL)` 或 `('BUILD_PLUGIN' 且 uploaded_by IS NULL)`。
  - `app_symbol_file_audit`：`changed_by` 放宽为可空，新增 `actor_source VARCHAR(16) NOT NULL DEFAULT 'WEB'`，增加等价 CHECK 约束。
- **API 与前端适配**：
  - `SymbolFileMetadata` 增加 `uploadSource`（`"WEB"` / `"BUILD_PLUGIN"`），`uploadedBy` 调整为可空 `UUID`；历史网页记录默认返回 `uploadSource = "WEB"` 与原有 `uploadedBy`。
  - 前端 `SymbolVersionDetailView.vue`、`SymbolLegacyView.vue` 与 `types/symbol.ts` 兼容可空 `uploadedBy`，当 `uploadSource === 'BUILD_PLUGIN'` 时显示“构建自动上传”。
- **理由**：彻底避免构建上传借用或伪造平台用户 UUID，数据库约束直接保障两类操作来源的完整性；后续若网页管理员替换或删除某条构建上传记录，新审计记录准确落库为 `actor_source = 'WEB'` 与真实管理员 `changed_by`。

### 3. Android 独立 Gradle 插件模块与复合构建组织

- **选择**：在 `android/performance-gradle-plugin/` 新增独立 Kotlin JVM Gradle 插件工程（插件 ID：`com.shanshui.performance.symbol-upload`，发布坐标沿用 `com.shanshui.nativelib:performance-gradle-plugin:<version>`），在 `android/settings.gradle.kts` 的 `pluginManagement` 中通过 `includeBuild("performance-gradle-plugin")` 引入供 `android/app` 直接使用，同时配置 `java-gradle-plugin` + `maven-publish` 支持独立发布到 Maven。
- **HTTP 客户端选择**：插件内直接使用 JDK 11+ 标准 `java.net.http.HttpClient` + 流式 multipart `BodyPublisher`，不引入 OkHttp/Apache HttpClient 等第三方网络库到 Gradle buildscript 类路径，避免与宿主工程其他 Gradle 插件发生依赖版本冲突，且上传 256 MiB SO ZIP 时不在 Gradle Daemon 堆内存整包缓冲。
- **DSL 设计（`performanceSymbolUpload`）**：
  - `appKey: Property<String>`（必填，支持由宿主从本机属性/环境变量注入，严禁输出到日志）
  - `baseUrl: Property<String>`（可选，默认对齐 SDK 默认地址或由配置覆盖，校验合法 `http(s)` URL 且不含 query/fragment）
  - `enabled: Property<Boolean>`（默认按变体 `!debuggable` 决定，支持 DSL 或 `-Pperformance.symbolUpload.enabled` 覆盖）
  - `enabledVariants: SetProperty<String>`（按完整变体名追加启用，显式全局开关优先）
  - `autoUpload: Property<Boolean>`（默认 `true`，支持 `-Pperformance.symbolUpload.autoUpload` 覆盖）
  - `failOnError: Property<Boolean>`（默认 `false`，支持 `-Pperformance.symbolUpload.failOnError` 覆盖）
  - `uploadMapping: Property<Boolean>`（默认 `true`）
  - `uploadNativeSymbols: Property<Boolean>`（默认 `true`）
  - `buildId: Property<String>`（可选，留空时由插件按变体自动生成）
  - `maxRetries: Property<Int>`（默认 `2`，上限有界）

### 4. `buildId` 生成、Manifest 注入与 `performance-core` 自动读取

- **选择**：
  1. **注入载体采用 `AndroidManifest.xml` `<meta-data>`**：对于启用插件的变体，使用 AGP Variant API 的 `SingleArtifact.MERGED_MANIFEST` 转换任务向 `<application>` 写入 `<meta-data android:name="com.shanshui.performance.BUILD_ID" android:value="..." />`，注入阶段只写中间文件，成功打包后再将本次 `buildId` 保存至 `build/outputs/performance-symbol-upload/<variant>/build-id.txt`。
  2. **构建隔离与重试一致**：
     - 仅在启用变体（默认 `!debuggable`）注册该转换任务，Debug 构建零侵入、不破坏增量编译缓存。
     - 每次触发打包（`assemble<Variant>` / `bundle<Variant>`）时，若未配置固定 `buildId`，生成包含 `versionName-versionCode-utcMillis-random8` 的新 `buildId` 并写入 Manifest 与 `build-id.txt`，确保同版本二次 Release 构建拥有独立 `buildId` 而不会触发 `409`。
     - `upload<Variant>ApmSymbols` 任务默认以 `finalizedBy` 挂接在 `assemble<Variant>` 与 `bundle<Variant>` 之后，读取已生成的 `build-id.txt`（不强迫重新执行 Manifest 转换任务），因此打包后若单独重跑 `uploadReleaseApmSymbols`，会严格复用同一 APK 内的 `buildId`。
  3. **SDK 自动读取**：在 `performance-core` 的 `ApplicationMetadataResolver` / `PerformanceEventContextFactory` 中读取应用清单 `metaData` 的 `com.shanshui.performance.BUILD_ID`（兼容 API 33+ 与旧版 `PackageManager` API，执行非空、长度 `<= 256` 与无控制字符校验），最终解析顺序为：
     `ServiceConfig.buildId（显式代码传参） > Manifest 注入 BUILD_ID > "$versionName-$versionCode"`。
- **备选方案与取舍**：
  - *使用 `resValue` 字符串资源*：宿主开启 `isShrinkResources = true` 时，未在代码显式引用的字符串资源存在被资源压缩裁剪的风险；而 Manifest `<meta-data>` 对 APK 与 AAB 均生效且不会被 R8 资源压缩移除。
  - *配置阶段生成随机 `buildId`*：会破坏 Gradle Configuration Cache，且单独执行上传任务时会重新生成与 APK 不一致的 `buildId`。

### 5. AGP 产物定位（`mapping.txt` 与 `native-debug-symbols.zip`）与容错策略

- **`mapping.txt`**：通过 AGP `variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE)` 读取；若变体未开启混淆或文件不存在/为空，记录清晰跳过日志。
- **原生符号默认级别**：原生上传开启时，按构建类型、当前变体的渠道维度优先顺序、默认配置依次查找显式级别。`NONE` 不取包，`SYMBOL_TABLE` 和 `FULL` 使用 AGP 实际产物。仅当整个构建类型都启用且没有任何层的显式配置时，才在 `finalizeDsl` 为该类型设置 `FULL`。
- **多渠道隔离**：不能安全修改共享构建类型时，保留宿主 DSL。仅为已启用且未指定级别的变体，从 AGP 的 `extract<Variant>NativeDebugMetadata` 输出中按 ABI 归档 `.so.dbg`，用于 APM 上传。该路径不改变 AAB 自身的符号打包策略。禁用原生上传时不额外提取符号。
- **APK、AAB 与补传**：两种打包任务按需依赖对应变体的原生符号归档任务。无原生库或提取任务不可用时记录跳过。成功打包后按变体保存本次标识、包名、版本和实际生成的符号副本，清除缺失项的旧副本。补传只读取这些文件，不触发重新打包。
- **重试与降级**：
  - 对 `503`（优先尊重 `Retry-After` 并设单次等待上限，如 30 秒）及瞬时网络异常执行最多 `maxRetries`（默认 2 次）重试。
  - 对 `400`、`401`、`403`、`409`、`413`、`422` 立即停止重试。
  - 最终失败时按 `failOnError`（默认 `false`）决定：为 `false` 时输出醒目错误摘要（产物类型、HTTP 状态/错误码、排查建议及单独重跑命令）并正常结束；为 `true` 时抛出 `GradleException` 阻断构建。

## Risks / Trade-offs

- **`X-App-Key` 存在于已发布 APK 中，存在被反编译后恶意调用构建上传接口的风险** → 服务端严格限定 `/ingest/v1/symbols*` 仅允许新建与同内容幂等、强制校验 `packageName`、mapping 强制要求 `buildId`（禁止抢占版本默认 mapping）、禁止查询/删除/覆写，并复用 `NativeUploadFilter` 单并发许可、60 秒超时和 768 MiB 磁盘保护；未来 R01 引入 App Key 轮换/撤销后可进一步降低长期暴露风险。
- **不同 AGP 版本对 `native-debug-symbols.zip` 内部任务命名或产物位置可能存在差异** → 优先通过 AGP 公开 `Variant` / `Artifacts` API 获取，并对 `extract<Variant>NativeDebugMetadata` / `merge<Variant>NativeDebugMetadata` 做存在性探测和 `GradleRunner` 真实 AGP 8.13.2 回归测试；缺失时按可观察日志优雅跳过。
- **清理构建目录后直接单独执行 `upload<Variant>ApmSymbols` 可能缺少 `build-id.txt` 或符号产物** → 明确检测产物存在性，不伪造新 `buildId`，按 `failOnError` 策略输出清晰指引提示先执行 `assemble<Variant>` 或 `bundle<Variant>`。
- **`android/app` 接入插件并移除旧 `generatePerformanceBuildId` 脚手架后，既有依赖 `ExportPerformanceBuildInfo` 的脚本可能受影响** → 保留 `build-info.json` 导出或将其改为读取插件生成的 `build-id.txt`，确保既有验收流程不回归。

## Migration Plan

1. **后端先发**：执行 Flyway `V27__symbol_upload_source.sql`（向后兼容存量数据，默认 `WEB`），上线 `/ingest/v1/symbols` 与 `/ingest/v1/symbols/native-batches` 入口及 `SymbolFileMetadata.uploadSource`。
2. **前端配套**：更新 `SymbolFileMetadata` 类型与详情/旧记录页来源展示，兼容 `uploadedBy = null` 与 `uploadSource = 'BUILD_PLUGIN'`。
3. **Android 端接入**：发布/合入 `performance-core` 的 Manifest `BUILD_ID` 读取能力与 `performance-gradle-plugin` 插件，更新 `android/app` 接入验证（示例省略 `ndk.debugSymbolLevel`，验证 Release 默认上传完整原生符号）。
4. **回退策略**：如插件出现异常，宿主可通过 `-Pperformance.symbolUpload.enabled=false` 或 `enabled.set(false)` 即时关闭自动上传，回退至网页手工上传；后端 `V27` 仅放宽列非空并增加带默认值列，不破坏旧网页管理链路。
