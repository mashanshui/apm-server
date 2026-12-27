# Tasks

## 1. 后端数据库迁移、上传来源模型与受限构建上传入口

- [x] 1.1 新增 Flyway `V27__symbol_upload_source.sql` 迁移，放宽 `app_symbol_file.uploaded_by` 与 `app_symbol_file_audit.changed_by` 为可空，新增 `upload_source` / `actor_source` 列及互斥 CHECK 约束，并通过后端数据库迁移测试验证存量数据默认为 `WEB` 且非法来源组合被数据库拒绝
- [x] 1.2 更新 `SymbolFileEntity`、`SymbolAuditEntity`、`SymbolFileMetadata`、`SymbolRecordWriter`、`SymbolManagementService`、`NativeBatchWriter` 与 `NativeBatchService`，支持区分 `WEB` 与 `BUILD_PLUGIN` 上传来源且构建上传不写入 `uploadedBy`/`changedBy`，验证既有网页符号管理单元与集成测试全部通过
- [x] 1.3 扩展 `NativeUploadFilter` 支持 `POST /ingest/v1/symbols/native-batches` 在取得单并发许可与解析正文前先校验 `X-App-Key` 并传递已认证应用身份，新增 `BuildSymbolUploadController` 实现 `POST /ingest/v1/symbols`（必填 `packageName`、`appVersion`、非空 `buildId`、`file`）与 `POST /ingest/v1/symbols/native-batches`（必填 `packageName`、`appVersion`、`file`，拒绝 `buildId`/`expectedEntries`/`targetAbi`/`targetElfBuildId`），确保仅支持新建与同 SHA-256 幂等、包名不匹配返回 `403 PACKAGE_NAME_MISMATCH`、内容冲突返回 `409`
- [x] 1.4 编写后端单元、MockMvc 及真实容器/数据库测试，覆盖合法构建上传、同内容幂等、不同内容 `409`、缺失 `buildId` 拒绝、包名不匹配 `403`、无效 `X-App-Key` `401`、App Key 访问网页管理接口拒绝、以及网页管理员替换/删除构建上传记录后的审计来源切换，运行 `bash backend/gradlew -p backend test`（及架构基线测试）确认全部通过

## 2. Web 控制台符号表构建来源展示

- [x] 2.1 更新 `frontend/src/types/symbol.ts`、`SymbolVersionDetailView.vue` 与 `SymbolLegacyView.vue`，兼容 `uploadedBy: string | null` 和 `uploadSource` 字段，将 `BUILD_PLUGIN` 来源记录清晰展示为“构建自动上传”
- [x] 2.2 补充前端组件与 API 测试覆盖 `BUILD_PLUGIN` 与 `WEB` 两类记录的展示及兼容性，在 `frontend/` 执行单元测试与类型构建校验（`npm test` 与 `npm run build`）确认通过

## 3. Android SDK 运行时自动读取构建注入的 `buildId`

- [x] 3.1 更新 `android/performance-core/` 的 `ApplicationMetadataResolver` 与 `PerformanceEventContextFactory`，支持从应用 Manifest `<meta-data android:name="com.shanshui.performance.BUILD_ID" />` 读取并校验构建注入标识，按“显式 `ServiceConfig.buildId` > Manifest 注入值 > `defaultBuildId`”优先级解析
- [x] 3.2 在 `android/performance-core/` 补充单元测试覆盖三种优先级、非法/超长/空白 meta-data 回退行为及 API 兼容路径，运行 `bash android/gradlew -p android :performance-core:testDebugUnitTest` 确认通过

## 4. 独立 Android Gradle 插件实现与测试

- [x] 4.1 创建独立 Gradle 插件工程 `android/performance-gradle-plugin/`（含 `java-gradle-plugin`、插件 ID `com.shanshui.performance.symbol-upload` 与 `maven-publish` 配置），实现 `performanceSymbolUpload` DSL 扩展、Gradle 属性覆盖（`enabled`/`autoUpload`/`failOnError`）及参数校验，并确保 `appKey` 绝不输出到日志
- [x] 4.2 实现启用变体（默认 `!debuggable`，Debug 默认跳过）的 `buildId` 生成与 `SingleArtifact.MERGED_MANIFEST` `<meta-data>` 注入任务，打包成功后输出 `build/outputs/performance-symbol-upload/<variant>/build-id.txt` 供打包后及单独重跑上传任务复用
- [x] 4.3 实现显式上传任务 `upload<Variant>ApmSymbols` 并默认通过 `finalizedBy` 挂载到 `assemble<Variant>` 与 `bundle<Variant>`：自动探测 R8 `mapping.txt` 与 AGP `native-debug-symbols.zip`（缺失项记录跳过日志），基于 JDK `HttpClient` 实现流式 multipart 上传、`503`/网络瞬时故障有界重试（遵守 `Retry-After`）、不可重试错误立即终止以及默认 `failOnError = false` 非阻断告警与 `failOnError = true` 阻断行为
- [x] 4.4 为 `android/performance-gradle-plugin/` 编写单元测试与基于 Mock HTTP Server + `GradleRunner` 的功能测试，覆盖最小配置接入、Debug 跳过、Release 自动触发与 `buildId` 注入一致性、单独重跑复用同一 `buildId`、mapping/SO 自动探测与跳过、503 重试、409/401/403 下 `failOnError = false/true` 行为及日志脱敏，运行插件工程 `test` 与 `publishToMavenLocal` 验证通过
- [x] 4.5 按变体选择原生符号级别，保留宿主默认配置、渠道和构建类型的显式选择，禁止通过 Debug 名称后缀修改其他渠道
- [x] 4.6 使用真实 AGP、NDK 和模拟 HTTP 服务验证混合渠道、单独启用 Debug、关闭原生上传、APK/AAB 打包和补传隔离

## 5. 示例应用接入与跨端闭环验证

- [x] 5.1 在 `android/settings.gradle.kts` 通过 `pluginManagement { includeBuild("performance-gradle-plugin") }` 接入本地插件，迁移 `android/app/build.gradle.kts` 与 `App.kt` 使用新插件（移除手写 `generatePerformanceBuildId` 与手动 `BuildConfig.PERFORMANCE_BUILD_ID` 传参，保留或对齐 `build-info.json` 导出，省略 `ndk.debugSymbolLevel` 验证 Release 默认完整符号），运行 `bash android/gradlew -p android check` 确认依赖边界与单元测试无回归
- [x] 5.2 在本地隔离后端环境执行跨端闭环验收：同一版本连续两次 Release 打包自动上传 mapping 与 SO 符号包，验证两次构建生成不同 `buildId`、后端登记来源为 `BUILD_PLUGIN` 且均不冲突、单独重跑上传任务幂等成功、相同内容重复不增修订号、前端页面正确展示“构建自动上传”来源

## Workflow follow-up

- 实现与跨端验证完成后，归档变更并由归档生命周期动作自动调用 `$knowledge-sync` 同步平台知识库、API 文档、客户端接入文档与 Android 知识库。
