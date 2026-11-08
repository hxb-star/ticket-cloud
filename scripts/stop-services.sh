#!/usr/bin/env bash
# 停止 start-services.sh 启动的微服务（按 jar 命令行匹配）。
# 找不到进程时视为成功（脚本要幂等）。
#
# 不能按端口 + `netstat ... LISTENING` 判断：本机 Windows 版本的 netstat 会把
# 监听 socket 漏报/错报成 ESTABLISHED 或状态 0，导致端口上明明有服务却被判为
# "没有运行中的微服务"。改为直接匹配 java 进程命令行里的服务 jar 名，跨平台也更准。
set -euo pipefail

SERVICES=(
  ticket-user-service
  ticket-movie-service
  ticket-seat-service
  ticket-order-service
  ticket-payment-service
  ticket-notification-service
  ticket-gateway
)
STOPPED=0

find_pids() {
  local name="$1"
  if command -v taskkill >/dev/null 2>&1; then
    local ps=powershell
    command -v powershell >/dev/null 2>&1 || ps=powershell.exe
    "$ps" -NoProfile -Command \
      "Get-CimInstance Win32_Process -Filter \"name='java.exe'\" | Where-Object { \$_.CommandLine -like '*$name-*.jar*' } | ForEach-Object { \$_.ProcessId }" \
      2>/dev/null || true
  else
    pgrep -f -- "$name-[0-9].*\.jar" 2>/dev/null || true
  fi
}

for name in "${SERVICES[@]}"; do
  PIDS="$(find_pids "$name")"
  for pid in $PIDS; do
    if command -v taskkill >/dev/null 2>&1; then
      taskkill //F //PID "$pid" >/dev/null 2>&1 || true
    else
      kill -9 "$pid" >/dev/null 2>&1 || true
    fi
    echo "已停止 $name ($pid)"
    STOPPED=$((STOPPED + 1))
  done
done

[ "$STOPPED" -eq 0 ] && echo "没有运行中的微服务"
echo "微服务已停止"
