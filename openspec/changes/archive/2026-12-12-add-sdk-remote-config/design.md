# Design

## Context

动机与需求边界见 [proposal.md](proposal.md) 及对应三个能力的 `specs/*/spec.md`。

当前系统关键约束：
- **后端 (`backend/`)**：Java 21 + Spring Boot 单进程模块化单体，由 `ArchitectureBaselineTests` 强制约束顶级模块依赖白名单及 `internal` 包隔离。关系元数据存于 PostgreSQL（最新 Flyway 迁移为 `V22__anr_symbolication_publication.sql`）；控制台管理接口统一位于 `/api/v1/apps/{appId}/...`（Session + CSRF + `AppAccessControl`），客户端上报接口统一位于 `/ingest/v1/...`（`AppKeyAuthentication` 校验 `X-App-Key`）。
- **Android SDK (`android/`)**：`PerformanceSdk.initialize()` 同步装配并启动 `TransportSession`、`PerformanceEventContext`（提供持久化 `anonymousDeviceId`）与各功能组件（Crash / ANR / Jank / Metrics / Leak）。变更前 `OOMMonitorInitTask` 通过 `by lazy` 固定 KOOM 阈值；`performance-core` 已具备 `AtomicFileWriter` 原子写盘工具。
- **前端 (`frontend/`)**：Vue 3 + TypeScript + Pinia + Vue Router，应用工作区侧栏由 `AppLayout.vue` 管理，目前无第三方 UI 组件库或通用 Popover 组件。

## Goals / Non-Goals

**Goals:**
- 建立应用级单一配置快照的存储、校验、发布、恢复默认与客户端缓存协商拉取的最小闭环。
- 保证 Android 冷启动零阻塞、远程配置脏数据免疫（校验失败保留旧缓存），以及基于 `anonymousDeviceId` 的确定性单调采样。
- 保证前后端及 Android 三端对全部可配置参数的命名、默认值、允许边界和联动约束保持唯一口径。
- 在 Web 控制台提供带点击式问号帮助悬浮框（含参数作用与建议取值范围）的配置管理界面。

**Non-Goals:**
- 不做按环境（environment）、渠道（channel）、版本号（appVersion）或设备白名单的分规则灰度下发（后续如需要可在现有 `app_sdk_config` 基础上扩展规则表）。
- 不做 SDK 运行期组件热重启/热切换（统一采用“异步拉取、下次冷启动生效”）。
- 不引入 Redis、消息推送（WebSocket/SSE）或外部配置中心（PostgreSQL 单表 + `ETag`/`304` 足以满足现阶段需求）。
- 不把引导/构建期元数据（`baseUrl`、`appKey`、`schemaVersion`、`buildId`、`environment`、`channel`、`appVersion` 等）纳入远程配置。

## Decisions

### 1. 后端模块划分与 PostgreSQL 数据模型

- **选择**：在 `backend` 新增独立顶级模块 `com.shanshui.apmserver.sdkconfig`（`api` / `internal.application` / `internal.domain` / `internal.persistence` / `internal.web`），仅依赖 `identity` 与 `platform`，并同步注册到 `ArchitectureBaselineTests`。
- **数据表（`V23__app_sdk_config.sql`）**：
  ```sql
  CREATE TABLE app_sdk_config (
      app_id UUID PRIMARY KEY REFERENCES apm_app (app_id) ON DELETE CASCADE,
      version BIGINT NOT NULL DEFAULT 0,
      customized BOOLEAN NOT NULL DEFAULT FALSE,
      config_json JSONB NOT NULL DEFAULT '{}'::jsonb,
      updated_by UUID REFERENCES apm_user (id) ON DELETE SET NULL,
      updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
      CONSTRAINT app_sdk_config_version_ck CHECK (version >= 0)
  );
  ```
- **恢复默认语义**：调用 `DELETE /api/v1/apps/{appId}/sdk-config` 时不直接物理删行，而是将 `customized = FALSE`、`config_json = '{}'::jsonb` 且 `version = version + 1`。
  - *理由*：如果直接删行导致版本号回退为 `0`，客户端携带旧 `ETag`（例如 `"5"`）或在比较版本号时容易产生“版本回退”混淆；递增 `version` 并下发 `customized = false` 可让客户端明确感知“服务端已重置为默认”，从而落盘默认态并在下次冷启动回落到本地配置。
- **替代方案**：为每个参数建独立表列 → 未来增减 SDK 参数都需要发 DDL 迁移，过于僵硬；`JSONB` 配合后端强类型 Record + 严格反序列化（拒绝未知字段）兼顾演进灵活性与强校验。

### 2. 统一配置 Schema 与参数边界

管理端与客户端共享同一份逻辑结构（JSON 键名使用小驼峰，与 Android Kotlin 属性名对齐）：

| 模块 | 字段 | 类型 | 默认值 | 允许范围 | 建议取值（Web 提示） |
|---|---|---|---|---|---|
| `crash` | `enabled` | boolean | `true` | `true/false` | 线上保持开启 |
| `crash` | `nativeEnabled` | boolean | `true` | `true/false` | 特定机型兼容问题时可关闭 |
| `crash` | `uploadIntervalMillis` | long | `30000` | `1000..3600000` | `15000..60000` ms |
| `crash` | `batchSize` | int | `20` | `1..50` | `10..30` |
| `anr` | `enabled` | boolean | `false` | `true/false` | 按需灰度开启 |
| `anr` | `uploadEnabled` | boolean | `false` | `true/false` | 采集稳定后开启；洪峰可单独停传 |
| `anr` | `sampleRate` | double | `1.0` | `0.0..1.0` | 灰度期 `0.05..0.2`，稳定后 `1.0` |
| `anr` | `uploadIntervalMillis` | long | `30000` | `1000..3600000` | `30000..120000` ms |
| `jank` | `enabled` | boolean | `true` | `true/false` | 常规开启，配合采样率控量 |
| `jank` | `sampleRate` | double | `1.0` | `0.0..1.0` | 生产推荐 `0.1..0.5` |
| `jank` | `foregroundOnly` | boolean | `true` | `true/false` | 推荐 `true`，减少后台开销 |
| `jank` | `enableSyncSampling` | boolean | `true` | `true/false` | 推荐 `true` |
| `jank` | `enableAsyncSampling` | boolean | `false` | `true/false` | 排障时按低采样率开启 |
| `jank` | `minSampleIntervalMillis` | long | `10` | `5..60000` | `10..50` ms |
| `jank` | `asyncSampleIntervalMillis` | long | `50` | `10..60000` | `30..100` ms（开启异步时须 `>= minSampleIntervalMillis`） |
| `jank` | `enableJniHook` | boolean | `false` | `true/false` | 仅专项排查 JNI 耗时时开启 |
| `jank` | `enableObjectAllocation` | boolean | `false` | `true/false` | 仅专项排查高频分配时开启 |
| `jank` | `enableWakeup` | boolean | `false` | `true/false` | 仅排查线程唤醒链路时开启 |
| `jank` | `enableRusage` | boolean | `false` | `true/false` | 仅需要线程 CPU/IO 统计时开启 |
| `jank` | `enableStackCaptureStats` | boolean | `false` | `true/false` | 仅诊断抓栈开销时开启 |
| `jank` | `uploadIntervalMillis` | long | `30000` | `1000..3600000` | `30000..120000` ms |
| `fps` | `enabled` | boolean | `true` | `true/false` | 推荐开启 |
| `fps` | `sampleRate` | double | `1.0` | `0.0..1.0` | 生产推荐 `0.2..1.0` |
| `fps` | `snapshotIntervalMillis` | long | `5000` | `1000..300000` | `5000..15000` ms |
| `fps` | `uploadIntervalMillis` | long | `30000` | `1000..3600000` | `30000..120000` ms |
| `fps` | `batchSize` | int | `20` | `1..50` | `10..30` |
| `memory` | `enabled` | boolean | `true` | `true/false` | 推荐开启 |
| `memory` | `sampleRate` | double | `1.0` | `0.0..1.0` | 生产推荐 `0.2..1.0` |
| `memory` | `foregroundSamplingIntervalMillis` | long | `10000` | `1000..300000` | `10000..30000` ms |
| `memory` | `backgroundSamplingIntervalMillis` | long | `30000` | `5000..600000` | `30000..120000` ms |
| `memory` | `uploadIntervalMillis` | long | `30000` | `1000..3600000` | `30000..120000` ms |
| `memory` | `batchSize` | int | `20` | `1..50` | `10..30` |
| `memoryLeak` | `enabled` | boolean | `true` | `true/false` | 配合采样率按需开启，异常可一键熔断 |
| `memoryLeak` | `sampleRate` | double | `1.0` | `0.0..1.0` | 生产推荐 `0.05..0.2` |
| `memoryLeak` | `enableHprofDumpAnalysis` | boolean | `true` | `true/false` | 仅关闭分析时可置 `false` |
| `memoryLeak` | `heapThreshold` | float | `0.9` | `0.5..0.98` | `0.80..0.90`（过低易频繁 dump） |
| `memoryLeak` | `threadThreshold` | int | `50` | `10..2000` | `150..500`（按应用线程基线调整） |
| `memoryLeak` | `fdThreshold` | int | `300` | `50..4096` | `300..800` |
| `memoryLeak` | `maxOverThresholdCount` | int | `1` | `1..20` | `1..3` 次 |
| `memoryLeak` | `analysisMaxTimesPerVersion` | int | `3` | `1..100` | `1..5` 次 |
| `memoryLeak` | `analysisPeriodPerVersionMillis` | long | `1296000000` (15d) | `3600000..2147483647` | `7d..15d` |
| `memoryLeak` | `loopIntervalMillis` | long | `5000` | `1000..300000` | `5000..15000` ms |

内存泄漏参数沿用 APM 原默认值。管理端允许清空堆和线程阈值以保留宿主配置。KOOM 2.2.5 使用 `Int` 接收分析周期，且未将 VSS 阈值写入最终监控配置，故三端统一使用整数毫秒上限并拒绝 VSS 字段。

### 3. HTTP 接口契约与鉴权设计

- **控制台管理接口**（`/api/v1/apps/{appId}/sdk-config`）：
  - `GET`：`AppAccessControl.requireView(appId, authentication)`，返回 `{ appId, version, customized, config, updatedBy, updatedAt, canEdit }`（`canEdit` 便于前端明确渲染只读/可编辑态，也可由角色判断；返回显式布尔值更不易出错）。
  - `PUT`：`AppAccessControl.requireEdit(appId, authentication)`，请求体为完整 `config` 对象（Jackson 禁用忽略未知属性，防止传入 `crash.sampleRate` 等非法字段），校验通过后 `version + 1` 并返回最新快照。
  - `DELETE`：`AppAccessControl.requireEdit(appId, authentication)`，恢复默认态并 `version + 1`，返回最新快照（`customized = false`、`config` 为默认视图）。
- **客户端拉取接口**（`GET /ingest/v1/sdk-config`）：
  - 认证：`AppKeyAuthentication.authenticate(appKey)` 校验 `X-App-Key`（无效返回 401）；校验 `X-Package-Name` 非空且与 `AuthenticatedApp.packageName()` 一致（不一致返回 403）。
  - 缓存协商：响应头 `ETag: "\"<version>\""`（弱/强均可，统一使用带双引号的 `"<version>"`），若请求头 `If-None-Match` 匹配当前版本号，直接返回 `304 Not Modified`。
  - 响应体：`{ version, customized, config }`。当 `customized = false` 时 `config` 为 `null`（或空对象），客户端据此回落本地配置。

### 4. Android SDK 合并、采样与异步拉取架构

- **KOOM 阈值配置化**：
  - 扩展 `MemoryLeakConfig` 公开 7 项有效监控参数、`enableHprofDumpAnalysis` 与 `sampleRate`，在 `init` 块中完成全部范围校验。
  - `OOMMonitorInitTask` 移除 `private val monitorConfig by lazy` 硬编码，改为接收 `MemoryLeakConfig` 在 `init(application, config, reporter)` 中动态构造 `OOMMonitorConfig`（保留原有进程内单次注册保护，仅首次生效）。
- **采样率判定器 (`DeterministicSampler`)**：
  - 放在 `performance-sdk`（或 `performance-core` 以便各模块复用），输入 `(anonymousDeviceId: String, moduleName: String, sampleRate: Double)`：
    - `sampleRate <= 0.0` 直接返回 `false`，`sampleRate >= 1.0` 直接返回 `true`；
    - 否则计算 `SHA-256("$anonymousDeviceId:$moduleName")` 的前 8 字节无符号值除以 `2^64` 得到 `[0.0, 1.0)` 的 `bucket`，返回 `bucket < sampleRate`。
  - 在 `PerformanceSdk.initializeInternal()` 合并完配置后，按模块判定采样结果：未命中时关闭该模块的新采集，保留既有补传策略。ANR 沿用 `uploadEnabled`，Jank、FPS、内存峰值和内存泄漏单独启动历史上传。Jank 在当前引擎未启动时只扫描 Rhea 1.0.4 已完成的 `.rheajank.zip`，沿用原队列、响应确认和退避。Crash 不参与采样。
- **本地缓存与合并**：
  - 缓存路径：`noBackupFilesDir/performance-sdk/remote-config/<来源指纹>.json`。来源指纹由规范化服务地址与 App Key 计算，存储 `{ schemaFormat: 1, version, customized, config }`，通过 `AtomicFileWriter` 原子写入。
  - `ServiceConfig` 新增 `remoteConfigEnabled: Boolean = true`。
  - `PerformanceSdk.initializeInternal()` 在构造完 `TransportSession` 和 `PerformanceEventContext` 后：
    1. 若 `config.service.remoteConfigEnabled == true`，同步读取本地缓存文件（读失败或 JSON 损坏时记录 warn 并忽略）；
    2. 若缓存有效且 `customized == true`，将缓存字段覆盖到宿主传入的 `PerformanceConfig` 上，构造合并后的 `effectiveConfig`（再走各 Config `init` 校验，兜底失败时回退宿主原 `config`）；
    3. 对 `effectiveConfig` 应用 `DeterministicSampler`，启动各功能组件；
    4. 启动完成后，在守护单线程执行器异步调用 `GET /ingest/v1/sdk-config`（复用 `TransportSession.retrofit`，带上 `X-Package-Name` 和缓存的 `If-None-Match`）；收到 200 后用合并逻辑构造目标 `PerformanceConfig` 试校验，全部通过后原子写盘。`PerformanceSdk.close()` 时取消/关闭后台拉取执行器。
- **重复初始化比较**：`PerformanceSdk.descriptor(appKey, config)` 仍按宿主传入的原始 `config` 计算，避免后台异步更新缓存后导致同进程重复 `initialize()` 误报配置不一致。

### 5. Web 控制台前端设计

- **集中式参数元数据 (`frontend/src/config/sdkConfigSchema.ts`)**：
  - 用单一常量表定义全部 6 个模块、42 个配置项的：`key`、`label`、`type`（boolean/number）、`unit`、`defaultValue`、`min`、`max`、`step`、`description`（作用说明）、`recommendedRange`（建议取值范围）。
  - 表单渲染、前端校验规则、默认值还原、以及问号悬浮框内容全部由该元数据驱动，消除文档与校验逻辑漂移。
- **可复用点击式问号悬浮框 (`frontend/src/components/HelpPopover.vue`)**：
  - 每个字段标签旁渲染 `<button type="button" aria-label="查看参数说明">?</button>`。
  - 由父级 `SdkConfigView.vue` 维护单一 `activeHelpKey: Ref<string | null>`，保证**同一时间最多展开一个悬浮框**。
  - 监听 `document` 的点击事件（点击外部关闭）和 `keydown`（按 `Esc` 关闭），组件卸载时清理监听器。问号在每组表单内对齐，弹层占用控件列的横向空间，保留相邻问号的点击目标。
  - 悬浮框内按固定结构展示：
    1. **参数作用**：简洁中文说明；
    2. **建议取值**：推荐范围及调优提示；
    3. **允许范围与默认值**：如 `允许范围：0.50 ~ 0.98 | 默认值：0.90`。
- **导航与路由**：
  - 新增路由 `/apps/:appId/sdk-config`（`name: 'app-sdk-config'`，`meta: { requiresAuth: true, appContext: true }`）。
  - 在 `AppLayout.vue` 侧栏「应用管理/设置」分组旁加入「SDK 配置」入口，并在 `switchApp` 中支持在 SDK 配置页切换应用时停留在目标应用的 `app-sdk-config`。保存和恢复默认仅在发起请求的应用及页面加载代次仍然有效时更新表单、版本和权限。

### 6. 测试配置预设与发布

- 在 SDK 配置页顶部操作区提供「测试配置」按钮。具有应用编辑权限的用户在配置加载成功且无写入请求进行时可以点击。
- 在前端集中定义预设，由默认配置工厂创建新的完整配置对象，再覆盖下表中的测试值。点击即替换当前应用表单的全部 42 项值，包括此前未保存的修改和留空的 KOOM 阈值。显示「已填入测试配置，尚未发布」，保留已发布的版本号、更新时间和状态。
- 填入预设后可以继续编辑。点击「保存并发布」时通过现有范围与联动校验，使用现有 `PUT /api/v1/apps/{appId}/sdk-config` 提交当时的完整表单。填入预设不发起接口请求，切换应用时丢弃未发布的表单和提示。
- 服务端按普通应用级配置发布，客户端启动时后台拉取，成功缓存后的下一次冷启动生效。预设用于独立测试应用，发布覆盖当前应用的客户端。默认配置、后端接口和 Android 拉取协议沿用现有契约。

下表列出预设的完整参数。时间字段按毫秒写入配置。

| 模块 | 开关与设备采样率 | 间隔、阈值与批量设置 |
|---|---|---|
| `crash` | `enabled=true`，`nativeEnabled=true` | `uploadIntervalMillis=3000`，`batchSize=20` |
| `anr` | `enabled=true`，`uploadEnabled=true`，`sampleRate=1.0` | `uploadIntervalMillis=3000` |
| `jank` | `enabled=true`，`sampleRate=1.0`，`foregroundOnly=true`，`enableSyncSampling=true`，`enableAsyncSampling=true`，`enableJniHook=false`，`enableObjectAllocation=false`，`enableWakeup=false`，`enableRusage=false`，`enableStackCaptureStats=false` | `minSampleIntervalMillis=5`，`asyncSampleIntervalMillis=10`，`uploadIntervalMillis=3000` |
| `fps` | `enabled=true`，`sampleRate=1.0` | `snapshotIntervalMillis=1000`，`uploadIntervalMillis=3000`，`batchSize=20` |
| `memory` | `enabled=true`，`sampleRate=1.0` | `foregroundSamplingIntervalMillis=1000`，`backgroundSamplingIntervalMillis=5000`，`uploadIntervalMillis=3000`，`batchSize=20` |
| `memoryLeak` | `enabled=true`，`sampleRate=1.0`，`enableHprofDumpAnalysis=true` | `heapThreshold=0.75`，`threadThreshold=40`，`fdThreshold=150`，`maxOverThresholdCount=1`，`analysisMaxTimesPerVersion=3`，`analysisPeriodPerVersionMillis=3600000`，`loopIntervalMillis=1000` |

ANR 的 3 秒用于检查已采集报告的上报队列，系统 ANR 判定继续沿用原有机制。KOOM 的 1 秒用于内存压力轮询，Activity 泄漏重检继续沿用 KOOM 原有节奏。

## Risks / Trade-offs

- **[Risk] 服务端误配导致客户端下次冷启动崩溃** → 缓解：服务端保存时与客户端落盘前执行双重范围+联动校验；客户端启动读取缓存合并时若发生任何异常，自动记录日志并回退到宿主传入的本地 `PerformanceConfig`，保证永不阻塞或崩溃。
- **[Risk] KOOM 参数在低端机被调得过于激进（如 `heapThreshold` 调低或 `loopIntervalMillis` 过短）** → 缓解：服务端与客户端强制硬边界（`heapThreshold >= 0.5f`、`loopIntervalMillis >= 1000ms`），同时在 Web 控制台问号悬浮框中明确提示“建议取值范围”与过低风险。
- **[Risk] 仅使用按需独立模块接入（未通过 `performance-sdk` 聚合入口）的宿主无法自动拉取远程配置** → 缓解：明确当前远程配置拉取与缓存编排归属 `performance-sdk` 聚合入口；`MemoryLeakConfig` 与各模块 `sampleRate` 的参数能力本身属于各功能模块，独立接入方仍可自行构造传入。
- **[Risk] 大量客户端冷启动同时请求配置接口** → 缓解：使用 `ETag` + `If-None-Match` 返回轻量 `304`，单条主键查询 `app_sdk_config` 开销极低；且仅每次冷启动异步拉取一次，不做轮询。

## Migration Plan

1. **数据库迁移**：发布时 Flyway 自动执行 `V23__app_sdk_config.sql` 创建 `app_sdk_config` 表，不影响任何既有表与数据。
2. **向后兼容**：
   - 既有未升级 SDK 的客户端不会调用 `/ingest/v1/sdk-config`，行为完全不受影响。
   - 已升级 SDK 的客户端在服务端尚未配置该应用时收到 `customized = false`（`version = 0`），自动沿用宿主本地 `PerformanceConfig`。
3. **回滚策略**：
   - 如需临时停用线上远程覆盖，在控制台点击「恢复默认」即可让所有客户端在下次拉取后回落本地配置；
   - 如需代码回滚，前端移除入口、后端停用新控制器、客户端可将 `remoteConfigEnabled` 置为 `false`。
