#!/usr/bin/env bash
# 优小智后端服务端启动脚本
# 用法：
#   ./scripts/start-server.sh            # 前台启动，Ctrl+C 停止
#   ./scripts/start-server.sh --daemon   # 后台启动，日志写入 logs/server.log
#
# 仓库根目录默认按脚本位置推导（scripts/..），也可用环境变量 PROJECT_DIR 覆盖。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="${PROJECT_DIR:-$(cd "$SCRIPT_DIR/.." && pwd)}"
JAR_PATH="$PROJECT_DIR/target/youxiaozhi-0.1.0-SNAPSHOT.jar"
ENV_FILE="$PROJECT_DIR/.env"
LOG_DIR="$PROJECT_DIR/logs"
LOG_FILE="$LOG_DIR/server.log"
PID_FILE="$LOG_DIR/server.pid"

DAEMON=0
if [[ "${1:-}" == "--daemon" ]]; then
  DAEMON=1
  shift
fi

if [[ ! -f "$JAR_PATH" ]]; then
  echo "[ERROR] 未找到可执行 JAR：$JAR_PATH" >&2
  echo "请先在 $PROJECT_DIR 执行：mvn -q -DskipTests package" >&2
  exit 1
fi

cd "$PROJECT_DIR"

# 加载本地环境变量（.env 已被 .gitignore 忽略）
if [[ -f "$ENV_FILE" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "$ENV_FILE"
  set +a
fi

if [[ "$DAEMON" -eq 1 ]]; then
  mkdir -p "$LOG_DIR"
  if [[ -f "$PID_FILE" ]] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "[ERROR] 服务已在运行，PID=$(cat "$PID_FILE")" >&2
    exit 1
  fi
  nohup java -jar "$JAR_PATH" "$@" >>"$LOG_FILE" 2>&1 &
  echo $! >"$PID_FILE"
  echo "[OK] 后端已后台启动，PID=$(cat "$PID_FILE")"
  echo "     日志：tail -f $LOG_FILE"
  echo "     停止：kill $(cat "$PID_FILE")"
else
  exec java -jar "$JAR_PATH" "$@"
fi
