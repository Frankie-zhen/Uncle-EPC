#!/bin/bash
set -euo pipefail
project_dir="$(cd -- "$(dirname -- "$0")/.." && pwd -P)"
app="${1:-$project_dir/target/嘴欠叔叔搞备件 EPC.app}"
[[ "$(uname -s)" == Darwin ]] || { printf '需要 macOS 的 osacompile。\n' >&2; exit 1; }
[[ ! -e "$app" ]] || { printf '已存在：%s\n' "$app" >&2; exit 1; }
mkdir -p "$(dirname -- "$app")"
osacompile -o "$app" "$project_dir/macos/launcher.applescript"
mkdir -p "$app/Contents/Resources/macos"
cp "$project_dir/macos/service.sh" "$app/Contents/Resources/macos/"
cp "$project_dir/target/epc-java-0.1.0-SNAPSHOT.jar" "$app/Contents/Resources/"
/usr/bin/codesign --force --sign - "$app"
printf '%s\n' "$app"
