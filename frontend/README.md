# Android APM 前端

这是 Android APM 的 Web 控制台工程，使用 Vue 3、TypeScript、Vite 和 ECharts。当前覆盖邮箱登录、应用工作区、应用总览、版本质量对比、Crash（JVM 与 Native）、ANR、卡顿监控（问题列表、FPS 与前台挂起率）、内存监控（概述、运行峰值与泄漏报告）、用户分析、SDK 远程配置、符号表管理、只读 Agent 查询 Token 管理以及单事件本地分析入口。架构、页面、API 消费、联调、测试、部署与维护约定统一记录在[前端知识库](docs/knowledge-base/README.md)。

## 快速启动

在仓库根目录执行：

```bash
./scripts/start-dev.sh
```

浏览器访问 <http://127.0.0.1:8080/login>，使用引导管理员登录后进入应用列表，再创建或选择应用进入分析工作区。停止本地服务：

```bash
./scripts/stop-dev.sh
```

需要重新构建后端和前端产物时：

```bash
./scripts/start-dev.sh --build
```

依赖安装、分别启动、固定数据准备和常见问题见[本地开发与联调](docs/knowledge-base/05-本地开发与联调.md)。

## 常用验证

在 `frontend/` 目录执行：

```bash
npm run typecheck
npm test
npm run build
```

测试范围和验收边界见[测试与质量保障](docs/knowledge-base/06-测试与质量保障.md)。
