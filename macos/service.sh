#!/bin/bash
set -euo pipefail

project_dir="$(cd -- "$(dirname -- "$0")/.." && pwd -P)"
runtime_dir="${PLANNING_JAVA_RUNTIME_DIR:-$HOME/Library/Application Support/EPC Java}"
config_file="$runtime_dir/epc-java.env"
jar="$project_dir/target/epc-java-0.1.0-SNAPSHOT.jar"

fail() { printf '%s\n' "$*" >&2; exit 1; }
[[ $# -eq 1 ]] || fail '用法：service.sh setup|start-main|start-h5|stop-all'
[[ "$(uname -s)" == Darwin ]] || fail '此启动器用于 macOS。'
umask 077
mkdir -p "$runtime_dir"
if [[ -f "$config_file" ]]; then
  set -a
  # Configuration is a user-owned shell file.
  source "$config_file"
  set +a
fi

java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
jar="${PLANNING_JAVA_JAR:-$jar}"
main_port="${PLANNING_JAVA_PORT:-8110}"
viewer_port="${PLANNING_JAVA_H5_PORT:-8125}"
owner_port="${PLANNING_JAVA_H5_OWNER_PORT:-8126}"

configure_database() {
  if [[ -n "${PLANNING_JAVA_DB_URL:-}" ]]; then
    [[ -n "${PLANNING_JAVA_DB_USER:-}" ]] || fail '缺少 JDBC 数据库账号。'
    return
  fi
  local network_dir="${PLANNING_JAVA_NETWORK_DIR:-}"
  [[ -n "$network_dir" ]] || fail '请配置 PLANNING_JAVA_DB_URL 或 PLANNING_JAVA_NETWORK_DIR。'
  local database="${PLANNING_JAVA_DB_NAME:-epc_java}"
  local PLANNING_PG_HOST= PLANNING_PG_PORT= PLANNING_PG_USER= PLANNING_PG_PASSWORD=
  local socket_path
  [[ "$database" =~ ^(epc_java|planning_java)(_[a-z0-9_]+)?$ ]] || fail '数据库名须为 epc_java(_*) 或 planning_java(_*)。'
  [[ -r "$network_dir/config/pg-local.env" ]] || fail "未找到网络版 PostgreSQL 配置：$network_dir/config/pg-local.env"
  source "$network_dir/config/pg-local.env" || fail '无法读取网络版 PostgreSQL 配置。'
  [[ "$PLANNING_PG_HOST" =~ ^/[a-zA-Z0-9_./-]*$ &&
     "$PLANNING_PG_PORT" =~ ^[0-9]{1,5}$ ]] &&
    ((10#$PLANNING_PG_PORT >= 1 && 10#$PLANNING_PG_PORT <= 65535)) ||
    fail '网络版 PostgreSQL 须配置本机 Unix socket 目录及有效端口。'
  socket_path="${PLANNING_PG_HOST%/}/.s.PGSQL.$PLANNING_PG_PORT"
  [[ -S "$socket_path" ]] || fail "请先启动网络版 PostgreSQL：$socket_path"
  [[ -n "${PLANNING_JAVA_DB_USER:-$PLANNING_PG_USER}" ]] || fail '缺少 Java 版 PostgreSQL 连接账号。'
  export PLANNING_JAVA_DB_URL="jdbc:postgresql://localhost/$database?sslmode=disable&gssEncMode=disable&socketFactory=org.newsclub.net.unix.AFUNIXSocketFactory\$FactoryArg&socketFactoryArg=$socket_path"
  export PLANNING_JAVA_DB_USER="${PLANNING_JAVA_DB_USER:-$PLANNING_PG_USER}"
  export PLANNING_JAVA_DB_PASSWORD="${PLANNING_JAVA_DB_PASSWORD:-$PLANNING_PG_PASSWORD}"
}

check() {
  [[ -f "$jar" ]] || fail "缺少 JAR：$jar"
  "$java_bin" -version 2>&1 | head -n 1 | grep -Eq '"(2[1-9]|[3-9][0-9])([."]|$)' || fail '需要 Java 21 或更高版本。'
  for port in "$main_port" "$viewer_port" "$owner_port"; do
    [[ "$port" =~ ^[0-9]{4,5}$ ]] && ((10#$port >= 1024 && 10#$port <= 65535)) || fail '端口须为 1024 至 65535。'
  done
  [[ "$main_port" != "$viewer_port" && "$viewer_port" != "$owner_port" && "$main_port" != "$owner_port" ]] ||
    fail '主系统、H5 和 H5 管理端口须分别配置。'
}

running() {
  local mode="$1" pid command
  [[ -f "$runtime_dir/$mode.pid" ]] || return 1
  read -r pid < "$runtime_dir/$mode.pid"
  [[ "$pid" =~ ^[0-9]+$ ]] || return 1
  command="$(ps -ww -p "$pid" -o command= 2>/dev/null)" || return 1
  [[ "$command" == *"-Dplanning.launcher.instance=$runtime_dir/$mode "* ]] || return 1
  printf '%s\n' "$pid"
}

available() {
  local port="$1"
  if /usr/sbin/lsof -nP -iTCP:"$port" -sTCP:LISTEN -t >/dev/null 2>&1 ||
     /usr/bin/nc -z -G 1 127.0.0.1 "$port" >/dev/null 2>&1; then
    printf '端口 %s 已被其他服务占用。\n' "$port" >&2
    return 1
  fi
}

start() {
  local mode="$1" port="$2" check_path="$3" pid
  running "$mode" >/dev/null && return 0
  available "$port" || return 1
  PLANNING_JAVA_MIGRATE=false nohup "$java_bin" "-Dplanning.launcher.instance=$runtime_dir/$mode" \
    -jar "$jar" "--spring.profiles.active=$mode" "--server.port=$port" \
    >> "$runtime_dir/$mode.log" 2>&1 </dev/null &
  pid=$!
  printf '%s\n' "$pid" > "$runtime_dir/$mode.pid"
  for ((attempt=0; attempt<40; attempt++)); do
    if ! kill -0 "$pid" 2>/dev/null; then
      rm -f "$runtime_dir/$mode.pid"
      printf '服务启动失败，日志位于 %s/%s.log\n' "$runtime_dir" "$mode" >&2
      return 1
    fi
    if curl -fsS --max-time 1 "http://127.0.0.1:$port$check_path" >/dev/null; then
      return 0
    fi
    sleep 0.5
  done
  stop "$mode"
  printf '服务启动超时，日志位于 %s/%s.log\n' "$runtime_dir" "$mode" >&2
  return 1
}

stop() {
  local mode="$1" pid
  if pid="$(running "$mode")"; then
    kill "$pid"
    for ((attempt=0; attempt<30; attempt++)); do
      running "$mode" >/dev/null || break
      sleep 0.25
    done
    if running "$mode" >/dev/null; then
      printf '服务仍在停止：%s\n' "$mode" >&2
      return 1
    fi
  fi
  rm -f "$runtime_dir/$mode.pid"
}

case "$1" in
  setup)
    check
    [[ -n "${PLANNING_JAVA_DB_URL:-}" ]] || fail '请在独立实例中准备 Java 备用库，完成迁移后再恢复到共享服务。'
    configure_database
    PLANNING_JAVA_MIGRATE=true "$java_bin" -jar "$jar" --spring.main.web-application-type=none
    ;;
  start-main)
    check
    [[ -f "${PLANNING_JAVA_ROLES_FILE:-}" ]] || fail '缺少 Java 版角色配置文件。'
    configure_database
    start main "$main_port" /api/health
    open "http://127.0.0.1:$main_port/"
    ;;
  start-h5)
    check
    configure_database
    viewer_was_running=false
    if running h5 >/dev/null; then viewer_was_running=true; fi
    start h5 "$viewer_port" /
    if ! start h5-owner "$owner_port" /; then
      if [[ "$viewer_was_running" == false ]]; then stop h5; fi
      exit 1
    fi
    open "http://127.0.0.1:$viewer_port/" "http://127.0.0.1:$owner_port/"
    ;;
  stop-all)
    result=0
    for mode in h5-owner h5 main; do stop "$mode" || result=1; done
    exit "$result"
    ;;
  *) fail "无法识别的操作：$1" ;;
esac
