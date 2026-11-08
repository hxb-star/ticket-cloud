#!/usr/bin/env bash
# 构建全部模块。
# 用法：
#   scripts/build.sh              构建并跑测试
#   scripts/build.sh --skip-tests 构建跳过测试
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

SKIP_TESTS=0
[ "${1:-}" = "--skip-tests" ] && SKIP_TESTS=1

# Windows 上正在运行的 jar 会锁住 target 目录，clean 必须先停服务。
echo "== 停止正在运行的微服务 =="
"$ROOT/scripts/stop-services.sh" || true

if [ "$SKIP_TESTS" -eq 1 ]; then
  echo "== mvn clean install -DskipTests =="
  mvn -q clean install -DskipTests
else
  echo "== mvn clean install =="
  mvn -q clean install
fi

echo "构建完成"
