# Proposal

## Why

当前控制台在崩溃、ANR、卡顿、内存、用户分析与符号表等页面中直接折行展示长 UUID、64 位摘要、SHA-256 与长构建标识，导致详情卡片行高参差不齐、同行的「复制」按钮甚至被挤成竖排换行；同时部分详情页在同一屏重复展示指纹/事件 ID/应用 ID，或把偏内部存储实现的 `symbolFileId`、`SHA-256`、`runId` 直接摊在主信息区，干扰排查视线。此外，全站 20 处复制按钮分散使用文字按钮、链接按钮与自定义实现，视觉和交互不统一。

## What Changes

- **全站 ID / 哈希 / 构建串统一单行省略展示**：所有保留展示的 ID 串（`eventId`、`fingerprint`、`signature`、`anonymousDeviceId`、`sessionId`、`processId`、`buildId`、`elfBuildId`、`appId`、`taskId` 等）强制单行显示、不换行，超出容器宽度时显示省略号（`text-overflow: ellipsis`），替代原有的多行折行与固定字数 JS 截断。
- **自定义深色悬浮气泡查看全文**：鼠标悬停或键盘聚焦被省略的 ID 串时，即时浮现带指向箭头的深色圆角提示气泡展示完整内容（挂载到顶层视口定位，避免被滚动容器裁切，且绝不撑开原行高或触发布局重排）。
- **清理冗余与偏内部实现的 ID 串**：
  - 去掉同屏重复项：Crash 详情移除正文 `App <appId>` 与元信息网格里重复的 `指纹`；卡顿详情移除运行环境中重复的裸 `eventId` 与 `问题指纹`；内存泄漏问题详情移除右栏无标签裸 `eventId`，嵌入报告正文时不重复展示与页头相同的 `Signature`。
  - 去掉偏内部存储/校验实现的标识：Crash 详情、ANR 堆栈面板、Native 关联 Java 栈、线程快照与 Native 帧来源不再展示内部数据库 `symbolFileId` 与 64 位 `SHA-256`，保留可读的符号表修订号（`revision`）；Crash 本地分析结果不再展示 `Run <runId>` 与 `片段 SHA-256`（保留本地执行必需的 `taskId`）。符号表管理页的「详情」展开抽屉仍保留 `SHA-256` 供上传核对，并采用单行省略与深色气泡展示。
- **全站复制按钮统一为复制图标风格**：
  - 紧跟在值右侧的行内复制按钮统一为紧凑的双页复制图标（`[⧉]`），禁止换行和挤压，点击成功后切换为对勾图标（`[✓]`）并提供非侵入式状态反馈。
  - 独立操作或需区分多个复制目标的按钮（如卡顿「详情链接」「复制方法」「复制路径」、内存原文「复制 JSON」、应用设置「复制 Key」、查询 Token「复制 Token」、本地分析「复制凭据」、用户管理「复制密码」）统一采用同款复制图标 + 简洁文案样式。
  - 全部保留点击/键盘事件隔离、缺失值禁用、以及剪贴板不可用时的失败提示与可手动选择降级。

## Capabilities

### New Capabilities

（无新增能力，属于对现有前端控制台展示与交互能力的统一规范与精简。）

### Modified Capabilities

- `desktop-web-console`: 明确全站 ID 串单行不换行省略展示、深色悬浮气泡查看完整值（不裁切不重排）以及全站统一复制图标按钮样式与交互要求。
- `crash-frontend`: 移除 Crash 详情中的重复 `appId`/`指纹` 与内部 `symbolFileId`/`SHA-256`/`runId`/`snippetSha256`，保留符号表修订号和本地分析 `taskId` 并单行省略展示。
- `anr-monitoring-frontend`: ANR 主线程栈与系统 trace 的 mapping 来源精简为可读修订号，不再在主视图展示内部 `symbolFileId` 与 `SHA-256`。
- `jank-monitoring-frontend`: 卡顿事件详情去除重复的裸 `eventId` 与 `问题指纹`，统一单行展示及复制图标/图标文案按钮。
- `memory-leak-reports-frontend`: 内存泄漏问题详情去除右栏裸 `eventId` 及嵌入式报告中重复的 `Signature`，统一单行省略与复制图标。

## Impact

- **受影响代码**：全部位于 `frontend/`（新增共享单行 ID / 深色气泡与复制图标组件，改造 `CopyableValue.vue`、`EventIdentityFields.vue`、全局 `style.css` 及 Crash / ANR / 卡顿 / 内存 / 用户分析 / 符号表 / 应用设置 / 用户管理等相关视图、组件与单元测试）。
- **API 与后端**：无后端接口、数据库或 Android SDK 变更；服务端仍按现有契约返回完整字段。
- **测试与验证**：需同步更新前端 Vitest 单元测试并执行 `npm test`、`npm run typecheck`、`npm run build`，并在桌面视口检查页面与悬浮气泡/复制图标效果。
