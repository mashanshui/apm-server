# Design

## Context

参见 [proposal.md](proposal.md) 的背景与动机。本变更是跨后端存储/查询与前端多模块视图的统一改造，需要尊重仓库既有核心约束：
- **ClickHouse 列式性能底线**：`apm_crash_fact` 是不可变事件事实表，`apm_crash_state` 是按 `state_version` 递增的 `ReplacingMergeTree` 状态表。列表、概览、趋势与聚合查询绝不能扫描原始堆栈列。
- **Crash 首次成功固定与向后兼容**：现有 `stack` 契约（`raw_chain` / `retrace_text` / `native_stack`）、`capture_sha256` 幂等摘要校验、后台符号化调度、MCP 查询及 AI 单事件分析均依赖现有结构，不得破坏兼容性或触发实时同步还原。
- **单份数据的卡顿边界**：卡顿 `.rheajank.zip` 在接收时由外部 processor 同步解析并直接套用 mapping，后端仅落库一份结果，不强行改造成双份原始栈。

## Goals / Non-Goals

**Goals:**
- 后端在不可变 `apm_crash_fact` 中持久化 Crash 家族（JVM 主异常链、Crash 其他 Java 线程、Native 关联 Java 栈）的脱敏原始栈，仅在单事件详情查询中以可选字段返回，对列表与聚合查询零性能影响。
- 前端沉淀统一的堆栈渲染与系统帧分段折叠模型，覆盖 JVM Crash 主堆栈、Crash 其他 Java 线程、Native 关联 Java 栈、Native 主回溯与 Native 其他线程、ANR 主线程栈与系统 trace、卡顿时间线采样堆栈。
- 统一所有堆栈视图的交互规范：默认展示「还原后」（不可用时降级「原始」）、默认开启「自动换行」、默认折叠连续 ≥ 3 帧的系统帧并支持局部点击展开与全局「展开系统堆栈」、采用 Crash 风格行号列与绿底 `APP` 业务帧高亮、不提供整段复制堆栈按钮。
- 移除卡顿调用树的「复制方法 / 复制路径」及火焰图选中栏的「复制路径」。

**Non-Goals:**
- 不为卡顿（Jank）改造外部 processor 或新增双份原始混淆栈存储。
- 不在统一堆栈工具栏提供「一键复制整段堆栈」按钮。
- 不重建或回填历史已还原且未保留原始栈的旧 Crash 事件。
- 不在详情查询接口执行实时 R8 Retrace 或 SO 符号化计算。
- 不改变 Android SDK 上报协议、归组指纹算法或 MCP/AI 分析核心契约。

## Decisions

### 1. 原始 Crash Java 栈落入不可变 `apm_crash_fact` 而非 `apm_crash_state`

- **决策**：新增 ClickHouse 迁移脚本 `022_crash_raw_stacks.sql`，在 `apm_crash_fact` 增加两列带 `DEFAULT '' CODEC(ZSTD)` 的压缩字符串列：
  - `raw_stack_payload`：JVM 事件保存脱敏后的原始 `CrashPayload`（与初始 `raw_chain` JSON 一致）；Native 事件保存可靠关联的原始 `javaStack.frames` JSON 数组（无关联或为空时为空字符串）。
  - `raw_thread_stacks_payload`：保存 `otherThreads` 各线程的 `[{ "javaId": "...", "frames": [...] }]` 原始帧映射 JSON（无辅助 Java 线程时为空字符串）。
- **理由**：
  - 原始堆栈与事件事实一样是**一次写入、永不变更**的。放在 `apm_crash_fact` 可以避免后台每次失败重试或 Native 多轮增量发布写入新 `state_version` 时重复写入冗余原始字节。
  - ClickHouse 按列存储，现有概览、趋势、问题列表、事件列表及后台轻量候选扫描 SQL 都不查询这两列，磁盘读取量与查询延迟保持不变；仅 `findByEventId` 单事件详情按精确 `(app_id, event_id)` 读取。
  - `DEFAULT ''` 使升级对历史分区完全平滑，历史老事件读出为空字符串时映射为可选字段 `null`，无需数据回填或破坏性迁移。
- **替代方案**：把原始栈追加到 `apm_crash_state` 的 JSON 中。被否定，因为会放大每次状态发布和重试的写入体积，并使 `CrashStateJson` / `NativeStateTransition` 校验复杂化。

### 2. Crash 详情 API 向后兼容扩展可选原始栈字段

- **决策**：保留既有 `stack` 字段语义完全不变，按模块分别新增 `@JsonInclude(NON_NULL)` 可选字段：
  - `CrashEventDetailResponse.rawStack`（类型 `CrashPayload`，仅 JVM 事件有原始异常链时非空；未还原时也可直接由 `stack.content` 或 `raw_stack_payload` 提供，统一由后端在详情组装时填充，前端统一从 `rawStack` / `stack` 读取）。
  - `CrashDiagnosticsResponse.OtherThread.rawFrames`（类型 `List<StackFrame>`，有原始帧时非空）。
  - `NativeStack.JavaStack.rawFrames`（类型 `List<StackFrame>`，关联 Java 栈有原始帧时非空）。
- **兼容性**：
  - 历史老事件（`raw_stack_payload = ''` 且已还原）：对应可选字段为 `null`（序列化时省略），前端据此禁用「原始」按钮并给出清晰提示。
  - 未还原（`pending` / `failed`）的历史老事件：因为当前 `stack` 本身就是 `raw_chain` / `raw_frames`，查询层可直接将其作为原始内容使用，前端正常展示「原始」并禁用「还原后」。
  - `ClickHouseCrashStateStore.requireCurrentSchema()` 启动自检纳入两新列，遵循项目“缺少新列直接启动失败、不回退旧结构”的一致原则。

### 3. 前端抽象统一折叠模型（`stackCollapse.ts`）与共享堆栈视图组件（`UnifiedStackViewer.vue`）

- **统一行模型（`StackDisplayLine`）**：
  - 每行抽象为结构化记录：`{ key, lineNumber, text, kind: 'header' | 'app' | 'system' | 'meta', secondaryText?, badge?, detail? }`。
  - **不可折叠行**：`header`（异常类型与消息、`Caused by:`、ANR Trace 线程标题 `"main" prio=...` 等）、`app`（业务帧）、`meta`（线程状态/锁说明等非堆栈帧元信息）。
  - **可折叠行**：`system`（非业务帧/系统库帧）。
- **分段折叠算法（Bugly 风格首尾保留）**：
  - 按 `header` 边界自然切分（保证 ANR 系统 Trace 多线程互不跨线程合并，Crash 多层异常链 `Caused by` 互不跨异常合并）。
  - 在同一段内，扫描连续的 `system` 行区间 `[start, end]`：
    - 若长度 `< 3`（1 帧或 2 帧）：全部直接显示，不产生折叠块。
    - 若长度 `>= 3`：生成保留首帧 `start`、中间折叠段 `[start + 1, end - 1]`（记录 `segmentId` 与折叠条数 `hiddenCount = end - start - 1`）、保留末帧 `end`。
  - 展开状态管理：
    - 全局复选框 `expandSystem`（默认 `false`）：勾选时展开全部折叠段；取消勾选时清空局部展开集合并恢复默认折叠。
    - 局部展开集合 `expandedSegments: Set<string>`：在 `expandSystem === false` 时，点击某个折叠段的左侧图标或折叠提示行，仅切换该 `segmentId` 的展开/收起状态。
    - 若整个当前视图没有任何可折叠段（`collapsibleCount === 0`），「展开系统堆栈」复选框保持禁用或显式标注无折叠项，避免无效点击。
- **各数据源到统一行模型的映射规则**：
  - **JVM 原始异常链（`CrashPayload`）**：每个 `ThrowableNode` 输出 `header`（异常类型 + 消息，后续节点带 `Caused by:` 前缀），其 `frames` 按 `frame.applicationFrame === true`（缺失时按 `packageName` 前缀回退）判定 `app` 或 `system`。
  - **JVM / 线程 / Native Java / ANR 主线程 Retrace 文本**：逐行解析；匹配异常头/`Caused by:` 行标为 `header`；命中 `packageName` 的帧标为 `app`；其余 `at ...` 或帧行标为 `system`。
  - **ANR 系统 Trace 文本**：匹配 `^"[^"]+"\s` 线程标题行或 `----- pid` / `Cmd line:` 分隔行标为 `header`；`  | ...` 状态/锁属性行标为 `meta`；Java 帧行（`at ...`）命中 `packageName` 标为 `app`、否则标为 `system`；Native 帧行（`native: #xx ...` 或 `#xx pc ...`）按 `/system/`、`/apex/`、`/vendor/` 判定 `system`，否则不作为系统帧折叠。
  - **卡顿时间线采样帧（`JankStackFrame[]`）**：直接映射帧列表，`applicationFrame === true` 标为 `app`，其余标为 `system`，不显示「还原后 / 原始」切换。
  - **Native 回溯帧（`NativeCurrentFrame[]`）**：复用同一顶栏控制、行号列样式、系统帧折叠算法与自动换行；保留逐帧独立状态/内联链/来源修订号扩展渲染槽：
    - 「还原后」视角：有 `resolution.inline` 的帧以函数名 + 源码位置（`file:line`）为主视觉展示（含全部内联层和状态/修订号），未还原帧回退显示原始 `#index pc ...` 与状态原因。
    - 「原始」视角：所有物理帧纯净展示原始 `#index pc ... [abi::buildId]` 文本。
    - Native 系统帧判定：关联模块 `path` 以 `/system/`、`/apex/`、`/vendor/` 开头（或标准系统目录前缀）的帧标为 `system` 参与连续段折叠；应用自有模块（如 `/data/app/`）或路径未知的帧不折叠。

### 4. 默认值、切换重置与复制体验

- **默认模式**：计算属性 `hasSymbolicated`，进入新事件/切换线程时自动重置为 `hasSymbolicated ? 'symbolicated' : 'raw'`。
- **自动换行**：统一默认 `wrapLines = ref(true)`，关闭后切换为单行不换行 + 容器横向滚动。
- **纯文本拖选**：行号列、局部折叠箭头/提示文本、右侧 `APP` 标和 Native 状态徽标均设置 `user-select: none`，确保浏览器拖选复制结果干净。
- **卡顿复制按钮清理**：移除 `JankCallTree.vue` 的 `CopyableValue`（「复制方法」「复制路径」）与 `message` 反馈，以及 `JankFlameGraph.vue` 的「复制路径」与 `feedback` 反馈，保留「定位」联动能力。

## Risks / Trade-offs

- **[Risk] 历史已还原 Crash 事件无 `rawStack`/`rawFrames` 导致用户疑惑「原始」按钮为何不可点**
  → Mitigation：禁用「原始」按钮并附带明确 `title`/提示文案（“该历史事件在升级前已还原，未保留原始堆栈”），不静默隐藏按钮也不展示空面板。
- **[Risk] ClickHouse 现有环境升级时启动自检因未先执行 `022_crash_raw_stacks.sql` 而拒绝启动**
  → Mitigation：在迁移脚本使用 `ALTER TABLE ... ADD COLUMN IF NOT EXISTS ... DEFAULT '' CODEC(ZSTD)` 实现幂等在线加列，并在部署步骤中明确先执行 SQL 迁移再重启后端（与既有 010/012 升级模式一致）。
- **[Risk] ANR 系统 Trace 文本格式因 Android 版本/ROM 存在差异，行分类启发式可能误折关键信息**
  → Mitigation：采用保守原则——仅将明确可识别的堆栈帧行（`at ...`、`native: #...`、`#xx pc ...`）归入可折叠的 `system`，无法确定类型的注释/锁/线程头/属性行一律归为 `header`/`meta` 永不折叠。
- **[Risk] Native 堆栈既有逐帧测试与细节（状态、内联、修订号、符号来源折叠）被过度简化**
  → Mitigation：保留 `NativeFrameList.vue` 承载 Native 特有逐帧语义，通过共享顶栏、折叠算法和 CSS 变量/行号样式与 `UnifiedStackViewer` 对齐，而不是强行压平为纯字符串。

## Migration Plan

1. 在 ClickHouse 执行幂等迁移 `backend/src/main/resources/db/clickhouse/022_crash_raw_stacks.sql` 为 `apm_crash_fact` 添加 `raw_stack_payload` 和 `raw_thread_stacks_payload`（`DEFAULT '' CODEC(ZSTD)`）。
2. 发布后端新版本：启动自检验证新列存在；新上报的 Crash 事件开始写入原始栈；历史事件读出空串后优雅返回 `null` 可选字段。
3. 发布前端新版本：所有堆栈展示区域切换为统一组件与新默认值；卡顿调用树与火焰图不再展示复制按钮。
4. **回滚策略**：前端可独立回滚；后端若回滚，ClickHouse 新增列带默认值不影响旧版本读取与写入（仅旧版本新写入的事件不会填充原始栈列）。
