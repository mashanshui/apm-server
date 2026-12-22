# Design

## Context

改版前的符号表管理页（`frontend/src/views/SymbolFilesView.vue`）以顶部 `mapping` / `SO` 两个标签直接展示 `GET /api/v1/apps/{appId}/symbols` 的扁平文件游标分页列表，且还原进度通过 `GET /api/v1/apps/{appId}/symbols/{symbolId}/crash-symbolication` 按单文件 ID 查询（背景和问题见 `proposal.md`）。

现有关键约束：
- 后端 [CrashSymbolicationWork](../../../../backend/src/main/java/com/shanshui/apmserver/crash/api/CrashSymbolicationWork.java) 已原生按 `(appId, appVersion)` 读取 JVM `progress` 与 Native `nativeProgress`，不依赖 `symbolId`。
- `appVersion` 校验规则允许 1～128 字符的非控制字符字面值（可能包含 `/`、`+`、空格），全仓所有模块均通过 query 参数而非 URL Path 传递 `appVersion`。
- 仓库开发规范要求过滤、聚合、排序与分页全部在数据库完成，禁止把应用全部符号记录加载到 Java 内存中再分组统计；且改动需用查询计划与合成数据验证性能边界。
- 项目处于初次开发阶段，不保留旧进度接口兼容性。

## Goals / Non-Goals

**Goals:**
- 在 PostgreSQL 侧实现按 `app_version` 分组的符号表总览聚合与稳定键集游标分页，杜绝同一版本被分页拆散。
- 用按 `appVersion` 的统一进度接口替代旧 `/{symbolId}/crash-symbolication` 接口，一次提供 JVM 与 Native 双进度。
- 将前端符号表管理重构为「版本总览页 -> 单版本详情页（独立二级页）+ 旧无版本记录清理页」，复用上传/冲突确认逻辑并保持 Crash/Native 深链无缝衔接。
- 压缩单版本明细行的视觉噪音，使单行可快速扫描且无需横向滚动。

**Non-Goals:**
- 不改变 mapping 校验、SO ZIP 解压/ELF 校验、冲突快照确认、文件租约回收或后台符号化调度逻辑。
- 不新增「整版本批量删除」能力，仍维持单文件 `expectedRevision` 条件软删除。
- 不支持总览页跨版本按 `buildId` 或 `elfBuildId` 搜索（该类精确查询保留在单版本详情页内）。
- 不改动 `mcp-server/` 或 `android/` 客户端协议。

## Decisions

### 1. 版本总览接口与 PostgreSQL 聚合分页设计
- **选择**：新增 `GET /api/v1/apps/{appId}/symbol-versions`，支持查询参数 `appVersion`（精确匹配）、`type`（`MAPPING` / `NATIVE_SO`）、`abi`（四类受支持 ABI）、`cursor`、`limit`（默认 50，最大 200）。
- **SQL 策略**：
  - 在 PostgreSQL 中对 `app_symbol_file`（`app_id = :appId AND deleted_at IS NULL AND app_version IS NOT NULL`）按 `app_version` 执行 `GROUP BY`，使用条件聚合统计：
    - `hasDefaultMapping`: `BOOL_OR(symbol_type = 'MAPPING' AND build_id IS NULL)`
    - `buildMappingCount`: `COUNT(*) FILTER (WHERE symbol_type = 'MAPPING' AND build_id IS NOT NULL)`
    - `mappingCount`: `COUNT(*) FILTER (WHERE symbol_type = 'MAPPING')`
    - `nativeSoCount`: `COUNT(*) FILTER (WHERE symbol_type = 'NATIVE_SO')`
    - `nativeAbis`: `ARRAY_AGG(DISTINCT native_abi ORDER BY native_abi) FILTER (WHERE symbol_type = 'NATIVE_SO')`
    - `latestUpdatedAt`: `MAX(updated_at)`
  - **`type` 与 `abi` 筛选放在 `HAVING` 而非 `WHERE`**（如 `BOOL_OR(symbol_type = 'NATIVE_SO')`、`BOOL_OR(native_abi = :abi)`；当 `type = 'MAPPING'` 与 `abi` 同时提供时返回 `400 SYMBOL_TYPE_MISMATCH`）。这样筛选「含 SO 的版本」时，返回的版本卡片仍展示该版本真实的 `mapping` 覆盖情况，避免误导。
  - **稳定键集分页**：按 `MAX(updated_at) DESC, app_version DESC` 排序，游标绑定 `(appId, appVersion, type, abi)` 筛选摘要及末行的 `(latestUpdatedAtEpochMicros, lastAppVersion)`，在 `HAVING` 中通过 `(MAX(updated_at) < :afterTime OR (MAX(updated_at) = :afterTime AND app_version < :afterVersion))` 推进并取 `limit + 1` 行判断 `nextCursor`。
  - **旧无版本计数**：同响应返回 `legacyUnversionedCount`（对 `app_id = :appId AND deleted_at IS NULL AND app_version IS NULL` 执行轻量 `COUNT(*)`）。
- **索引迁移（`V24__symbol_version_summary_index.sql`）**：
  - 新增部分索引 `app_symbol_file_version_summary_idx ON app_symbol_file (app_id, app_version, updated_at DESC) WHERE deleted_at IS NULL AND app_version IS NOT NULL`，支撑单应用按版本分组聚合与单版本精准查询。
  - 新增部分索引 `app_symbol_file_legacy_unversioned_idx ON app_symbol_file (app_id, updated_at DESC, symbol_id DESC) WHERE deleted_at IS NULL AND app_version IS NULL`，支撑旧无版本计数与分页清理。
- **替代方案**：在前端拉取扁平文件列表后按版本分组。被否决，因为单版本数十个 SO 会跨页截断、统计失真，且无法同时展示同版本的 mapping 与 SO 覆盖。

### 2. 按版本双进度接口替代旧单文件进度接口
- **选择**：新增 `GET /api/v1/apps/{appId}/symbol-versions/progress?appVersion=...`，校验 `appVersion`（1～128 非控制字符、无首尾空白）及应用成员查看权限，调用 `CrashSymbolicationWork.progress(appId, appVersion)` 与 `nativeProgress(appId, appVersion)`，返回：
  ```json
  {
    "appVersion": "1.1",
    "jvm": { "state": "idle", "succeededCount": 0, "failedCount": 0, "updatedAt": null, "errorCategory": null },
    "native": { "crashKind": "native", "state": "idle", "publishedCount": 0, "failedUnitCount": 0, "updatedAt": null, "errorCategory": null }
  }
  ```
  同时移除旧接口 `GET /api/v1/apps/{appId}/symbols/{symbolId}/crash-symbolication` 与对应服务方法。
- **理由**：进度在领域模型上本就属于 `(appId, appVersion, crashKind)`；直接按版本查询可一次展示双进度，且不因删除某个文件导致进度查询 404，也彻底消除了「旧无版本记录误查进度」路径。

### 3. 明细接口补充旧无版本筛选参数
- **选择**：在现有 `GET /api/v1/apps/{appId}/symbols` 上新增可选布尔参数 `unversioned`（默认 `false`）。
- 当 `unversioned=true` 时，数据库强制条件 `app_version IS NULL AND symbol_type = 'MAPPING'`；若同时提供 `appVersion`、`type=NATIVE_SO`、`mappingScope`、`abi` 或 `elfBuildId` 则返回 `400 SYMBOL_TYPE_MISMATCH`。游标绑定摘要包含 `unversioned` 标记。
- **理由**：避免旧记录清理页混入有版本文件，同时完全复用既有数据库分页与权限校验机制。

### 4. 前端路由、组件拆分与状态边界
- **路由结构**（[router/index.ts](../../../../frontend/src/router/index.ts)）：
  - `/apps/:appId/symbols`（`name: 'app-symbols'`）-> `SymbolVersionsView.vue`（版本总览页；若路由携带 `query.appVersion`，自动跳转至 `app-symbol-version` 并透传 `type / buildId / targetAbi / targetElfBuildId`，保障 Crash/Native 详情页所有既有 `RouterLink` 无需破坏即可直达单版本并预填弹窗）。
  - `/apps/:appId/symbols/version`（`name: 'app-symbol-version'`，读取 `query.appVersion`）-> `SymbolVersionDetailView.vue`（单版本详情页；若缺少合法 `appVersion` 查询参数则给出明确提示并返回总览页）。
  - `/apps/:appId/symbols/legacy`（`name: 'app-symbols-legacy'`）-> `SymbolLegacyView.vue`（旧无版本 mapping 清理页，展示告警说明、文件列表与条件删除）。
- **共享上传组件**：将现有上传 `<dialog>`、mapping 冲突 SHA-256 核对与 SO 整批冲突快照确认逻辑抽离为 `SymbolUploadDialog.vue`，支持传入默认 `symbolType`、`appVersion`、`buildId`、`targetAbi`、`targetElfBuildId` 以及是否锁定版本号，由总览页与单版本详情页共用。
- **进度拉取策略**：
  - 进入单版本详情页时调用一次 `symbolApi.versionProgress(appId, appVersion)` 渲染当前 JVM + Native 状态，**默认不启动轮询**。
  - 仅在刚完成上传/替换，或用户主动点击「刷新进度」且 JVM 或 Native 任一状态处于 `queued / running / retry_wait` 时，启动单一有界轮询器（5 秒间隔、5 分钟上限）；当两者均离开活跃态、离开页面、切换版本或认证失效时立即中止并清理。
- **导航与会话隔离**：
  - [AppLayout.vue](../../../../frontend/src/components/AppLayout.vue) 中 `symbolsActive` 匹配 `['app-symbols', 'app-symbol-version', 'app-symbols-legacy']`；切换应用时统一跳回目标应用的 `app-symbols`，清除当前应用列表、进度与弹窗状态。
  - 所有符号页面延续 `apm:auth-expired` 与 `session.isAuthenticated` 监听，认证失效时立刻中止在途请求并清空数据。

## Risks / Trade-offs

- **[Risk] 版本数增长后 `GROUP BY app_version` 扫描成本上升** → 通过 `V24` 部分索引 `app_symbol_file_version_summary_idx(app_id, app_version, updated_at DESC)` 将扫描限定在单应用活动行，并通过合成大样本（多版本 × 多 SO）测试与 PostgreSQL `EXPLAIN` 验证查询计划与延迟边界。
- **[Risk] 游标时间戳精度差异导致翻页重复或遗漏** → 游标按 PostgreSQL 微秒精度（`Instant` 的 epoch 秒 + 微秒，与 PostgreSQL `TIMESTAMPTZ` 6 位小数精度一致）编码，并结合 `app_version` 作为第二确定性排序键；筛选变化或非法游标统一返回 `400 INVALID_CURSOR`。
- **[Risk] 移除旧进度接口导致既有测试与前端调用失效** → 同步更新后端集成测试（`SymbolApiIntegrationTests`、`VersionedSymbolsHttpTests`）和前端 API/视图测试；已核对全仓无 MCP 或 Android 调用方。
- **[Risk] Crash/Native 详情页旧深链行为变化** → 在 `/apps/:appId/symbols` 入口检测 `query.appVersion` 后 `router.replace` 到 `app-symbol-version` 并保留全部预填参数，保持所有既有跳转入口零改动可用。

## Migration Plan

1. 执行 Flyway `V24__symbol_version_summary_index.sql`（纯新增部分索引，不改表结构与既有数据，无数据迁移风险）。
2. 同步发布后端新接口（版本总览分页、按版本双进度、旧无版本筛选）与重构后的前端构建产物；由于移除了旧进度端点，前后端需成对发布。
3. 回退时可回退应用容器镜像（`V24` 索引对旧版本代码无破坏性影响）。
