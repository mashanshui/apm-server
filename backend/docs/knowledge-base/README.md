# 后端知识库

本目录维护后端实现、存储、安全、构建和测试；平台架构与跨端编排由[平台知识库](../../../docs/knowledge-base/README.md)维护，公开字段与错误以[API 文档](../../../docs/api/README.md)为准，客户端步骤见[接入目录](../../../docs/client-integration/README.md)。

文中工程路径默认相对仓库根目录，Java 包路径按各页说明；Markdown 链接相对当前文件。

按功能查找其他工程、契约与验收资料，见[跨端功能导航](../../../docs/knowledge-base/15-跨端功能导航.md)。

## 主题导航

| 问题 | 入口 |
|---|---|
| 当前实现与限制 | [当前实现与验证边界](00-当前实现与验证边界.md) |
| Java 模块与依赖 | [工程结构与模块边界](01-工程结构与模块边界.md) |
| 内部接收/查询过程 | [接收解析与查询链路](02-接收解析与查询链路.md) |
| 表结构、适配器与迁移 | [持久化与数据库迁移](03-持久化与数据库迁移.md) |
| 认证、凭据、授权和脱敏 | [认证授权与安全实现](04-认证授权与安全实现.md) |
| 构建、配置、独立运行与排障 | [构建配置与本地运行](05-构建配置与本地运行.md) |
| 测试命令、条件专项与证据 | [测试与质量保障](06-测试与质量保障.md) |
| 版本 mapping、SO 批次、文件租约与 Retrace | [符号表实现](symbol-mapping.md) |
| 宿主分析、Run、停止与恢复 | [单事件分析实现](local-analysis.md) |
| FPS/挂起率 JVM 与固定集基线 | [卡顿指标基线](jank-performance-baseline.md) |
| Crash 下推与资源拒绝 | [Crash 查询基线](crash-query-performance-baseline.md) |
| Jank/报告查询计划和合成资源边界 | [查询正确性与资源验收](backend-api-query-validation.md) |

## 阅读与维护

本知识库及配套文档通过仓库级 [knowledge-sync skill](../../../.agents/skills/knowledge-sync/SKILL.md) 手动更新，普通开发不自动同步；调用方式及归档同步规则见[平台维护约定](../../../docs/knowledge-base/README.md#内容归属与维护约定)。

新成员按“当前实现 → 工程结构 → 处理链路 → 存储/安全 → 构建/测试”阅读；页面和浏览器细节见[前端知识库](../../../frontend/docs/knowledge-base/README.md)。

维护当前说明时原位修订，删除已失效描述，不在页首/页尾逐轮追加进度、测试计数、部署结果或内容迁移清单。日常操作输出留在任务结果/CI；有复现价值的专项基线保留日期、环境、命令、关键测量与限制，在本导航登记唯一入口。关键架构取舍由[平台决策](../../../docs/knowledge-base/10-架构决策记录.md)维护，具体规则遵循[平台维护约定](../../../docs/knowledge-base/README.md#内容归属与维护约定)。
