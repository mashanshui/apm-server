# Android 符号文件接入

事件的 `appVersion` 和 `buildId` 保持原始必填值。推荐在宿主 Android 工程接入构建自动上传插件（`com.shanshui.performance.symbol-upload`），在 Release 打包阶段自动生成并向 Manifest 注入唯一 `buildId`、由 `performance-core` 运行时自动读取，并自动上传 R8 `mapping.txt` 与原生 `native-debug-symbols.zip`；也可按需在网页控制台手工上传、替换和清理。Rhea SDK 与 processor 使用 1.0.4；不需要修改外部 btrace。完整 HTTP 字段、受限构建上传契约、错误和预算见[符号表 API](../api/symbol-api.md)。

## 构建期自动上传（Gradle 插件）

### 接入与最小配置

独立 Gradle 插件源码位于 `android/performance-gradle-plugin/`（插件 ID：`com.shanshui.performance.symbol-upload`，默认 Maven 坐标：`com.shanshui.nativelib:performance-gradle-plugin:1.0.0`）。在平台 `android/` 工程中已通过 `settings.gradle.kts` 的 `pluginManagement { includeBuild("performance-gradle-plugin") }` 直接接入；外部宿主工程可在构建仓库解析该插件后，在应用模块 `build.gradle.kts` 应用并配置：

```kotlin
plugins {
    id("com.android.application")
    id("com.shanshui.performance.symbol-upload")
}

performanceSymbolUpload {
    // 沿用已有 X-App-Key，由本机属性或 CI 环境变量注入；严禁硬编码或写入日志
    appKey.set(providers.gradleProperty("performance.appKey"))
    // 可选；未配置时默认 http://10.0.2.2:8080（与 SDK 默认地址一致）
    baseUrl.set("http://127.0.0.1:8080")
}
```

插件自动从 AGP 变体读取 `packageName`（`applicationId`）和 `appVersion`（`versionName`），无需重复填写 `appId`、`packageName` 或额外管理密钥。插件内部使用 JDK 11+ 标准 `java.net.http.HttpClient` 流式上传，不引入第三方网络库到 Gradle 类路径，所有日志与错误输出均对 `appKey` 执行脱敏。

| 配置项（`performanceSymbolUpload`） | 默认值 | Gradle 属性覆盖与说明 |
|---|---|---|
| `appKey` | 无（必填） | `-Pperformance.symbolUpload.appKey`；作为 `X-App-Key` 发送，绝不打印到日志 |
| `baseUrl` | `http://10.0.2.2:8080` | `-Pperformance.symbolUpload.baseUrl`；须为无 query/fragment 的合法 `http`/`https` URL |
| `enabled` | 未设置（按 `!debuggable`） | `-Pperformance.symbolUpload.enabled`；优先级：Gradle 属性 > DSL `enabled` > `enabledVariants` > `!debuggable` |
| `enabledVariants` | 空集合 | 按完整变体名追加启用（如 `setOf("paidDebug")`），不影响其他未启用变体 |
| `autoUpload` | `true` | `-Pperformance.symbolUpload.autoUpload`；是否通过 `finalizedBy` 挂接在 `assemble<Variant>` / `bundle<Variant>` 之后 |
| `failOnError` | `false` | `-Pperformance.symbolUpload.failOnError`；`false` 时失败仅打印醒目告警与重跑命令，不中断打包；`true` 时抛异常阻断 CI |
| `uploadMapping` | `true` | 是否探测并上传本次打包生成的 R8 `mapping.txt` |
| `uploadNativeSymbols` | `true` | 是否探测并上传本次打包对应级别的 `native-debug-symbols.zip` |
| `buildId` | 空（每次打包自动生成） | 可选固定构建标识（1～256 字符、无首尾空白与控制字符）；留空时自动生成 `<versionName>-<versionCode>-<utcMillis>-<random8>` |
| `maxRetries` | `2` | 合法范围 `0..5`；仅对 `503` 和瞬时网络异常执行有界重试 |
| `connectTimeoutSeconds` / `requestTimeoutSeconds` | `15` / `120` | HTTP 建连与单次上传超时（秒） |

### `buildId` 注入、SDK 自动对齐与补传一致

1. **Manifest 注入**：仅对启用变体（默认非 Debug，Debug 零侵入以保护增量缓存）注册 `inject<Variant>PerformanceBuildId` 任务，在 `SingleArtifact.MERGED_MANIFEST` 转换阶段写入 `<meta-data android:name="com.shanshui.performance.BUILD_ID" android:value="..." />`（不依赖易被资源压缩裁剪的 `resValue`）。未配置固定 `buildId` 时，同版本连续两次 Release 打包各自生成独立 `buildId`，不会触发 `409` 冲突。
2. **SDK 自动读取优先级**：`performance-core` 的 `ApplicationMetadataResolver` 自动读取 Manifest 中的 `com.shanshui.performance.BUILD_ID`（兼容 API 33+ 与旧版 `PackageManager`，校验非空、长度 ≤ 256、无首尾空白与控制字符；非法值自动忽略并回退）。`PerformanceEventContextFactory` 按**显式 `ServiceConfig.buildId` > Manifest 注入 `BUILD_ID` > `"$versionName-$versionCode"`** 解析最终 `buildId`。宿主应用未手动传 `ServiceConfig.buildId` 时，运行时上报与构建上传自动保持完全一致。
3. **打包快照与独立补传**：`assemble<Variant>` / `bundle<Variant>` 打包完成后，插件将本次实际 `build-id.txt`、`identity.properties`（打包时的 `packageName`/`appVersion`）以及本次产出的非空 `mapping.txt` / `native-debug-symbols.zip` 副本发布至 `build/outputs/performance-symbol-upload/<variant>/`，并清除缺失项的旧副本。关闭自动上传或上传失败后，可单独执行 `./gradlew :<app>:upload<Variant>ApmSymbols` 补传，严格复用同一 `buildId` 与符号快照，不触发重新打包；若已清理 `build/` 导致缺少 `build-id.txt`，任务会提示先重新打包而不伪造新标识。

### 原生符号级别按变体隔离

- 当启用变体开启 `uploadNativeSymbols` 时，插件按 AGP 优先级（`buildType` > 当前变体 `productFlavors` > `defaultConfig`）读取宿主显式配置的 `ndk.debugSymbolLevel`：`NONE` 跳过 SO 上传且清除旧副本，`SYMBOL_TABLE` 和 `FULL` 使用 AGP 实际产物。
- 若三层均未配置，启用变体的构建上传默认使用 `FULL` 级别符号：仅当整个构建类型所有渠道均启用且均无显式级别时，才在 `finalizeDsl` 为该构建类型设置 `FULL`；存在混合渠道或仅通过 `enabledVariants` 单独启用某个 Debug 变体时，插件保留宿主 DSL，仅通过独立 `zip<Variant>ApmNativeSymbols` 任务归档该变体 `extract<Variant>NativeDebugMetadata` 产出的 `.so.dbg` 供上传，不改变其他渠道或 AAB 自身符号打包策略。关闭 `uploadNativeSymbols` 时不额外触发原生符号提取。

### 自动探测、重试与失败降级

- 上传任务按变体开关分别探测本次产出的 `mapping.txt`（上传至 `POST /ingest/v1/symbols`，携带 `packageName`、`appVersion`、`buildId`）与 `native-debug-symbols.zip`（上传至 `POST /ingest/v1/symbols/native-batches`，仅携带 `packageName`、`appVersion`）。纯 Java 或未开启混淆的变体缺失任一产物时打印跳过日志而不报错。
- 遇到 `503`（优先尊重 `Retry-After`，单次等待裁剪至 1～30 秒）或瞬时网络异常时按 `maxRetries` 执行有界重试；遇到 `400`、`401`、`403`、`409`、`413`、`422` 立即停止重试。最终失败时，默认 `failOnError=false` 打印包含产物类型、错误码、排查建议和手动重跑命令的告警日志并保留打包产物；CI 需要强卡点时显式传入 `-Pperformance.symbolUpload.failOnError=true`。

## 网页操作

在“符号表管理”按应用版本、符号类型或 CPU 架构筛选。每行汇总该版本的全部 mapping 和 SO。点击版本号或“管理明细”进入版本详情，切换 mapping 和 SO 标签，按构建或模块查找文件。由构建插件自动上传的记录会在文件列表与详情展开区清晰展示“构建自动上传”来源标识（不显示空上传人）。SO 列表用徽章标记函数、调试和行信息，可复制完整 ELF Build ID，或展开“详情”核对。

Owner/Admin 可以在总览点击“上传符号表”并填写版本，也可以进入详情上传，详情弹窗锁定当前版本。取消或按 Escape 会清理文件和冲突信息，上传期间不能关闭。总览上传成功后可点击提示中的链接查看对应版本。

进入详情时，页面读取一次 JVM 和 Native 进度。在详情上传、替换或点击“刷新进度”后，只要有一项排队、处理或退避等待，页面就会每 5 秒查询一次，最多持续 5 分钟。停止后可手动刷新。

## mapping 选择

上传文本 mapping 时填写与事件完全一致的应用版本。buildId 留空表示此版本默认 mapping；填写原构建值表示专用 mapping。服务端先找同版本构建专用，只有登记不存在才找版本默认；文件不可读或查询故障不会退回默认。其他版本或其他构建的唯一文件也不会被猜测使用。

从未成功 JVM 详情进入管理页，会预填版本与原 buildId。可以保留构建登记专用，也可以清空登记默认。默认文件必须适用于该版本没有专用登记的构建；同一版本若存在不同混淆产物，应为相应构建上传专用文件。应用版本、构建与文件修订号含义不同。

已有不同字节时需核对新旧 SHA-256 并明确确认替换。上传完成仅表示文件保存及版本工作已登记；查看“版本覆盖与后台还原进度”了解后台情况，计数涵盖此版本全部构建，不是当前文件独有数量。

JVM 主异常首次成功后，结果、实际来源、指纹及辅助线程状态固定；替换、删除、重传不修改已有成功事件。错误 mapping 造成的首次成功不能通过重新上传纠正。失败或未处理事件可在实际来源变化后重试。Jank 在 ZIP 上传时使用固定文件解析，已存事件、重复事件不回算。无 mapping 仍可保存未解混淆 Jank，注册表故障按可重试错误处理。

总览提示存在未登记版本的旧 mapping 时，点击“管理旧记录”单独查看。这些文件不匹配事件，不能充当版本默认文件；需要指定版本重新上传建立新身份。旧身份和成功来源不变，旧记录可条件删除。

## SO 管理

Native 详情的模块入口只预填应用版本及可取得的 ABI、完整 ELF Build ID，不携带应用 buildId。身份未知时进入通用版本 SO 管理，不根据模块名声称匹配。页面只允许管理员上传 ZIP，SO 表单没有应用构建输入。

可直接选择同一应用版本构建产生的 `native-debug-symbols.zip`，无需解压或改名；ZIP 也可包含多 ABI、多模块的 `.so`、`.so.sym`、`.so.dbg`。AGP 的 `SYMBOL_TABLE` 可生成 `.so.sym`，`FULL` 可生成包含可用调试信息的 `.so.dbg`；具体内容仍取决于构建输入，不能为已剥离的库凭空恢复源码信息。每个文件必须具有完整 GNU Build ID 及函数符号或调试信息。服务端以实际 ELF 内容识别，不按归档目录推断 ABI。已知目标模块必须包含在 ZIP 中，否则整包拒绝。候选文件名最多 255 个 Unicode 码点，超长时整包拒绝。完整归档、单文件、实际解压和接收预算见 API 文档。

例如，未使用自动上传插件（或需显式覆盖级别）时，可在 Android Gradle Kotlin DSL 中为发布构建显式设置 Native 调试信息级别（已接入自动上传插件且未指定级别时，启用变体默认按 `FULL` 级别上传）：

```kotlin
android {
    buildTypes {
        release {
            ndk { debugSymbolLevel = "FULL" }
        }
    }
}
```

手动上传时，构建对应变体后可在模块的 `build/outputs/native-debug-symbols/<variant>/native-debug-symbols.zip` 查找产物；应与实际发布的库使用同一次构建和完整 Build ID 核对。

只有函数符号的文件可以还原函数名，但无法提供源码行号；如需源码位置，应优先上传同构建中包含调试信息的文件。第三方库如果已剥离调试信息，上传符号包也不能凭空恢复。Native 帧首次成功即固定，之后替换成信息更丰富的文件也不会为已成功帧补充行号。

存在不同内容时，页面显示整批模块、新旧 SHA-256 及新建/替换动作，确认包括“预期不存在”项；任一身份变化均拒绝整批，不能只确认覆盖项。工作树中成功表示 SO 文件已保存并登记 Native 工作，不改变 JVM 工作；Native 后台异步处理候选事件，上传本身不会同步改变事件。可通过[符号表接口](../api/symbol-api.md#删除与版本进度)查询同版本 SO 共用的发布次数和失败单元次数；发布次数不是完成事件数。

## 失败、重试与删除

收到 `503 SYMBOL_STORE_UNAVAILABLE` 时，包括正文接收后校验超时、中断或磁盘读取故障，应遵守 `Retry-After` 等待后重传原文件；这类错误不代表文件损坏。422 内容错误或 413 超限应修正文件后再上传。

网络或提交确认未知时，保留原文件，按相同版本和登记身份执行普通重传对账。SO 应重传原 ZIP且不带过期确认快照；相同内容幂等，不增加修订或审计。409 后重新获取当前快照并确认，不能自动覆盖。

删除必须确认当前文件修订号。删除不移除历史成功结果；重新上传建立新 symbolId，旧请求不能删除新身份。应用、事件、类型切换或离页会取消请求并丢弃旧结果和冲突材料。普通只读成员可查看元数据，无上传、覆盖和删除权限。
