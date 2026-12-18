#!/usr/bin/env bash
# 在受控构建机执行，缺少数据库或固定制品直接失败。
set -euo pipefail
cd "$(dirname "$0")/.."
docker info >/dev/null
# 验证预置处理器与仓库基线一致。
processor="$HOME/.m2/repository/io/github/mashanshui/rhea-trace-processor/1.0.4/rhea-trace-processor-1.0.4.jar"
printf '%s  %s\n' c6601c0df2592612747e4e36fe24dc628533abb7f6a6cbb1fae70ab36f8e01c9 "$processor" | shasum -a 256 -c -
# 每次调用都重新执行包含隔离容器的测试。
bash backend/gradlew -p backend test --rerun
bash android/gradlew -p android :performance-sdk:testDebugUnitTest :performance-crash:testDebugUnitTest
(
  cd frontend
  npm ci
  npm test
  npm run typecheck
  npm run build
)
# 仅导出用例名、状态和耗时，原始数据库日志不能进入 CI 附件。
python3 scripts/health-reports.py
echo '应用总览跨端回归通过'
