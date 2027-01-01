# Agent Skill 交付

当前提供统一分析 Skill [apm-analyze](apm-analyze/README.md)（`0.7.0`）：覆盖 JVM/Native fatal Crash、ANR、卡顿（Jank）与内存泄漏（Memory Leak）五类单事件现场。宿主 Agent 按需加载 `SKILL.md` 及对应事件类型的 `references/{crash,anr,jank,memory-leak}.md`，在当前工作区直接读取源码并在明确授权后编辑与验证；随附 Python 工具负责配置核对、事件链接解析、直连取证（v4）与按需分区拉取、提交时源码引用核对以及主报告/追加修复记录（v6）的断网幂等回传。

## 生成安装包

在仓库根目录运行：

```sh
# 仅打包明确列出的公开文件，默认产物目录由 Git 忽略。
python3 scripts/package-agent-skill.py
```

生成 `build/agent-skills/apm-analyze.zip`（共 24 个公开文件），解压后将完整 `apm-analyze/` 目录放到宿主实际 Skill 安装目录。打包脚本需要 Python 3.9+。ZIP 包含精简 `SKILL.md`、4 份专项 `references/*.md`、统一启动脚本、生产源码与锁定依赖；另外固定生成空的 `config.local.json`（POSIX `0600` 权限）并收录 Git 忽略规则，不读取用户本地配置；不包含本地凭据、虚拟环境、开发测试、旧执行器或真实验收数据。

后端构建（`processResources` → `packageAnalyzeSkill` 任务）也会自动调用该脚本将模板包打入服务端 JAR，已登录用户可直接从 Web 控制台「应用设置 → 应用 Agent Token」面板点击「下载 AI 分析 Skill」获取已自动预填当前 `platformUrl`（`agentToken` 留空、`0600` 权限）的安装包。

## 开发位置

Worker 唯一源码位于 `apm-analyze/worker`。导出 ZIP 不含开发符号链接，独立安装不依赖仓库内开发入口。

Worker 测试从 `agent-skills/apm-analyze/worker` 执行 `uv run --locked pytest`。导出包只安装生产依赖，测试留在开发仓库，历史验收记录见 [分析验收索引](../docs/validation/analysis/README.md)。不要把开发目录递归压缩作为发布包，始终使用上述打包命令。

配置、升级保留本地配置及多事件使用说明见 [apm-analyze 说明](apm-analyze/README.md) 与 [Worker 说明](apm-analyze/worker/README.md)。首次配置不足时工具会提示文件位置且不联网；`doctor` 不输出秘密。
