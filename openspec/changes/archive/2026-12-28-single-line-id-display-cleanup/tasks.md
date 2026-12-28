# Tasks

## 1. 共享单行省略气泡与统一复制图标基础组件

- [x] 1.1 新增 `frontend/src/components/TruncatedId.vue` 及其单元测试 `TruncatedId.test.ts`，实现单行省略文本（`white-space: nowrap; overflow: hidden; text-overflow: ellipsis`）与 Teleport 顶层深色圆角悬浮气泡（带指向箭头、上下自动翻转、水平视口防越界、支持鼠标悬停与键盘聚焦、按 Esc/滚动/失焦/切换值即关、仅截断溢出时弹出且不撑开原行高），并在 `frontend/` 运行 `npx vitest run src/components/TruncatedId.test.ts` 验证通过
- [x] 1.2 升级 `frontend/src/components/CopyableValue.vue` 及其样式和单元测试 `CopyableValue.test.ts`：统一使用双页复制 SVG 图标（成功切为绿色对勾并定时复位），支持行内纯图标（悬浮深色提示、不换行不挤压）、图标 + 文案（独立/主按钮/链接变体）以及组合 `TruncatedId` 的带值自适应单行省略模式（移除 6…5 硬截断），保留事件防冒泡、空值禁用、代次隔离与剪贴板失败纯文本降级，运行 `npx vitest run src/components/CopyableValue.test.ts` 验证通过
- [x] 1.3 更新 `frontend/src/components/EventIdentityFields.vue`、`frontend/src/style.css` 与 `EventIdentityFields.test.ts`：设备 ID / 启动 ID / 进程 ID 改为单行省略 + 深色气泡 + 行内复制图标，修复按钮竖排换行问题并保留点击跳转用户分析时间线，运行 `npx vitest run src/components/EventIdentityFields.test.ts` 验证通过

## 2. Crash 与 ANR 模块清理冗余/内部 ID 并接入单行省略与复制图标

- [x] 2.1 更新 `CrashEventDetailView.vue`、`IssueTable.vue`、`EventTable.vue` 及相关测试（`CrashEventDetailView.test.ts`、`CrashEventDetailAuth.test.ts`、`IssueTable.test.ts`、`EventTable.test.ts`）：移除正文重复 `App <appId>`、元信息网格重复 `指纹` 以及 `实际符号表 ID`、`实际 SHA-256`，保留符号表修订号；页头指纹、事件 ID、构建与列表 ID 统一改为单行省略 + 深色气泡 + 复制图标，运行对应 Vitest 用例验证通过
- [x] 2.2 更新 `NativeCrashPanel.vue`、`NativeFrameList.vue`、`DiagnosticThreads.vue`、`CrashAnalysisPanel.vue` 及对应测试（`NativeCrashPanel.test.ts`、`CrashAnalysisPanel.test.ts` 等）：移除符号来源中的 `symbolFileId` / `SO 文件 ID` / `SHA-256`（保留修订号），移除分析结果中的 `Run <runId>` 与 `片段 SHA-256`（保留单行 `taskId` + 复制图标），Native 模块 `ELF Build ID` 改为单行省略 + 气泡 + 复制图标，运行对应 Vitest 用例验证通过
- [x] 2.3 更新 `AnrEventDetailView.vue`、`AnrListView.vue`、`AnrStackPanel.vue` 及对应测试（`AnrEventDetailView.test.ts`、`AnrListView.test.ts`、`AnrStackPanel.test.ts`）：移除 ANR mapping 来源中的 `symbolFileId` 与 `SHA-256`（仅保留修订号），统一列表指纹、上报列表设备 ID、事件 ID 与构建的单行省略、深色气泡与复制图标，运行对应 Vitest 用例验证通过

## 3. 卡顿、内存与用户分析模块单行省略、去重及统一复制图标

- [x] 3.1 更新 `JankEventDetailView.vue`、`JankIssueTable.vue`、`JankEventTable.vue`、`JankCallTree.vue`、`JankFlameGraph.vue` 及对应测试（`JankEventDetailView.test.ts`、`JankIssueTable.test.ts`、`JankCallTree.test.ts`、`JankFlameGraph.test.ts`）：移除卡顿详情中重复的裸 `eventId` 与重复 `问题指纹`，统一单行展示指纹/事件 ID/构建配复制图标，将「复制详情链接」「复制方法」「复制路径」统一为同款复制图标 + 文案样式，运行对应 Vitest 用例验证通过
- [x] 3.2 更新 `MemoryLeakIssueDetailView.vue`、`MemoryLeakReportDetailView.vue`、`MemoryReportContent.vue`、`MemoryLeakIssueTable.vue`、`MemoryLeakReportListView.vue`、`MemoryLeakPathChain.vue` 及对应测试：移除问题详情右栏无标签裸 `eventId`，嵌入报告中不重复展示与页头相同的 `Signature`，统一页头/列表/正文 ID、签名、构建与引用链节点的单行省略、深色气泡与复制图标，原文「复制 JSON」统一为同款图标 + 文案样式，运行对应 Vitest 用例验证通过
- [x] 3.3 更新 `UserAnalysisView.vue`、`VersionAnalysisView.vue` 及对应测试（`UserAnalysisView.test.ts`、`VersionAnalysisView.test.ts`）：用户分析时间线中的设备 ID、启动 ID、进程 ID 改为单行省略 + 深色气泡 + 行内复制图标（点击图标不折叠 `<details>`），版本分析展开依据中的指纹与构建标识改为单行省略 + 深色气泡，运行对应 Vitest 用例验证通过

## 4. 符号表与系统管理页面统一单行 ID 与复制图标

- [x] 4.1 更新 `SymbolVersionDetailView.vue`、`SymbolLegacyView.vue` 及对应测试（`SymbolVersionDetailView.test.ts`、`SymbolLegacyView.test.ts`）：SO 列表 `ELF Build ID`、mapping 列表 `buildId` 与展开抽屉内的完整 `ELF Build ID` / `SHA-256` 统一改为单行省略 + 深色气泡 + 复制图标（保留失败时展开可手动复制降级），运行对应 Vitest 用例验证通过
- [x] 4.2 更新 `AppSettingsView.vue`、`QueryTokenPanel.vue`、`AnalysisAdminPanel.vue`、`UsersView.vue` 及对应测试（`AppSettingsView.test.ts`、`QueryTokenPanel.test.ts`、`UsersView.test.ts` 等）：应用设置 `appId` 支持单行省略 + 深色气泡 + 行内复制图标，将「复制 Key」「复制 Token」「复制凭据」「复制密码」统一为同款复制图标 + 文案样式并保留全部安全清理与会话失效行为，运行对应 Vitest 用例验证通过

## 5. 全量回归与桌面视口验收

- [x] 5.1 在 `frontend/` 执行 `npm test`、`npm run typecheck` 和 `npm run build`，确认全部自动化测试、类型检查与生产构建通过
- [x] 5.2 在 1280px 与 1440px 桌面视口启动前端检查 Crash / ANR / 卡顿 / 内存 / 用户分析 / 符号表 / 应用设置页面，确认所有 ID 与构建串严格单行省略、深色悬浮气泡定位准确且不被滚动容器裁切、全站复制图标统一无换行挤压、冗余与内部 ID 已清理，并留存截图核验
