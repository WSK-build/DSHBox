#!/usr/bin/env bash
# build_apk.sh - build both install-and-go APK variants.
#
# Usage:
#   tools/build_apk.sh [debug|release]
#
#   variant  default: release (signed with keystore.properties when present)
#
# Output:
#   app/build/outputs/apk/systemWebView/<variant>/dshbox-v<version>-system-release.apk
#   app/build/outputs/apk/gecko/<variant>/dshbox-v<version>-gecko-release.apk
#
# APK 资产边界（运行环境拆分）：
#   - App 自带的只有 android-side 薄层（proot/shmem/loader），随仓库提交在
#     app/src/main/assets/runtime/android-side.tar.zst，脚本**只校验**它入包，
#     不再生成、不再覆盖、不再删除该目录下的已提交资产；
#   - Debian base 与 Node.js 走在线安装或离线运行环境包，DSH 层走独立的
#     npm 在线安装 / 离线导入，三者都不再进 APK，构建脚本也不再要求它们存在。

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
VARIANT="${1:-release}"
case "$VARIANT" in
    debug|release) ;;
    *) echo "invalid variant: $VARIANT (expected debug or release)" >&2; exit 1 ;;
esac
# App 自有的 android-side 薄层（源码内维护，随仓库提交）。
ASSETS_DIR="$ROOT_DIR/app/src/main/assets/runtime"
ASIDE_ASSET="$ASSETS_DIR/android-side.tar.zst"
ASIDE_SIDECAR="$ASIDE_ASSET.sha256"

# 只校验，不改写：assets/runtime 下的 android-side 是仓库资产，
# 构建脚本既不 rm 也不覆盖它（覆盖会让构建结果依赖本地脏状态）。
verify_android_side_asset() {
    echo "==> verifying APP-owned android-side asset (from $ASSETS_DIR)"
    [ -f "$ASIDE_ASSET" ] ||
        { echo "missing android-side asset: $ASIDE_ASSET" >&2; exit 1; }
    [ -f "$ASIDE_SIDECAR" ] ||
        { echo "missing android-side sha256 sidecar: $ASIDE_SIDECAR" >&2; exit 1; }
    local expected actual
    expected="$(awk '{print $1}' "$ASIDE_SIDECAR" | head -1)"
    actual="$(sha256sum "$ASIDE_ASSET" | awk '{print $1}')"
    [ -n "$expected" ] || { echo "empty sha256 sidecar: $ASIDE_SIDECAR" >&2; exit 1; }
    [ "$expected" = "$actual" ] ||
        { echo "android-side sha256 mismatch (sidecar=$expected actual=$actual)" >&2; exit 1; }
    echo "    android-side ok: $actual"
}

verify_android_side_asset

case "$VARIANT" in
    debug)
        TASKS=(":app:assembleSystemWebViewDebug" ":app:assembleGeckoDebug")
        ;;
    release)
        TASKS=(":app:assembleSystemWebViewRelease" ":app:assembleGeckoRelease")
        ;;
esac

echo "==> building both $VARIANT APK variants"
# in-process Kotlin compilation: avoids a kotlin-daemon that may not be able
# to write its state dir (e.g. sandboxed CI/build environments). A larger heap
# plus capped workers keep the build from killing the daemon on small machines.
GRADLE_USER_HOME="${GRADLE_USER_HOME:-$ROOT_DIR/.gradle-home}" \
    "$ROOT_DIR/gradlew" -p "$ROOT_DIR" -Pkotlin.compiler.execution.strategy=in-process \
    -Dorg.gradle.jvmargs="-Xmx5g -XX:MaxMetaspaceSize=1g" \
    -Dorg.gradle.workers.max=4 \
    "${TASKS[@]}"

for FLAVOR in systemWebView gecko; do
    APK_DIR="$ROOT_DIR/app/build/outputs/apk/$FLAVOR/$VARIANT"
    APK="$(find "$APK_DIR" -maxdepth 1 -name '*.apk' -print -quit 2>/dev/null || true)"
    [ -n "$APK" ] && [ -f "$APK" ] || { echo "build produced no APK under $APK_DIR" >&2; exit 1; }

    echo "==> verifying android-side inside $FLAVOR APK"
    unzip -l "$APK" | grep -E "assets/runtime/android-side\.tar\.zst" ||
        { echo "android-side layer missing from $FLAVOR APK" >&2; exit 1; }
    # 大层不得进包（base/node/dsh）：APK 只承载 App 业务代码与 android-side。
    if unzip -l "$APK" | grep -qE "assets/runtime/(base|node)\.tar\.|assets/dsh/"; then
        echo "REFUSING: $FLAVOR APK still carries base/node/dsh runtime layers" >&2
        exit 1
    fi

    echo "==> BUILD-OK: $APK ($(du -h "$APK" | awk '{print $1}'))"
    echo "    sha256: $(sha256sum "$APK" | awk '{print $1}')"
done
