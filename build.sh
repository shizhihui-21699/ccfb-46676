#!/usr/bin/env bash
# 编译整个项目到 target/classes，并复制资源。零第三方依赖，JDK 17+。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="$ROOT/target"
CLASSES="$BUILD_DIR/classes"

# ---- 探测 javac / java：优先 Homebrew JDK，其次 JAVA_HOME，最后 PATH（需实际可运行，避开 /usr/bin 占位 stub）----
jdk_ok() {
  [ -x "$1" ] && "$1" -version >/dev/null 2>&1
}
find_jdk() {
  for home in \
    /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home \
    /usr/local/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home; do
    if jdk_ok "$home/bin/javac" && jdk_ok "$home/bin/java"; then
      echo "$home/bin/java|$home/bin/javac"
      return 0
    fi
  done
  if [ -n "${JAVA_HOME:-}" ] && jdk_ok "$JAVA_HOME/bin/javac"; then
    echo "$JAVA_HOME/bin/java|$JAVA_HOME/bin/javac"
    return 0
  fi
  if command -v javac >/dev/null 2>&1 && command -v java >/dev/null 2>&1; then
    jb="$(command -v java)"; cb="$(command -v javac)"
    if jdk_ok "$cb" && jdk_ok "$jb"; then
      echo "$jb|$cb"
      return 0
    fi
  fi
  if [ -d /Library/Java/JavaVirtualMachines ]; then
    jh="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
    if [ -n "$jh" ] && jdk_ok "$jh/bin/javac"; then
      echo "$jh/bin/java|$jh/bin/javac"
      return 0
    fi
  fi
  echo ""
}

JDK_PAIR="$(find_jdk)"
if [ -z "$JDK_PAIR" ]; then
  echo "ERROR: 找不到 JDK 17+（需要 javac）。可安装：brew install openjdk@17 或设置 JAVA_HOME。" >&2
  exit 1
fi
JAVA_BIN="${JDK_PAIR%%|*}"
JAVAC_BIN="${JDK_PAIR##*|}"
echo "使用 JDK: $("$JAVA_BIN" -version 2>&1 | head -1)"

mkdir -p "$CLASSES"
find "$ROOT/src/main/java" -name '*.java' > "$BUILD_DIR/sources.txt"
"$JAVAC_BIN" -encoding UTF-8 --release 17 -d "$CLASSES" @"$BUILD_DIR/sources.txt"
cp -R "$ROOT/src/main/resources/." "$CLASSES/"

cat > "$BUILD_DIR/run.env" <<EOF
JAVA_BIN="$JAVA_BIN"
CLASSES="$CLASSES"
EOF
echo "编译完成：$CLASSES"
