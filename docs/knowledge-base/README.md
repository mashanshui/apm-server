# Android APM 平台知识库

本知识库维护平台目标架构、当前实现、跨端约定与待确认事项；全部资料的分类入口见[项目文档导航](../README.md)。原始方案见《[Android APM 服务端与 Dashboard 技术方案](../../Android_APM服务端与Dashboard技术方案.md)》。

阅读时遵循以下事实优先级：当前代码、数据库迁移和已发布 API 优先于知识库描述；知识库优先于原始方案中的历史规划。发现冲突时应记录差异并确认，不能静默覆盖。

## 从这里开始

| 你的问题 | 首选入口 |
|---|---|
| 现在已经实现了什么，验证到什么程度 | [当前实现与验证边界](00-当前实现与验证边界.md) |
| 下一步开发什么，怎样验收 | [待开发清单](16-待开发清单.md) |
| 按功能查 SDK、契约、后端、页面与验收 | [跨端功能导航](15-跨端功能导航.md) |
| 平台解决什么问题，当前范围是什么 | [产品目标与范围](01-产品目标与范围.md) |
| 系统如何拆分，运行时链路是什么 | [总体架构与模块](02-总体架构与模块.md) |
| API、客户端或前端如何接入 | [交付与接入文档](#交付与接入文档) |
| 设备、启动和进程实例身份如何约定 | [事件模型与数据存储](03-事件模型与数据存储.md#进程实例身份边界) |
| 为什么采用当前技术方案 | [架构决策记录](10-架构决策记录.md) |
| 哪些参数或能力尚未确定 | [待确认事项](13-待确认事项.md) |

平台能力、跨端验证和本地/云端部署结论统一由[当前实现与验证边界](00-当前实现与验证边界.md)维护；本导航不复制状态摘要。各工程知识库维护自身机制、限制和测试入口。

## 核心知识地图

只读 Agent 查询、宿主本地分析与未来云端修复是不同能力。当前实现和证据见[状态页](00-当前实现与验证边界.md)，协议见 [Agent HTTP API](../api/agent-query-api.md)、[MCP API](../api/mcp-api.md)及[分析 API](../api/analysis-api.md)；未来审批/CI 设计见 [Agent 平台方案](../../apm-agent-platform-design.md)。

### 产品与架构

| 主题 | 主要回答 |
|---|---|
| [产品目标与范围](01-产品目标与范围.md) | 为什么建设、首期边界和最小闭环是什么 |
| [总体架构与模块](02-总体架构与模块.md) | 目标拓扑、当前代码边界和技术栈是什么 |
| [架构决策记录](10-架构决策记录.md) | 已接受、暂定和待决策的技术选择是什么 |

### 数据、接口与安全

| 主题 | 主要回答 |
|---|---|
| [事件模型与数据存储](03-事件模型与数据存储.md) | PostgreSQL、ClickHouse、对象存储如何分工，事件如何建模 |
| [上报协议与可靠性](04-上报协议与可靠性.md) | 批量、gzip、校验、错误、重试和去重语义是什么 |
| [查询与 Dashboard](05-查询与Dashboard.md) | Crash、ANR、卡顿和内存查询 API、Grafana 与 Vue 如何分工，统计口径是什么 |
| [安全与隐私](06-安全与隐私.md) | 登录、应用授权、上报 Key、脱敏和多租户边界是什么 |

### 交付与治理

| 主题 | 主要回答 |
|---|---|
| [部署与运维](07-部署与运维.md) | 本地与目标部署拓扑、健康、备份和扩容边界是什么 |
| [测试与质量保障](08-测试与质量保障.md) | 测试分层、最新验证命令和证据边界是什么 |
| [实施路线图](09-实施路线图.md) | 已完成阶段、后续顺序和扩展触发条件是什么 |
| [待确认事项](13-待确认事项.md) | 容量、功能、可靠性和工程决策还缺什么结论 |

### 快速参考

| 主题 | 主要回答 |
|---|---|
| [术语表](11-术语表.md) | 关键缩写、状态和统计概念是什么意思 |
| [常见问题](12-常见问题.md) | 常见选型和边界问题的简短答案是什么 |
| [参考资料](14-参考资料.md) | 原方案、官方资料和仓库专项资料在哪里 |

## 交付与接入文档

云服务器连接参数与历史验证边界见 [SSH 连接说明](../operations/cloud-ssh.md)，操作授权遵循[仓库协作规则](../../AGENTS.md#云服务器访问)。

| 使用者 | 文档入口 |
|---|---|
| Android SDK 开发 | [Android 知识库](../../android/docs/knowledge-base/README.md)、[客户端接入目录](../client-integration/README.md) |
| 后端接口联调 | [服务端 API 目录](../api/README.md) |
| 数据与验收 | [固定数据集](../datasets/README.md)、[跨端验收资料](../validation/README.md)、[后端测试与专项基线](../../backend/docs/knowledge-base/06-测试与质量保障.md) |
| 部署与运维 | [平台部署步骤](07-部署与运维.md)、[SSH/ClickHouse/Grafana/灰度资料](../operations/README.md) |
| 工程开发 | [后端知识库](../../backend/docs/knowledge-base/README.md)、[前端知识库](../../frontend/docs/knowledge-base/README.md)、[Android 知识库](../../android/docs/knowledge-base/README.md) |
| ANR 接入与查询 | [客户端接入](../client-integration/anr-local-collection.md)、[ANR API](../api/anr-api.md)、[Android 专题](../../android/docs/knowledge-base/18-ANR客户端采集与本地报告.md) |
| SDK 远程配置 | [客户端接入](../client-integration/sdk-remote-config.md)、[远程配置 API](../api/sdk-remote-config-api.md)、[跨端验收](../validation/sdk-remote-config.md) |
| Android 符号表 | [符号表管理 API](../api/symbol-api.md)、[构建自动上传与网页管理](../client-integration/symbol-mapping.md) |
| Agent 只读查询 | [查询 Token 管理 API](../api/query-token-api.md)、[Agent HTTP API](../api/agent-query-api.md)、[MCP API](../api/mcp-api.md)、[MCP 运行说明](../../mcp-server/README.md) |
| 本地 Crash 分析 | [Worker 运行](../../agent-skills/apm-crash-analyze/worker/README.md)、[Skill 安装与调用](../../agent-skills/apm-crash-analyze/README.md)、[分阶段验收索引](../validation/analysis/README.md)、[当前代码正式规范](../../openspec/specs/current-code-crash-fix/spec.md) |

## 推荐阅读路径

- 新成员：本页 → [当前实现与验证边界](00-当前实现与验证边界.md) → [产品目标与范围](01-产品目标与范围.md) → [总体架构与模块](02-总体架构与模块.md) → [术语表](11-术语表.md)。
- Android SDK 开发：本页 → [Android 知识库](../../android/docs/knowledge-base/README.md) → [客户端接入目录](../client-integration/README.md) → [事件模型与数据存储](03-事件模型与数据存储.md) → [上报协议与可靠性](04-上报协议与可靠性.md) → [安全与隐私](06-安全与隐私.md)。
- 后端开发：本页 → [当前实现与验证边界](00-当前实现与验证边界.md) → [总体架构与模块](02-总体架构与模块.md) → [上报协议与可靠性](04-上报协议与可靠性.md) → [查询与 Dashboard](05-查询与Dashboard.md) → [测试与质量保障](08-测试与质量保障.md)。
- 前端开发：本页 → [前端知识库](../../frontend/docs/knowledge-base/README.md) → [查询与 Dashboard](05-查询与Dashboard.md) → [安全与隐私](06-安全与隐私.md)。
- 数据与运维：本页 → [事件模型与数据存储](03-事件模型与数据存储.md) → [部署与运维](07-部署与运维.md) → [测试与质量保障](08-测试与质量保障.md)。
- 维护负责人：本页 → [当前实现与验证边界](00-当前实现与验证边界.md) → [实施路线图](09-实施路线图.md) → [架构决策记录](10-架构决策记录.md) → [待确认事项](13-待确认事项.md)。

## 内容归属与维护约定

知识库及 API、客户端、示例、测试说明和导航等配套文档统一通过 [knowledge-sync skill](../../.agents/skills/knowledge-sync/SKILL.md) 更新，普通开发不自动同步文档，必要实现测试仍随代码变更执行。用户可调用 `$knowledge-sync 更新本次变更涉及的知识库及配套文档`，也可指定功能、工程或提交范围；范围不明时先确认，不默认整理全仓。

OpenSpec 归档按 [config.yaml](../../openspec/config.yaml) 的 `change.archive.completed` 生命周期配置执行。Agent 在变更目录成功移入归档后，使用实际归档路径自动调用并等待 `$knowledge-sync`。同步失败时保留归档，单独报告原因并给出重试方式。直接运行 CLI 归档不会触发该动作。以下约定适用于执行文档更新时。

1. 知识库解释当前事实、操作方法与长期约束。修改原有章节时原位更新，删除失效描述，不按任务日期追加“本次/本轮”进度。
2. 平台能力、跨端验收及环境最近核验只在[状态页](00-当前实现与验证边界.md)维护摘要；核验保留日期、版本、范围与限制，更新时替换旧摘要。目录导航不复制状态表；工程概览维护自身能力与实现限制，跨端和部署结论通过链接引用。各工程测试页只保留最近完整基线、条件跳过、可复用的专项证据和证据入口。
3. 普通构建、部署、重启、镜像清理和文档检查的日志与结果留在任务回复或 CI/发布系统，不写入知识库，不为每次成功操作新建记录文件。
4. 只有可复用的故障结论、重要不可逆迁移、独立验收或性能基线需要长期证据时，才在现有专题原位维护；保留环境、复现命令、关键结果与局限，省略完整终端输出、临时路径、测试资源 ID 和重复摘要。正文通过一个稳定入口引用。
5. 关键架构取舍用[ADR](10-架构决策记录.md)记录理由、影响和替代关系；迁移步骤写入部署/存储主题。历史过程由 Git、OpenSpec 归档或已有专项证据承载，不复制成多份时间线。
6. 未确定的生产参数放入[待确认事项](13-待确认事项.md)；已确认内容移到对应主题或 ADR，删除过期待办。区分实现、自动化、外部冒烟与生产验收。
7. API、统计口径与客户端步骤各有唯一正文，知识库解释职责并链接。执行 skill 时根据相关变化同时核对主题、正式契约、示例和测试，不复制完整契约。
8. 新文档使用中文并加入所属入口。修改或合并章节时检查所有引用、本地文件、锚点及代码围栏；不因整理删除有效性能证据或扩大历史验收结论。

## 文档一致性检查

从仓库根运行 `python3 scripts/check-knowledge.py`（Python 3.9 及以上，仅标准库），再运行 `git diff --check`。脚本只读扫描本地行内链接、章节锚点、围栏、同级导航及违规跟踪文件（`.obsidian/` 与二进制制品），核对迁移清单、后端模块清单、Android 默认地址与内存采样协议、前端路由与直连请求入口索引、领域 ADR 替代关系。失败时按输出定位。

脚本按仓库现有 Markdown 和源码格式匹配，不请求外部网址。各接口的实际方法、字段、错误分支、环境与验收结论仍按[维护约定](#内容归属与维护约定)人工核对。

## 工程与知识库边界

仓库根目录负责平台架构、跨端约定、共同数据集与统一开发入口。`backend/`、`frontend/`、`mcp-server/` 和 `android/` 是并列独立工程；Android 内部实现、构建及设备验证见 [Android 知识库](../../android/docs/knowledge-base/README.md)。各端统一使用根 OpenSpec 与根 `.agents/skills/`，Android Studio 单独打开 `android/`。

| 入口 | 唯一维护范围 |
|---|---|
| [后端知识库](../../backend/docs/knowledge-base/README.md) | Java 模块、内部链路、持久化、安全实现、构建配置、后端测试与性能证据 |
| [前端知识库](../../frontend/docs/knowledge-base/README.md) | 页面、路由、状态、前端开发与测试 |
| [Android 知识库](../../android/docs/knowledge-base/README.md) | SDK 内部实现、调用链、示例应用、独立构建、测试与发布验证 |
| [API 文档](../api/README.md) | 对外字段、错误语义与统计口径 |
| [客户端接入](../client-integration/README.md) | Android 构造事件、队列、上传和重试 |

后端、前端与 Android 维护各自内部主题，平台页通过链接引用，避免同一事实在多个目录重复维护。
