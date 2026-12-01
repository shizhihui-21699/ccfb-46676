#!/usr/bin/env bash
# 一键演示：./run.sh            （等同 demo）
#         ./run.sh demo [参数]  跑 6 个样例
#         ./run.sh mock-server [port]
#         ./run.sh process <文件> [选项]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
"$ROOT/build.sh"

# shellcheck disable=SC1091
source "$ROOT/target/run.env"

exec "$JAVA_BIN" \
  -Dfile.encoding=UTF-8 \
  -Dstdout.encoding=UTF-8 \
  -Dstderr.encoding=UTF-8 \
  -cp "$CLASSES" \
  com.example.buoy.Main "$@"
