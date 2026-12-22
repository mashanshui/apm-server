# Proposal

## Why

当前符号表管理页将 `mapping` 与 `SO` 拆成两个平铺文件列表，同一应用版本的大量 SO 文件会反复重复展示版本号、ABI、更新时间和版本级「查看进度」操作，单行信息过密且跨页易将同一版本拆散，难以快速核对单个发布版本的符号完整度与后台还原状态。按应用版本重构为「版本总览 -> 单版本详情」两层视图，并补齐数据库侧版本聚合与按版本进度接口，可显著提升版本级排查和管理效率。

## What Changes

- **新增数据库侧版本聚合分页接口**：新增 `GET /api/v1/apps/{appId}/symbol-versions`，在 PostgreSQL 中按 `app_version` 分组统计每个版本的默认/专用 mapping 覆盖、SO 数量、已覆盖 ABI 与最近更新时间，支持按应用版本、符号类型与 ABI 筛选及键集游标分页，并返回当前应用的旧无版本记录数量（`legacyUnversionedCount`）。
- **新增按版本双进度接口并移除旧单文件进度接口（BREAKING）**：新增 `GET /api/v1/apps/{appId}/symbol-versions/progress?appVersion=...`，一次性返回该应用版本的 JVM 与 Native 后台还原进度；移除旧的 `GET /api/v1/apps/{appId}/symbols/{symbolId}/crash-symbolication` 端点。
- **补充旧无版本 mapping 的数据库筛选能力**：在 `GET /api/v1/apps/{appId}/symbols` 上增加 `unversioned=true` 过滤条件，用于精确分页查询历史无版本 mapping 记录，支持独立清理视图。
- **重构前端符号表管理为两层独立页面**：
  - 版本总览页（`/apps/:appId/symbols`）：展示版本汇总表格、版本号/类型/ABI 筛选、旧无版本记录提醒入口及全局上传弹窗；兼容 Crash/Native 详情页带 `appVersion` 的深链并直接进入对应单版本详情。
  - 单版本详情页（`/apps/:appId/symbols/version?appVersion=...`）：顶部集中展示该版本的 JVM + Native 覆盖摘要与还原进度（进入时加载一次，上传或手动刷新且处于活动态时启动有界轮询），下方通过内嵌 `mapping` / `SO` 标签和紧凑表格管理文件（SO 能力以紧凑徽章展示、ELF Build ID 单行截断并支持复制、文件详情收进展开项），保留单文件条件删除与版本预填上传。
  - 旧无版本清理页（`/apps/:appId/symbols/legacy`）：在存在旧无版本记录时提供独立查看与条件删除入口，提示按明确版本重新上传。
- **新增 PostgreSQL 部分索引**：为版本聚合分页和旧无版本统计增加受控迁移（`V24`），并补充查询计划与性能边界验证。

## Capabilities

### New Capabilities

（无新增独立能力，全部属于已有 `application-symbol-management` 能力的演进。）

### Modified Capabilities

- `application-symbol-management`: 网页管理列表调整为「版本聚合总览 + 单版本详情」两层能力，新增数据库侧版本聚合分页与旧无版本精确筛选，并将后台还原进度查询由按单文件 `symbolId` 切换为按 `appVersion` 统一返回 JVM 与 Native 双进度。

## Impact

- **后端**：`backend/src/main/java/com/shanshui/apmserver/symbol/`（`SymbolController`、`SymbolManagementService`、`SymbolFileRepository` 及 API DTO）、新增 Flyway 迁移 `V24`、更新符号表集成与 HTTP 测试及性能测试。
- **前端**：`frontend/src/router/index.ts`、`frontend/src/components/AppLayout.vue`、`frontend/src/api/symbolApi.ts`、`frontend/src/types/symbol.ts`，拆分/重构符号表视图组件（版本总览页、单版本详情页、旧记录页、共享上传弹窗）及对应 Vitest 单元测试。
- **其他端**：`mcp-server/` 与 `android/` 不调用符号表管理或进度接口，不受本次变更影响；公开 API 文档与知识库在变更归档后由 `knowledge-sync` 同步。
