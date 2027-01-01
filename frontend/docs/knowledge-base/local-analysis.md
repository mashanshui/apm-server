# 单事件 AI分析页面

## 入口、指令复制与报告展示

JVM fatal Crash 事件详情页（`CrashEventDetailView.vue`）按 `crashKind === 'jvm'` 且 `fatal === true` 事实显示「AI分析」标签页并挂载 `CrashAnalysisPanel.vue`（仅需 `appId` 与 `eventId`）；所有合法应用成员（含 `VIEWER`）均可查看。页面不再提供创建分析任务按钮、任务状态机、5 秒定时轮询或管理员停止确认表单。

- **一键复制分析与修复指令**：基于命名路由 `crash-event-detail` 与当前站点 origin 构造不含查询串、片段和凭据的完整绝对事件详情页链接，提供面向任意已配置 `apm-crash-analyze`（0.6.0）的 AI Agent 的「仅分析」与「分析并修复」两项一键复制指令（复用 `CopyableValue.vue`，支持剪贴板降级）。网页不自动启动本地进程或宿主模型。
- **单事件历史报告分页**：调用 `analysisApi.list(appId, eventId, page, signal)`（每页 20 条、`cache: 'no-store'`）按创建时间与 `reportId` 倒序展示历史报告，提供「刷新」「上一页」「下一页」，以请求代次与 `AbortController` 隔离路由/分页切换，会话失效或失权时清理。
- **严格协议版本校验**：仅接受 `schemaVersion=5`、`execution.toolVersion='0.6.0'` 且归属一致的主报告与挂接修复记录，拒绝旧版本或含 `runId` 的响应并抛出 `PROTOCOL_INVALID`（`status: 502`）；区分正常内容与 30 天后 `contentExpired=true` 的过期清理状态，绝不将过期记录显示为空成功。
- **先分析后修复合并展示（B1）**：当主报告挂接有 `repairs` 记录时，仍在同一张报告卡片内合并展示，卡头修复与验证状态徽章取最新一条追加修复记录并展示修复次数；详情区展示最新修复结果（摘要、提交时间、来源宿主/Token、改动文件及验证命令退出码），若存在多条历史修复尝试则在下方提供折叠列表展开查看；已过期修复记录明示正文已过期。
- **自报边界与安全渲染**：报告区分别展示历史 APK 局限、根因候选、源码引用（保留行号与去缩进排版，以及提交时 `CURRENT_MATCH`/`CURRENT_DIFFERENT`/`UNAVAILABLE` 检查标记）、双栏建议/风险与 `HOST_REPORTED` 本地修改及验证结果。所有文本和命令均使用 Vue 普通插值纯文本渲染，禁止解析 HTML/Markdown。

## 应用 Agent Token 统一管理与 Skill 下载

原 `AnalysisAdminPanel.vue` 与独立 Worker 凭据已移除；应用设置页（`AppSettingsView.vue`）由 `QueryTokenPanel.vue` 统一管理应用 Agent Token（`apm_qt_`），并明示 MCP 查询只读、开启 AI分析开关后已有和新建的有效 Token 均可读取本应用崩溃证据/诊断并提交报告。完整 Token 仅在组件局部内存一次性展示，关闭、离页、角色/应用切换或会话失效（401）时立即清空。

- **Crash 分析 Skill 安装包下载**：`QueryTokenPanel.vue` 头部右侧提供浅蓝强调样式的「下载 Crash 分析 Skill」按钮，自动以当前浏览器站点前缀（`window.location.origin + BASE_URL`）调用 `analysisApi.downloadCrashAnalyzeSkill` 拉取受登录 Session 保护的 ZIP（`cache: 'no-store'`），下载后展示配置引导提示（说明已预填 `platformUrl`，提示解压后填入下方创建的 `agentToken` 并核对 `600` 权限）；切换应用、会话失效或组件卸载时自动中止在途请求并清理提示。
- **操作层次区分**：面板内「创建 Token」使用主按钮蓝色（`variant="primary"`），列表行内「撤销」使用浅红危险次按钮、「确认撤销」使用实心危险红按钮（`variant="danger"`）。

组件测试、隔离浏览器验收与历史评估的边界分别见[前端测试](06-测试与质量保障.md)、[归档验收边界](../../../openspec/changes/archive/2027-01-01-simplify-local-crash-analysis/tasks.md#本次验收边界)和[分析验收索引](../../../docs/validation/analysis/README.md)。

正式入口见[Skill 说明](../../../agent-skills/apm-crash-analyze/README.md)、[Worker 说明](../../../agent-skills/apm-crash-analyze/worker/README.md)和[单事件分析 API](../../../docs/api/analysis-api.md)。
