# Android 符号表管理 API

管理接口以应用版本隔离 mapping 与 SO，只返回元数据，不提供文件下载。事件上报的 buildId 仍必填；网页 mapping 登记可省略 buildId 表示版本默认，而构建插件受限上传必须提供非空 buildId。客户端构建自动上传与网页接入步骤见[符号接入](../client-integration/symbol-mapping.md)，内部恢复与预算见[后端实现](../../backend/docs/knowledge-base/symbol-mapping.md)。以下描述工作树实现，部署状态以[平台状态](../knowledge-base/00-当前实现与验证边界.md)为准。

## 权限与身份

- **网页管理路由（`/api/v1/apps/{appId}/symbol*`）**：版本总览、文件列表与版本进度允许应用成员查看；mapping 上传、版本默认 mapping 登记、条件替换、SO 批次确认替换与删除要求网页 Session、CSRF 和 `OWNER`/`ADMIN`。SO 批次 CSRF 只接受 `X-XSRF-TOKEN` 请求头，禁止通过 multipart 参数补交。App Key 和查询 Bearer 不能访问网页管理路由。
- **构建自动上传受限路由（`/ingest/v1/symbols`、`/ingest/v1/symbols/native-batches`）**：采用无状态 `X-App-Key` 请求头 + multipart `packageName` 绑定包名校验，免 Session/CSRF。权限严格收紧为**仅允许新建与同内容幂等上传**，mapping 强制必填非空 `buildId`（禁止写入版本默认 mapping），SO 禁止携带 `buildId` 及任何覆盖确认/目标限定参数，且不提供查询、替换覆盖或删除权限。查询 Bearer 不能调用构建上传路由。

首次登记 mapping、SO 批次上传与进度查询必填 `appVersion`，列表筛选可省略。提供时长度为 1～128 个 UTF-16 代码单元；非空 mapping buildId 为 1～256 个 UTF-16 代码单元。均保留原文字面值，拒绝控制字符、首尾空白，不裁剪、截断或解释语义版本。网页上传时 mapping buildId 省略、null 或纯空白表示版本默认，非空表示构建专用；构建上传时省略、null 或纯空白一律拒绝。

| 类型 | 活动身份 | 选择或管理规则 |
|---|---|---|
| MAPPING 默认 | appId、appVersion、buildId=null | 事件自身构建专用登记不存在时使用 |
| MAPPING 专用 | appId、appVersion、非空 buildId | 同版本专用优先；不可读时返回存储失败，不回退默认 |
| NATIVE_SO | appId、appVersion、ABI、完整 ELF Build ID | 身份取自 ELF；不接受应用 buildId，上传登记后台还原工作 |

旧无版本 mapping 保留 symbolId、文件和审计，列表 appVersion/mappingScope 为 null，不能匹配新版事件或查询进度；必须指定明确版本重新上传，不按文件名或遥测推导版本。旧登记仍可条件删除。

## 版本总览

`GET /api/v1/apps/{appId}/symbol-versions?type=NATIVE_SO&abi=arm64-v8a&limit=50`

有活动文件的版本各占一行，先按最近更新时间降序，再按版本文本降序排列。可选 `appVersion` 精确匹配版本，`type` 可选 `MAPPING` 或 `NATIVE_SO`，`abi` 可选 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`。类型与架构只决定版本是否入选。例如查询 arm64-v8a 时，仍返回该版本的全部 mapping 和其他 ABI 的 SO 统计。

```json
{
  "appId": "00000000-0000-4000-8000-000000000001",
  "items": [{
    "appVersion": "2.0",
    "hasDefaultMapping": true,
    "buildMappingCount": 1,
    "mappingCount": 2,
    "nativeSoCount": 3,
    "nativeAbis": ["arm64-v8a", "x86_64"],
    "latestUpdatedAt": "2026-12-20T05:30:00Z"
  }],
  "legacyUnversionedCount": 1,
  "nextCursor": null
}
```

`mappingCount` 包括默认和构建专用文件，`buildMappingCount` 只计专用文件。`nativeAbis` 去重并排序，无 SO 时为空数组。`legacyUnversionedCount` 统计整个应用的活动旧记录，不受版本筛选或分页影响，旧记录不进入 `items`。

`limit` 默认 50，范围 1～200。翻页将上一页的 `nextCursor` 原样传入 `cursor`，返回 null 表示末页。游标格式非法或应用、版本、类型、ABI 与原查询不一致返回 `400 INVALID_CURSOR`。无效类型或 MAPPING 同时指定 ABI 返回 `400 SYMBOL_TYPE_MISMATCH`。版本格式、ABI 或分页大小非法分别返回 400 和 `INVALID_APP_VERSION`、`INVALID_ABI`、`INVALID_LIMIT`。

## 列表与元数据

`GET /api/v1/apps/{appId}/symbols`

| 参数 | 含义 |
|---|---|
| type | 可选 MAPPING / NATIVE_SO |
| appVersion | 可选精确版本 |
| mappingScope | 可选 default / build；只适用于 mapping |
| buildId | 按构建精确筛选 mapping，可用于有构建值的旧记录 |
| unversioned | 传 true 时只取无版本的活动 mapping，省略或 false 时不增加此限制 |
| abi、elfBuildId | 可选 SO 模块筛选；ELF ID 为完整小写十六进制 |
| limit、cursor | 默认 50、最大 200；cursor 使用响应原值 |

清理页使用 `GET /api/v1/apps/{appId}/symbols?unversioned=true`。此时与 `appVersion`、`type=NATIVE_SO`、`mappingScope`、`abi`、`elfBuildId` 互斥，冲突返回 `400 SYMBOL_TYPE_MISMATCH`。游标绑定该标记，切换条件时从首页重新请求。

默认范围与 buildId 同时提供、SO 类型带应用构建/mappingScope、mapping 类型带 SO 字段均返回 400。过滤、排序和分页在 PostgreSQL 执行。按 `updatedAt DESC,symbolId DESC` 排序，游标绑定应用和完整筛选；筛选变化、游标失效或删除返回 `400 INVALID_CURSOR`，不能静默重回第一页。

```json
{
  "appId": "00000000-0000-4000-8000-000000000001",
  "items": [{
    "symbolId": "00000000-0000-4000-8000-000000000002",
    "appId": "00000000-0000-4000-8000-000000000001",
    "type": "MAPPING",
    "appVersion": "2.0",
    "mappingScope": "default",
    "buildId": null,
    "abi": null,
    "elfBuildId": null,
    "hasFunctionSymbols": null,
    "hasDebugInfo": null,
    "hasDebugLine": null,
    "revision": 1,
    "originalFilename": "mapping.txt",
    "sizeBytes": 1234,
    "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    "uploadedBy": "00000000-0000-4000-8000-000000000003",
    "uploadSource": "WEB",
    "uploadedAt": "2026-11-11T00:00:00Z",
    "updatedAt": "2026-11-11T00:00:00Z"
  }],
  "nextCursor": null
}
```

SO 的 mappingScope/buildId 为 null；abi/elfBuildId 和三个检测布尔值非空。检测到函数符号、调试信息或行信息是文件事实，不保证每帧可还原。revision 是文件修订号，不是应用版本。`uploadSource` 区分上传来源：`WEB` 表示网页用户上传（此时 `uploadedBy` 为操作用户 UUID），`BUILD_PLUGIN` 表示构建插件自动上传（此时 `uploadedBy` 为 `null`，不伪造平台用户标识）。网页管理员后续替换构建自动上传的记录时，当前记录的 `uploadSource` 切换为 `WEB` 并记录真实操作者，变更审计按来源分别落库。

## mapping 上传与替换

`POST /api/v1/apps/{appId}/symbols`，multipart：`appVersion`、`file` 必填，`buildId` 选填。只接受通过官方 R8 校验的文本 mapping，业务上限 32 MiB。

```bash
# 版本默认：省略 buildId；实际会话与 CSRF 值由当前登录浏览器提供。
curl -b '<会话 Cookie>' -H 'X-XSRF-TOKEN: <CSRF 值>' \
  -F 'appVersion=2.0' -F 'file=@mapping.txt;type=text/plain' \
  'http://localhost/api/v1/apps/<appId>/symbols'
# 构建专用：在同一个请求中增加 -F 'buildId=release-A'。
```

首次创建返回 201；同一身份相同 SHA-256 返回 200，不增加 revision 或审计。不同内容返回 `409 SYMBOL_CONFLICT`，`errors[0]` 提供当前记录。

`PUT /api/v1/apps/{appId}/symbols/{symbolId}` 只替换有版本 mapping，multipart 提供 `file` 和正整数 `expectedRevision`。版本、类型和构建身份不可原位修改。修订不一致返回 `409 SYMBOL_VERSION_CONFLICT`；同内容仍校验修订，成功不增审计，不同内容原子增加修订。SO 必须走完整批次确认，旧无版本登记应重新上传。

mapping 元数据、审计和版本工作在同一事务提交；上传不等待历史事件还原。数据库提交确认未知时返回可重试 503，保留可能已引用文件；用相同版本、登记构建和字节执行普通上传对账。

## SO ZIP 批次

`POST /api/v1/apps/{appId}/symbols/native-batches`，multipart：

| part | 必填 | 说明 |
|---|---:|---|
| appVersion | 是 | 发布归属版本 |
| file | 是 | 包含 `.so`、`.so.sym` 或 `.so.dbg` ELF 符号文件的普通单卷 ZIP；可直接上传 AGP 的 `native-debug-symbols.zip` |
| targetAbi、targetElfBuildId | 否 | 必须成对；归档必须包含该准确模块 |
| expectedEntries | 否 | 确认用 JSON 数组，必须包含全部实际候选身份 |

禁止 buildId part。支持 armeabi-v7a、arm64-v8a、x86、x86_64，完整 GNU Build ID 为 1～64 字节。归档可混合 `.so`、`.so.sym`、`.so.dbg` 并包含 ABI 子目录；仅凭后缀不能证明符号内容或源码行号。候选文件名只保留最后一段作为显示名，最多 255 个 Unicode 码点；任一候选超长返回 `422 INVALID_SYMBOL_ARCHIVE` 并拒绝整批，不截断或因身份重复而跳过校验。至少具有已定义函数符号或非空调试段；仅 dynsym 不接受。文件名、目录不决定实际 ABI/身份。同身份同原始文件摘要合并，不同摘要拒绝整批。

首次请求仅允许新建及同内容幂等。任一不同内容返回 `409 SYMBOL_BATCH_CONFLICT`，标准 `errors` 数组提供全部候选快照，每项包含 abi、elfBuildId、incomingSha256、current；current=null 表示当时不存在。整批不产生部分修改。

确认时重传原 ZIP，每项预期现有 symbolId/revision 或明确为空：

```json
[
  {"abi":"arm64-v8a","elfBuildId":"aabb","symbolId":"00000000-0000-4000-8000-000000000002","revision":1},
  {"abi":"x86","elfBuildId":"ccdd","symbolId":null,"revision":null}
]
```

实际候选与确认集合必须完全相同；重复、漏项、多项、非法修订返回 400。已存在行和预期不存在项均在同一版本事务锁内核对；身份或修订变化使整批 409。确认过期时，即使当前内容相同仍不能充当覆盖授权。提交确认未知应普通重传原 ZIP 对账；同内容返回幂等成功，不带过期确认。

成功响应为 `{items,createdCount,replacedCount,unchangedCount}`，含新建项返回 201，其余返回 200。工作树中 SO 批次在同一事务登记 Native 工作，不登记 JVM 工作；后台异步处理候选事件，上传不会同步改变事件。文件全部通过校验后才发布到 UUID 受控键，原 ZIP 不保留。

## 构建插件自动上传（受限入口）

面向 Android Gradle 构建插件的无状态受限上传接口，沿用应用上报凭据 `X-App-Key`，响应统一设置 `Cache-Control: no-store, private`：

| 方法与路径 | multipart 必填字段 | 禁止字段与约束 | 成功响应 |
|---|---|---|---|
| `POST /ingest/v1/symbols` | `packageName`、`appVersion`、`buildId`、`file` | `buildId` 必填非空（禁止写入版本默认 mapping）；`file` 须通过官方 R8 校验（上限 32 MiB）；仅新建或同 SHA-256 幂等 | `201 Created`（首次创建）或 `200 OK`（同内容幂等），返回 `SymbolFileMetadata`（`uploadSource="BUILD_PLUGIN"`、`uploadedBy=null`） |
| `POST /ingest/v1/symbols/native-batches` | `packageName`、`appVersion`、`file` | 显式拒绝 `buildId`、`expectedEntries`、`targetAbi`、`targetElfBuildId`（返回 `400 SYMBOL_TYPE_MISMATCH`）；沿用 SO 单并发、60 秒期限与 ELF/ZIP 预算；仅新建或同内容幂等 | `201 Created`（`createdCount > 0`）或 `200 OK`（全部同内容幂等），返回 `{items,createdCount,replacedCount,unchangedCount}` |

```bash
# 构建上传 R8 mapping（真实 X-App-Key 由构建环境注入，禁止写入源码或日志）
curl -H 'X-App-Key: <应用 App Key>' \
  -F 'packageName=com.example.app' -F 'appVersion=2.0' -F 'buildId=2.0-1-20261226120000000-a1b2c3d4' \
  -F 'file=@mapping.txt;type=text/plain' \
  'http://localhost/ingest/v1/symbols'

# 构建上传 AGP native-debug-symbols.zip（不附带 buildId）
curl -H 'X-App-Key: <应用 App Key>' \
  -F 'packageName=com.example.app' -F 'appVersion=2.0' \
  -F 'file=@native-debug-symbols.zip;type=application/zip' \
  'http://localhost/ingest/v1/symbols/native-batches'
```

关键边界：

- **鉴权与包名核对**：缺失或无效 `X-App-Key` 返回 `401`；其中 `POST /ingest/v1/symbols/native-batches` 在取得单并发接收许可和解析 multipart 正文前即完成 `X-App-Key` 校验，避免非法凭据占用并发槽位或暂存空间。缺失或空白 `packageName` 返回 `400 INVALID_PACKAGE_NAME`，与 `X-App-Key` 绑定包名不一致返回 `403 PACKAGE_NAME_MISMATCH`。
- **禁止静默覆盖**：mapping 省略或空白 `buildId` 返回 `400 INVALID_BUILD_ID`；与已有活动记录内容不同时分别返回 `409 SYMBOL_CONFLICT`（mapping）或 `409 SYMBOL_BATCH_CONFLICT`（SO，整批零写入），需由应用管理员在网页控制台核对替换，或在构建侧为新包使用独立 `buildId`。
- **后台唤醒与审计**：首次创建和同内容幂等重试复用既有事务落库与版本后台符号化唤醒（mapping 唤醒 JVM 与 Native，SO 仅唤醒 Native），元数据与审计记录 `upload_source`/`actor_source = BUILD_PLUGIN` 且操作者为空。

## 接收与资源边界

网页路由 `POST /api/v1/apps/{appId}/symbols/native-batches` 与构建路由 `POST /ingest/v1/symbols/native-batches` 共用同一套 SO 接收治理：单实例并发 1，不排队；接收许可在 multipart 解析前取得，覆盖暂存、解析、事务和清理。繁忙或磁盘不足返回可重试 503（含 `Retry-After: 30`）。获得许可后总期限 60 秒，每次流读取和校验循环检查；单次底层阻塞由 Servlet/代理读取超时保护，不承诺任意时刻强制终止文件系统 I/O。

| 预算 | 上限 |
|---|---:|
| 压缩 ZIP / multipart 请求 | 256 / 260 MiB |
| SO 单文件 / 实际解压总量 | 128 / 512 MiB |
| 归档条目 / SO 模块身份 | 256 / 128 |
| 中央目录 / 路径 UTF-8 长度 | 1 MiB / 1024 字节 |
| 路径深度 | 8 |
| multipart 文本字段 / part 头 | 64 KiB / 8 KiB |

拒绝 ZIP64、多卷、加密、穿越、绝对路径、反斜杠、链接、特殊文件、重复路径、嵌套归档、CRC 或长度不符。目录、普通 `__MACOSX/` 辅助文件和 `.DS_Store` 可忽略，但仍计入实际解压预算。任一候选不合法或没有 SO，整批失败。应用接收至少预留 768 MiB 暂存空间，另需为已保存文件、数据库和代理运行预留容量。

## 删除与版本进度

`DELETE /api/v1/apps/{appId}/symbols/{symbolId}?expectedRevision=1`：mapping、SO、旧登记均可条件软删除，成功 204。过期修订 409；未知、已删除或不属于应用的记录 404。审计和历史成功来源保留；重新上传建立新 symbolId。工作树中有版本 mapping 唤醒 JVM 和 Native，SO 只唤醒 Native，旧无版本登记不唤醒。旧文件在最后一个在途租约退出后回收。

进度按应用版本查询。旧的单文件进度接口已移除，前后端须配套发布。

`GET /api/v1/apps/{appId}/symbol-versions/progress?appVersion=2.0`

应用成员可查询。版本通过查询参数传递，按原值编码，例如 `1.1/beta+2` 传为 `1.1%2Fbeta%2B2`。缺少或非法版本返回 400。查询不依赖某个活动文件，删除文件后仍可查询该版本。无版本旧登记不能作为进度查询依据。

```json
{
  "appVersion": "2.0",
  "jvm": { "state": "idle", "succeededCount": 6, "failedCount": 0, "updatedAt": "2026-12-20T05:30:00Z", "errorCategory": null },
  "native": { "crashKind": "native", "state": "running", "publishedCount": 4, "failedUnitCount": 1, "updatedAt": "2026-12-20T05:31:00Z", "errorCategory": null }
}
```

同版本文件共享本轮计数。JVM 的 `succeededCount` 统计首次成功发布已确认的事件，`failedCount` 统计失败尝试。Native 的 `publishedCount` 统计已确认的状态更新，同一事件可计多次，`failedUnitCount` 统计确认新增的失败处理单元。两组进度分别返回更新时间和错误类别，两字段可为空。

两类任务都有 `queued`、`running`、`retry_wait`、`idle` 状态。等待材料时 JVM 为 `waiting_mapping`，Native 为 `waiting_symbols`。空闲不证明历史事件已全部成功，迟到事件仍可触发新一轮。总览与进度响应均设置 `Cache-Control: no-store, private`。

## 生效与错误

JVM 先持久化原始材料，后台按版本筛选并逐构建选择实际 mapping。专用不存在才用同版本默认，禁止猜测其他构建、其他版本、SO 或旧无版本登记。失败按实际 symbolId/revision 与退避判断重试；成功 publication 固定原字节与来源，替换、删除和重启不重新计算成功。Jank 使用 processor 1.0.4，在同一 ZIP 预检版本并核对回调、最终报告，上传时固定文件；已存事件不回算。Native 主栈使用 SO 异步还原；关联 Java 栈独立使用版本化 mapping。详见[Crash API](crash-api.md)与[Jank 产物 API](stack-artifact-api.md)。

常见错误：身份/筛选/确认非法或构建上传缺少 `packageName`/`buildId` 为 400（`INVALID_PACKAGE_NAME`、`INVALID_BUILD_ID`、`SYMBOL_TYPE_MISMATCH` 等）；无效 `X-App-Key` 为 401；构建上传包名不匹配为 `403 PACKAGE_NAME_MISMATCH`；无效 mapping、SO、归档及目标不符为 422；字节超限为 413；不同内容及修订冲突为 409；存储/磁盘/并发暂不可用为可重试 503。SO 细分类别包括 INVALID_SO、UNSUPPORTED_SO_FORMAT、SO_BUILD_ID_MISSING、SO_SYMBOLS_MISSING、SO_TARGET_MISMATCH、SO_ARCHIVE_IDENTITY_CONFLICT、INVALID_SYMBOL_CONFIRMATION。SO 正文接收后的解压、ELF 检查、摘要读取或清理发生超时、中断、磁盘 I/O 故障时，同样返回 `503 SYMBOL_STORE_UNAVAILABLE`、`retryable=true` 和 `Retry-After: 30`；普通格式错误仍为 422，字节超限仍为 413。提交已完成但清理失败时保留已引用文件，可用相同版本及原 ZIP 普通重传对账，不带旧确认快照。错误不返回路径、文件内容或底层堆栈。上传校验不能证明 mapping 与 APK 一致，上传前应核对真实构建产物。
