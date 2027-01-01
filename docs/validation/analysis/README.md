# 单事件分析验收索引

本目录按阶段保存验收证据。当前实现、环境最近核验和工程完整基线分别见[平台状态](../../knowledge-base/00-当前实现与验证边界.md)、[后端测试](../../../backend/docs/knowledge-base/06-测试与质量保障.md)和[前端测试](../../../frontend/docs/knowledge-base/06-测试与质量保障.md)。文档整理不代表重新执行测试或更新环境状态。

## 当前流程与证据

当前方案由任意已配置统一 Skill `apm-analyze`（0.7.0，含按事件类型按需加载的 `references/{crash,anr,jank,memory-leak}.md`）的 AI Agent 宿主直接读取当前工作区，明确授权后编辑和测试；覆盖 JVM/Native fatal Crash、ANR、卡顿（Jank）与内存泄漏（Memory Leak）五类单事件现场。Python 工具管理本地配置、按规范详情页链接、问题页 `?eventId=` 链接或 `--type` + `eventId` 直连拉取脱敏主证据（v4）与各类型按需诊断分区、提交时引用核对、幂等回传主报告（v6）与先分析后修复挂接记录（`submit-repair`），不再使用网页预建任务、租约、后台看护、人工停止门禁或独立 Worker 凭据。源码引用、修改和验证均为宿主自报，报告保存成功不等于修复有效或与历史 APK 一致。操作说明只在 [Skill 安装与调用](../../../agent-skills/apm-analyze/README.md)和 [Worker 运行说明](../../../agent-skills/apm-analyze/worker/README.md)维护。

| 阶段 | 证据入口 | 验证边界 |
|---|---|---|
| 2027-01-01 多事件统一 AI 分析与修复闭环 | [多事件归档验收边界](../../../openspec/changes/archive/2027-01-01-expand-multi-event-ai-analysis/tasks.md#本次验收边界) | `apm-analyze` 0.7.0、证据 4/报告 6、V30 迁移、JVM/Native Crash 与 ANR/Jank/Memory Leak 五类事件取证与按需分区、24 文件 ZIP 下载与中文空格目录 `doctor` 校验、五详情页浏览器展示及独立工作区 JVM 修复与 `submit-repair` 闭环；未验证新会话裸链接自动选技能、真机复现或生产容量 |
| 2027-01-01 简化无任务本地分析与挂接修复（历史） | [简化变更归档验收边界](../../../openspec/changes/archive/2027-01-01-simplify-local-crash-analysis/tasks.md#本次验收边界) | 当时 Worker 0.6.0、证据 3/报告 5、V28/V29 迁移、按需诊断分区、先分析后修复 `submit-repair`、独立目录 ZIP 安装、隔离浏览器与本地 Docker Codex 裸链接自动闭环；旧表与协议已在 V30 升级替换 |
| 2026-11-05 单份证据（历史） | [后台还原隔离验收](../background-crash/README.md) | 当时 Worker 0.5.0、证据 3/报告 4、真实 HTTP 与旧任务面板；旧任务接口已在 V28 移除 |
| 2026-10-04 宿主直接读取（历史） | [宿主直接读取源码增量](current-code-validation.md#2026-10-04-宿主直接读取源码增量) | Python 0.4.0、版本 4 报告、受控修复及合成 API 页面；不是生产修复质量 |
| 2026-10-04 云端控制面 | [云端发布与验收](cloud-current-code-validation.md) | 任务、凭据、报告及真实页面的有限闭环；没有云端修复执行器，旧数据和备份已重置 |
| 2026-10-03 当前工作区模式 | [当前代码分析与本地修复](current-code-validation.md) | 受控修复与证据不足零修改；早期快照/补丁工具及文件数只属于该阶段 |
| 2026-10-02 宿主 Agent | [宿主直接分析](host-analysis-validation.md) | 当时固定提交材料、真实 Codex 报告与停止未知；不是当前 Python 工具集 |
| Skill 自然语言入口 | [Skill 验收](skill-validation.md) | 当时宿主加载、受控行为与真实任务 |
| Skill 安装与配置交付 | [交付验收](skill-package-validation.md)、[配置增量](current-code-validation.md#skill-本地配置增量验收) | 当时独立安装、配置保留及受控 HTTP；文件数和测试数按各执行阶段解释 |

## 历史质量证据

[原始闭环、五个受控样本及面板截图](historical-analysis-validation.md)完整保留原构建、事件、人工核验、格式/引用失败、测试数字和限制。质量结论只适用于该阶段，不能外推当前宿主流程或生产准确率。

返回[跨端验收资料](../README.md)或[项目文档导航](../../README.md)。
