#!/usr/bin/env bash
# 环境检查：JDK / Maven / Docker / 端口占用。
# 只做检查，不修改任何东西。
set -euo pipefail

FAIL=0

echo "== JDK =="
if command -v java >/dev/null 2>&1; then
  java -version 2>&1 | head -1
  JAVA_MAJOR=$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -1)
  if [ "${JAVA_MAJOR:-0}" -lt 17 ]; then
    echo "  ✗ 需要 JDK 17+，当前 ${JAVA_MAJOR:-未知}"
    FAIL=1
  fi
else
  echo "  ✗ 找不到 java"
  FAIL=1
fi

echo "== Maven =="
if command -v mvn >/dev/null 2>&1; then
  mvn -version 2>&1 | head -1
else
  echo "  ✗ 找不到 mvn"
  FAIL=1
fi

echo "== Docker =="
if docker info >/dev/null 2>&1; then
  docker version --format '  client {{.Client.Version}} / server {{.Server.Version}}' 2>/dev/null || echo "  Docker 可用"
else
  echo "  ✗ Docker Desktop 未启动"
  FAIL=1
fi

echo "== 端口占用 =="
PORTS="8080 8081 8082 8083 8084 8085 8086 8087 3307 6379 8848 8849 8091 8858 9411 9092 9876 18081 9200 5601 9090 3000 9093"
BUSY=0
for p in $PORTS; do
  if command -v netstat >/dev/null 2>&1; then
    if netstat -ano 2>/dev/null | grep -q "LISTENING.*:$p "; then
      echo "  端口 $p 已被占用"
      BUSY=1
    fi
  fi
done
[ "$BUSY" -eq 0 ] && echo "  全部空闲"

echo
if [ "$FAIL" -eq 0 ]; then
  echo "环境检查通过"
else
  echo "环境检查未通过"
  exit 1
fi
