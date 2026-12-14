#!/usr/bin/env bash
# FCL-Easy · 构建脚本
#
# 用法（在仓库根目录）：
#   bash build.sh                          # 默认 :FCL:assembleFordebug
#   bash build.sh :FCL:assembleRelease     # release 变体
#   bash build.sh :FCL:testFordebugUnitTest # 只跑单元测试
#
# 环境约定：
#   - JDK 17（项目 Java/Kotlin 目标为 17）。
#   - Android SDK：设置 ANDROID_HOME（或 ANDROID_SDK_ROOT），并安装 platform 35 与 build-tools 35.0.0。
#   - 可选：FCL_BUILD_ENV=/path/to/env.sh。存在时才 source，用于 Termux 等需要先准备 JDK/SDK 的环境。
#   - 可选：AAPT2=/path/to/aapt2 覆盖自动探测结果。
#   - 可选：FCL_BUILD_LOG=/path/to/build.log 覆盖日志位置（默认 build/fcl-easy-build.log）。
#
# Termux/Bionic 备忘：
#   AGP 从 Maven 下载的 aapt2 是 x86-64 ELF，arm64 设备上无法执行；因此本脚本默认强制使用
#   $ANDROID_HOME/build-tools/35.0.0/aapt2。请通过 FCL_BUILD_ENV 或当前 shell 准备 JDK 与 SDK。
#   通用 Linux/macOS 环境无需 FCL_BUILD_ENV，直接使用已安装的 JDK 与 Android SDK 即可。
#
# 同一项目禁止并发构建：执行前先 pgrep -af gradle 确认没有别的构建在跑。
set -u

PROJ_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# 可选：加载本机构建环境脚本（不写死任何路径）。
if [ -n "${FCL_BUILD_ENV:-}" ]; then
  if [ -f "$FCL_BUILD_ENV" ]; then
    # shellcheck source=/dev/null
    . "$FCL_BUILD_ENV"
  else
    echo "[x] FCL_BUILD_ENV 指向的文件不存在：$FCL_BUILD_ENV" >&2
    exit 1
  fi
fi

# Java：优先 JAVA_HOME，其次 PATH 中的 java。
if [ -n "${JAVA_HOME:-}" ] && [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "[!] JAVA_HOME 无效（$JAVA_HOME/bin/java 不存在），改用 PATH 中的 java。" >&2
  unset JAVA_HOME
fi
if [ -z "${JAVA_HOME:-}" ] && ! command -v java >/dev/null 2>&1; then
  echo "[x] 找不到 Java。请安装 JDK 17，并设置 JAVA_HOME 或把 java 加入 PATH。" >&2
  exit 1
fi

# Android SDK：ANDROID_HOME 优先，兼容 ANDROID_SDK_ROOT。
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$ANDROID_HOME" ] || [ ! -d "$ANDROID_HOME" ]; then
  echo "[x] 找不到 Android SDK。请设置 ANDROID_HOME（或 ANDROID_SDK_ROOT）指向 SDK 目录，并安装 platform 35 与 build-tools 35.0.0。" >&2
  exit 1
fi
export ANDROID_HOME
export ANDROID_SDK_ROOT="$ANDROID_HOME"

# aapt2：优先 build-tools 35.0.0，找不到再取已安装的最高版本；也可用 AAPT2 指定。
if [ -z "${AAPT2:-}" ]; then
  if [ -x "$ANDROID_HOME/build-tools/35.0.0/aapt2" ]; then
    AAPT2="$ANDROID_HOME/build-tools/35.0.0/aapt2"
  else
    AAPT2="$(ls -1 "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -n 1)"
  fi
fi
if [ -z "${AAPT2:-}" ] || [ ! -x "$AAPT2" ]; then
  echo "[x] 找不到可执行的 aapt2。请安装 Android SDK Build-Tools 35.0.0，或用 AAPT2 环境变量指定路径。" >&2
  exit 1
fi
export AAPT2

TMP_DIR="${TMPDIR:-${HOME:-/tmp}/tmp}"
export JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$TMP_DIR"
export GRADLE_OPTS="-Djava.io.tmpdir=$TMP_DIR -Dfile.encoding=UTF-8"

LOG="${FCL_BUILD_LOG:-$PROJ_DIR/build/fcl-easy-build.log}"
mkdir -p "$(dirname "$LOG")" "$TMP_DIR"

if [ $# -eq 0 ]; then
  set -- :FCL:assembleFordebug
fi

cd "$PROJ_DIR" || exit 1

# 必须先删旧 APK：AGP 的增量打包会保留已移除条目的数据块，
# 实测删掉三套 JRE 后 APK 只小了 722 字节，实际内容却少了 74MB。
find FCL/build/outputs/apk -type f -name '*.apk' -delete 2>/dev/null || true

sh ./gradlew "$@" \
  -Darch=arm64 \
  -Pandroid.aapt2FromMavenOverride="$AAPT2" \
  --console=plain 2>&1 | tee "$LOG"

STATUS=${PIPESTATUS[0]}
echo "BUILD EXIT=$STATUS"
exit "$STATUS"
