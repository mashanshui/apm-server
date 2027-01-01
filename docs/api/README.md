# 服务端 API 文档

本目录集中保存已经发布的服务端 HTTP 接口契约、请求与响应字段、统计口径和错误语义。客户端如何采集、持久化、重试和上传数据，统一从[客户端接入文档](../client-integration/README.md)进入。

跨入口身份约定：JSON 批量事件、卡顿 manifest 和内存报告 metadata 的 `processId` 均为必填 UUID v4；服务端不从 Android 数值 PID、进程名称或上传连接补值。内存报告原有可选 `sessionId` 边界保持不变。

## 文档目录

| 领域 | 文档 | 主要内容 |
|---|---|---|
| 应用总览 | [前台观测和总览](health-overview-api.md) | 主进程启动、前台活跃、覆盖率及 Crash、ANR 发生率 |
| 版本分析 | [版本质量对比](version-comparison-api.md) | 版本列表、双版趋势、问题分类、处理状态与修复核验筛选 |
| 问题跟踪 | [问题跟踪 API](issue-tracking-api.md) | 正式归组 JVM Crash/ANR 的处理状态、负责人、修复版本锚点、实时修复核验、乐观锁与变更审计 |
| 批次传输 | [JSON/gzip 内容编码与限制](crash-api.md#内容编码与大小限制) | 公共事件批次的编码、实际线上/解压大小及失败语义 |
| 通用错误 | [框架请求错误](request-errors.md) | MVC 正文、参数、校验、405/415 与安全边界 |
| 登录与应用 | [登录与应用管理 API](app-api.md) | Session、平台用户管理、应用创建与成员管理、不可变包名、永久 Key 与按权限查询 |
| 用户分析 | [用户分析查询 API](user-analysis-api.md) | 应用内九类数据、身份筛选、双时间和游标分页 |
| SDK 远程配置 | [SDK 远程配置 API](sdk-remote-config-api.md) | 应用级读写、参数边界、App Key 拉取及 ETag 协商 |
| 应用 Agent 凭据 | [应用 Agent Token 管理 API](query-token-api.md) | 应用 Agent Token（`apm_qt_`）创建、分页列表、撤销、期限、双开关放行及一次展示 |
| Agent 查询 | [Agent 只读查询 HTTP API](agent-query-api.md) | Token 复用、19 个 GET 入口、配额和错误 |
| 本地分析 | [单事件分析 API](analysis-api.md) | 覆盖 Crash（JVM/Native fatal）、ANR、Jank、Memory Leak 的直连取证（v4）与按需诊断、幂等回传主报告/追加修复（v6）、Skill 下载与 30 天清理 |
| MCP | [APM 查询 MCP 工具 API](mcp-api.md) | 19 个只读工具、结构化证据、片段续读和结果边界 |
| Crash | [Crash API 与统计公式](crash-api.md) | JVM/Native 批量上报、总览、趋势、Issue、事件详情和统计状态 |
| Crash | [Crash 上报错误码](crash-error-codes.md) | 批次级/事件级错误、部分接受和重试语义 |
| ANR | [ANR 上报与查询 API](anr-api.md) | 独立批次事件、主线程归组、趋势、问题分页、上报与 Java 还原状态 |
| 卡顿监控 | [卡顿监控服务端协议与查询 API](jank-server-api.md) | 卡顿 ZIP 落库、Issue、FPS、挂起率、趋势和多维查询 |
| 卡顿接收 | [卡顿压缩包解析与落库 API](stack-artifact-api.md) | `.rheajank.zip`、应用 Key、服务端派生质量、幂等和错误语义 |
| 内存指标 | [内存指标上传与查询 API](memory-metrics-api.md) | PSS、VSS、Java 堆运行峰值补报、概览、高峰值运行、趋势、筛选、统计和错误语义 |
| 内存异常 | [内存泄漏报告 API](memory-leak-reports-api.md) | multipart 的 metadata/report 文件、可选 HPROF 保存、问题聚合、趋势及报告列表/详情；不解析 HPROF |
| Android 符号表 | [Android 符号表管理 API](symbol-api.md) | 版本默认/专用 mapping、SO ZIP 原子批次、受限构建自动上传、上传来源审计、版本总览及明细分页、旧记录清理、条件替换/删除和 JVM/Native 双进度 |

## 文档边界

- 本目录记录服务端正式契约；代码、控制器和 JSON Schema 是当前实现事实来源。
- Android SDK 对接步骤放在 `docs/client-integration/`，不在 API 文档中重复维护客户端队列与采集实现。
- 固定样本见[数据集目录](../datasets/README.md)，数据库初始化与部署见[运维资料](../operations/README.md)，独立跨端证据见[验收资料](../validation/README.md)；后端性能基线由[后端知识库](../../backend/docs/knowledge-base/README.md)维护，通过对应 API 文档建立链接。
- API、错误码或统计口径变化仍需随实现更新对应控制器测试；API 正文、专项文档、示例及[平台知识库](../knowledge-base/README.md)统一通过 [knowledge-sync skill](../../.agents/skills/knowledge-sync/SKILL.md) 手动核对与更新，普通开发不自动同步文档。调用方式及归档同步规则见[平台维护约定](../knowledge-base/README.md#内容归属与维护约定)。
