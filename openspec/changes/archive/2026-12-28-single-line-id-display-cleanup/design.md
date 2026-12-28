# Design

## Context

详见 [proposal.md](proposal.md) 中的动机与变更范围。当前前端控制台存在三个横切性问题：
1. 样式层面：`frontend/src/style.css` 及各视图 scoped 样式对 `.meta-item dd`、`.identity-value code`、`.issue-heading code`、`.symbol-expanded-dl dd` 等广泛应用了 `overflow-wrap: anywhere`，导致长 UUID、64 位摘要、SHA-256 与长 `buildId` 多行折行；同时 `CopyableValue.vue` 按钮未设置 `white-space: nowrap; flex-shrink: 0`，在较窄网格列中会被挤压成竖排换行。
2. 悬浮查看层面：当前多依赖原生 `title` 属性（响应延迟长、样式不可控），或在表格外未提供截断后的完整值查看手段。且控制台大量使用 `overflow: hidden` / `overflow: auto` 的双栏与表格滚动容器（如 `.crash-workspace`、`.table-wrap`、`.report-scroll`、`.anr-rail`），普通 `position: absolute` 浮层会被容器裁切。
3. 复制交互与冗余展示层面：全站 20 处复制入口分散于 `CopyableValue.vue` 和 7 处页面/组件自写逻辑（符号表 ELF Build ID、内存引用链节点、卡顿调用树、火焰图、应用上报 Key、Query Token、Worker 凭据、用户临时密码），视觉形态不一；部分详情页重复或过度展示了冗余/内部 ID。

## Goals / Non-Goals

**Goals:**
- 提供轻量、零第三方依赖的共享前端组件，统一解决「单行省略 + 自定义深色悬浮气泡」与「统一复制图标按钮」。
- 全站所有保留的 ID / 哈希 / 构建串单行不换行，超出容器宽度自动出省略号，不破坏既有页面/表格在 1140–1920px 桌面视口下的无横向滚动约束。
- 深色悬浮气泡具备指向箭头、视口防越界与自动上下翻转，绝不被滚动容器裁切，也绝不引起原行重排或撑高行高。
- 全站 20 处复制入口统一为一致的复制图标风格，保留原有点击/键盘事件隔离、缺失值禁用、权限/切换清理和剪贴板失败降级。
- 清理所有已确认的重复 ID 与偏内部存储实现的 ID。

**Non-Goals:**
- 不改动任何后端接口契约、数据库表结构或 Android SDK 字段（服务端仍完整返回原字段）。
- 不引入第三方 UI 组件库或 Popper/Floating UI 依赖，保持现有 Vue 3 原生轻量实现。
- 不改变「点击设备/启动/进程 ID 跳转用户分析时间线」的路由与业务语义，也不取消符号表管理页「详情」抽屉中用于文件校验的 `SHA-256`。

## Decisions

### 1. 共享单行省略与深色悬浮气泡组件：`TruncatedId.vue`

- **设计**：新增 `frontend/src/components/TruncatedId.vue`，封装单行省略文本渲染与自定义深色悬浮气泡：
  - 文本主体：使用 `display: block`（或 `inline-block`）+ `min-width: 0; max-width: 100%; overflow: hidden; white-space: nowrap; text-overflow: ellipsis;`（支持 `code` / `span` / 交互按钮插槽或 `as` 属性，以兼容 `EventIdentityFields` 的可点击跳转按钮和表格的链接按钮）。
  - 截断判定与触发：在 `mouseenter` 与 `focusin` 时检测文本是否实际溢出（`el.scrollWidth > el.clientWidth`）；同时支持显式 `alwaysTooltip` 选项或对被省略元素展示气泡。鼠标移出（`mouseleave`）、失焦（`focusout`）、按 `Escape`、窗口滚动/缩放或组件卸载/值变更时立即隐藏气泡。
  - 顶层视口定位：使用 Vue `<Teleport to="body">` + `position: fixed`，在打开时通过 `getBoundingClientRect()` 计算锚点中心坐标：
    - 默认显示在元素正上方（留 8px 间距与 6px 向下三角箭头）；若上方空间不足（如靠近视口顶部），自动翻转至元素正下方（箭头朝上）。
    - 水平方向按视口左右 12px 安全边距钳制（`clamp`），箭头偏移量按锚点真实中心同步校正，确保气泡不会溢出屏幕左右边缘。
  - 视觉样式（对齐参考截图）：深色背景（`#262b33` / `rgba(30, 35, 42, 0.94)`）、圆角 `6px`、白色等宽/清晰字号（`12px`）、`max-width: min(460px, calc(100vw - 24px))`、内部 `overflow-wrap: anywhere` 换行展示完整值、轻阴影与 `pointer-events: none`（不挡住相邻复制按钮点击）。
  - 无障碍：气泡带 `role="tooltip"` 并通过 `aria-describedby` 与触发元素关联；不重复同时渲染原生 `title` 属性以免浏览器双层提示叠在一起（保留 `aria-label` 或文本本身供读屏识别）。
- **备选方案与取舍**：
  - *仅用浏览器原生 `title`*：悬停延迟约 0.8–1s、无法控制样式，不符合参考截图要求 → 放弃。
  - *容器内 `position: absolute` CSS Tooltip*：在双栏 `overflow: auto/hidden`（如 `.crash-workspace`、`.table-wrap`、`.samples`）边缘会被裁切 → 放弃。
  - *引入 Floating UI 等外部库*：当前工程无第三方 UI 依赖，简单的上下翻转 + 水平钳制几十行原生 TS 即可稳定覆盖且易于单测 → 放弃外库。

### 2. 全站统一复制控件：升级 `CopyableValue.vue`

- **设计**：将 `CopyableValue.vue` 统一为全站标准复制按钮组件，内置统一 SVG 图标：
  - **图标规范**：14×14px 精致线条双页复制图标（参考截图风格），复制成功后切换为绿色对勾图标（`✓`）并保持约 2 秒自动复位（期间再次切换值/应用/卸载立即重置，沿用现有 `generation` 代次防竞态机制）。
  - **两种清晰模式**：
    1. **行内纯图标模式（默认，替代原 `buttonOnly` 纯文字）**：仅渲染紧凑图标按钮（`width/min-height` 紧凑对齐行高、`flex: 0 0 auto`、`white-space: nowrap`），悬停/聚焦时复用同套深色小气泡显示「复制{label}」或「已复制{label}」，无障碍保留 `aria-label="复制{label}"` 与 `role="status"`（屏幕阅读器可见的 `.sr-only` 或不撑开行高的气泡反馈，不破坏单行排版！）。
    2. **图标 + 文案模式（`showLabel` / 独立按钮变体 `variant="button" | "primary" | "link"`）**：在按钮左侧绘制同一套复制/对勾 SVG 图标 + 简洁文案（如「复制详情链接」「复制方法」「复制路径」「复制 JSON」「复制 Key」「复制 Token」「复制凭据」「复制密码」），适配独立工具栏、卡片底部操作区与弹窗主按钮。
  - **带值展示模式（非 `buttonOnly`）**：去掉原先 `value.slice(0, 6) + '…' + value.slice(-5)` 的硬编码 JS 截断，改为组合 `TruncatedId` + 行内复制图标，让单行文本根据容器实际宽度自适应省略。
  - **事件与降级保留**：继续在根节点 `@click.stop` / `@keydown.stop` 隔离父行跳转；空值/空白值禁用按钮；剪贴板拒绝时展示 `role="alert"` 错误提示与 `user-select: all` 可手选纯文本降级区域。
- **全站 20 处复制入口统一接入**：
  - 已使用 `CopyableValue` 的 12 处直接自动升级为新图标风格（其中 `UserAnalysisView` 时间线分组把设备/启动 ID 与对应纯图标按钮排在同一行内；`JankEventDetailView` 去掉重复指纹/事件 ID 后，在元信息卡片单行展示指纹与事件 ID 各一次配纯图标，顶部/操作区保留图标+文案「复制详情链接」）。
  - 其余 8 处自定义复制（`SymbolVersionDetailView` ELF Build ID、`MemoryLeakPathChain` 引用节点、`JankCallTree` 方法/路径、`JankFlameGraph` 路径、`AppSettingsView` App Key & 新增 `appId` 行内图标、`QueryTokenPanel` Token、`AnalysisAdminPanel` Worker 凭据、`UsersView` 临时密码）全部统一复用 `CopyableValue`（或共享同款图标与样式，保留各自特殊状态逻辑如 `UsersView` 关闭弹窗触发会话过期、`SymbolVersionDetailView` 失败时展开详情抽屉）。

### 3. 冗余与内部 ID 清理清单

| 文件 | 移除 / 精简内容 | 保留内容（改为单行省略 + 气泡/图标） |
|---|---|---|
| `CrashEventDetailView.vue` | 移除 `<p>App {{ event.appId }} · 包名 ...</p>` 中的 `App {{ event.appId }}`（保留包名）；移除元信息网格重复的 `指纹`；移除 `实际符号表 ID`、`实际 SHA-256` | 页头 `指纹` + 复制图标；网格 `事件 ID` + 复制图标、`构建`、`符号表版本 (revision N)`；`EventIdentityFields` |
| `AnrStackPanel.vue` | 移除 `mapping {{ view.symbolFileId }}` 和 `SHA-256 {{ view.symbolFileSha256 }}` | `mapping 修订 {{ view.symbolFileRevision }}`（当有 `symbolFileRevision` 或 `symbolFileId` 时显示） |
| `NativeCrashPanel.vue` | 关联 Java 栈来源移除 `symbolFileId` 和 `SHA-256` | 关联 Java 栈 `mapping revision {{ revision }}`；模块 `ELF Build ID` 单行省略 + 复制图标 |
| `DiagnosticThreads.vue` | 辅助线程来源移除 `symbolFileId` 和 `SHA-256` | `mapping revision {{ symbolFileRevision }}` |
| `NativeFrameList.vue` | 折叠「查看符号来源」移除 `SO 文件 ID` 和 `SHA-256` | 保留 `修订号`（若存在来源） |
| `CrashAnalysisPanel.vue` | 移除 `Run {{ runId }}` 和 `片段 SHA-256 {{ snippetSha256 }}` | 保留 `分析任务 {{ taskId }}`（单行省略 + 复制图标） |
| `JankEventDetailView.vue` | 移除运行环境重复的 `· {{ event.eventId }}` 和概要区重复的指纹/事件 ID 按钮 | 元信息网格内保留单行 `事件 ID` + 复制图标、`问题指纹` + 复制图标、`构建`；概要区保留图标+文案「复制详情链接」 |
| `MemoryLeakIssueDetailView.vue` | 移除右栏标题下无标签的 `<p><code>{{ selected }}</code></p>` | 页头 `signature` 单行省略 + 复制图标；独立报告页头 `eventId` 单行省略 + 复制图标 |
| `MemoryReportContent.vue` | 当 `embedded && path.signature === sourceSignature` 时不重复显示 `Signature: <hash>` | 其他路径的 `Signature`、元信息 `buildId`、`EventIdentityFields` 单行省略 + 气泡/图标 |

### 4. 元信息网格与容器单行约束

- 为承载 ID / 哈希 / 构建串的 `.meta-item dd`、`.identity-value`、`.fingerprint-row`、`UserAnalysisView` 时间线摘要/进程行、`AppSettingsView` `.settings-meta-list dd`、`SymbolVersionDetailView` / `SymbolLegacyView` 表格及展开抽屉设置 `min-width: 0` 与 `display: flex; align-items: center; gap: 6px;`，确保子级 `TruncatedId` 能正确收缩并触发 `text-overflow: ellipsis`，而右侧复制图标按钮始终紧贴末尾且不换行。
- 修正 `EventIdentityFields.vue`：`.identity-link` 改为单行截断容器（`display: inline-flex; min-width: 0; max-width: 100%;`），内部 `TruncatedId` 单行省略，彻底解决原截图里长 ID 折 3 行、复制按钮竖排成「复 / 制」的问题。

## Risks / Trade-offs

- **[Risk] 现有单元测试断言旧文案或旧 DOM 字段（如查找「复制」文字、`symbolFileId`、`SHA-256`、原生 `title` 属性、6…5 截断文本）导致回归失败** → Mitigation：实现阶段按测试清单逐一核对并更新所有受影响的 Vitest 测试，重点验证无障碍 `aria-label`、`role="tooltip"`、`role="status"`、`role="alert"`、完整值复制与剪贴板降级。
- **[Risk] jsdom 单测环境中 `scrollWidth` / `clientWidth` 默认为 `0`，若气泡仅依赖 `scrollWidth > clientWidth` 可能导致单测难以触发气泡展示** → Mitigation：在 `TruncatedId.vue` 中将溢出判断抽为可测方法，在单测中通过 mock 元素宽度（`scrollWidth > clientWidth`）覆盖「截断时弹出」与「未截断时不冗余弹出」两条路径，同时支持按需显式控制。
- **[Risk] 滚动容器内滚动时，已打开的 `fixed` 气泡会停留在旧坐标** → Mitigation：气泡打开时在 `window` 捕获阶段监听 `scroll` 与 `resize`（`{ capture: true, passive: true }`），一旦发生滚动或窗口变化立即关闭气泡，避免浮层漂移脱节。
- **[Risk] 表格单元格或 flex 子项缺少 `min-width: 0` 会导致 `text-overflow: ellipsis` 失效并撑出横向滚动条** → Mitigation：逐页排查父级 grid/flex/table 链路，保证每个单行 ID 容器链路具备 `min-width: 0` 或 `table-layout: fixed`，并在 1140/1280/1440/1920px 桌面视口实测验证无横向滚动。
