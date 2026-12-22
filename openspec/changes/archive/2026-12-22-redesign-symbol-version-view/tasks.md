# Tasks

## 1. 数据库迁移与后端版本聚合能力

- [x] 1.1 新增 Flyway 迁移 `backend/src/main/resources/db/migration/V24__symbol_version_summary_index.sql`，为按版本聚合分页和旧无版本统计/分页创建部分索引，并通过后端迁移测试验证 PostgreSQL 迁移成功且索引生效
- [x] 1.2 在 `symbol` 模块新增版本总览公开 DTO（如 `SymbolVersionSummary`、`SymbolVersionPage`、`SymbolVersionProgress`）以及数据库侧聚合查询方法，在 PostgreSQL 内完成按 `app_version` 的条件聚合、`HAVING` 筛选（`appVersion` / `type` / `abi`）、稳定键集分页（`MAX(updated_at) DESC, app_version DESC`）与 `legacyUnversionedCount` 统计，并通过单元测试与 PostgreSQL 集成测试验证分组完整度、游标绑定及冲突校验
- [x] 1.3 为 `GET /api/v1/apps/{appId}/symbols` 增加 `unversioned` 过滤参数并在数据库侧限定 `app_version IS NULL AND symbol_type = 'MAPPING'`（校验互斥筛选与游标绑定），同时新增 `GET /api/v1/apps/{appId}/symbol-versions` 与 `GET /api/v1/apps/{appId}/symbol-versions/progress?appVersion=...`，移除旧 `GET /api/v1/apps/{appId}/symbols/{symbolId}/crash-symbolication` 端点；更新 `SymbolApiIntegrationTests`、`VersionedSymbolsHttpTests` 并执行 `bash backend/gradlew -p backend test` 验证全部相关测试通过
- [x] 1.4 在符号性能测试中补充多版本多 SO 合成数据下的 `symbol-versions` 聚合分页查询与 PostgreSQL `EXPLAIN` 验证，确认执行计划命中索引且响应在性能边界内

## 2. 前端接口层、路由与共享上传弹窗

- [x] 2.1 更新 `frontend/src/types/symbol.ts` 与 `frontend/src/api/symbolApi.ts`，新增 `listVersions`、`versionProgress`、明细 `unversioned` 参数及严格响应格式校验，移除旧单文件 `progress` 调用，并更新 `frontend/src/api/symbolApi.test.ts` 验证请求参数、编码与协议校验通过
- [x] 2.2 更新 `frontend/src/router/index.ts` 与 `frontend/src/components/AppLayout.vue`，注册 `/apps/:appId/symbols`（版本总览）、`/apps/:appId/symbols/version`（单版本详情）与 `/apps/:appId/symbols/legacy`（旧无版本清理）路由，侧栏高亮覆盖三个符号表路由并在切换应用时统一回到目标应用的 `app-symbols`；补充 `AppLayout.test.ts` 路由高亮与应用切换断言并验证通过
- [x] 2.3 抽取共享组件 `frontend/src/components/SymbolUploadDialog.vue`，封装 mapping 单文件上传/SHA-256 冲突替换与 SO ZIP 原子批次上传/全批快照确认，支持外部预填 `symbolType`、`appVersion`、`buildId`、`targetAbi`、`targetElfBuildId` 并反馈上传结果；编写组件测试验证上传、冲突确认、取消与会话失效清理逻辑

## 3. 前端版本总览页、单版本详情页与旧记录清理页

- [x] 3.1 实现版本总览页 `frontend/src/views/SymbolVersionsView.vue`（替代原平铺入口），提供版本号/符号类型/ABI 筛选、版本汇总表格（mapping 覆盖、SO 数量与 ABI 徽章、最近更新时间、进入管理）、分页加载、旧无版本记录顶部提示入口与全局上传按钮；兼容既有 `?appVersion=...` 深链并自动重定向到单版本详情页；编写组件测试验证筛选、分页、深链重定向、只读权限与认证失效清理
- [x] 3.2 实现独立二级单版本详情页 `frontend/src/views/SymbolVersionDetailView.vue`，包含面包屑导航、JVM + Native 双进度概览卡片（进入时拉取一次；上传/替换或手动刷新且处于活跃状态时启动 5 秒/5 分钟有界轮询）、内嵌 `mapping` / `SO` 标签与对应筛选、紧凑文件列表（SO 能力徽章、ELF Build ID 单行截断与一键复制、文件详情展开、单文件条件删除）以及预填当前版本的上传入口；编写组件测试验证双进度轮询生命周期、复制行为、删除刷新、缺失版本参数提示与会话失效中止
- [x] 3.3 实现旧无版本记录清理页 `frontend/src/views/SymbolLegacyView.vue`，通过 `unversioned=true` 分页展示缺少 `appVersion` 的旧 mapping 记录、重新上传指引与单文件条件删除，不提供进度查询；编写组件测试验证分页、删除与空态反馈

## 4. 跨端集成核验

- [x] 4.1 运行前端类型检查、单元测试与构建（`npm --prefix frontend run typecheck`、`npm --prefix frontend test`、`npm --prefix frontend run build`）以及后端测试（`bash backend/gradlew -p backend test`），确认全量相关测试绿灯且无回归
- [x] 4.2 在桌面标准视口（1280×840 / 1440×900）核验版本总览页、单版本详情页（含 mapping/SO 切换与紧凑行展示）、Crash/Native 深链跳转及旧无版本提示均无横向滚动且交互符合预期

## Workflow follow-up

- 变更实现与验收完成后，执行 OpenSpec 归档并在归档完成后触发 `$knowledge-sync` 同步 `docs/api/symbol-api.md` 及相关知识库文档。
