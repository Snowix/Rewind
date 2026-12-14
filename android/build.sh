#!/usr/bin/env bash
# ============================================================
#  拾光机 Rewind — arm64-v8a APK build
#  Pure Android SDK toolchain. No Gradle, no AndroidX, no network.
#
#  用法： bash build.sh            → dev 包（默认，dist/Rewind-dev-…apk）
#         bash build.sh release    → 正式包（dist/Rewind-1.1.0_github_release-arm64-v8a.apk）
#  只有明确要求 release 时才构建 release。
# ============================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

MODE="${1:-dev}"
case "$MODE" in
  release|rel) MODE=release ;;
  dev|debug|"") MODE=dev ;;
  *) echo "未知构建模式：$MODE（只支持 dev / release）" >&2; exit 2 ;;
esac
VERSION_CODE=2
if [ "$MODE" = release ]; then
  VERSION_NAME="1.1.0_github_release"
  OUT="dist/Rewind-1.1.0_github_release-arm64-v8a.apk"
else
  VERSION_NAME="1.1.0_github_release dev"
  OUT="dist/Rewind-dev-arm64-v8a.apk"
fi

SDK="/d/Android/Sdk"
BT="$SDK/build-tools/36.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
NDK="$SDK/ndk/30.0.16248370"
NDK_BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
KS="build/rewind-release.jks"
# 签名口令不入库：构建前 export REWIND_KS_PASS=<本地 keystore 口令>
if [ -z "${REWIND_KS_PASS:-}" ]; then
  echo "缺少签名口令：请先 export REWIND_KS_PASS=<本地 keystore 口令> 再构建。" >&2
  exit 2
fi
KS_PASS="$REWIND_KS_PASS"

step() { printf '\n\033[1;36m==> %s\033[0m\n' "$1"; }

for p in "$BT/aapt2.exe" "$BT/d8.bat" "$BT/apksigner.bat" "$BT/zipalign.exe" "$PLATFORM" "$NDK_BIN/aarch64-linux-android26-clang++" "$NDK_BIN/aarch64-linux-android26-clang"; do
  if [ ! -e "$p" ]; then echo "MISSING: $p" >&2; exit 1; fi
done

rm -rf build/classes build/dex build/gen build/res.zip build/base.apk build/unsigned.apk build/aligned.apk
mkdir -p build/classes build/dex build/lib/arm64-v8a dist

step "1/9  Generate launcher PNGs and WebView assets"
python tools/gen_icons.py
python tools/prepare_web.py

step "2/9  aapt2 compile resources"
"$BT/aapt2.exe" compile --dir res -o build/res.zip

step "3/9  aapt2 link base APK (manifest + resources + assets)"
"$BT/aapt2.exe" link -o build/base.apk \
  -I "$PLATFORM" \
  --java build/gen \
  --manifest AndroidManifest.xml \
  -A assets \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  build/res.zip

step "4/9  javac (framework API + libs)"
find java -name '*.java' > build/sources.txt
# aapt2 生成的 R.java 一起编译（新按钮用到了 res/drawable 里的矢量图）
find build/gen -name '*.java' >> build/sources.txt
# Shizuku 官方 API（api/provider/aidl/shared 四个 aar 的 classes.jar 合并成一个 jar）
# Windows 版 javac 的 classpath 分隔符是分号；拼起来之后 MSYS 不会再自动转路径，
# 所以这里统一用 cygpath -w 转成 Windows 形式再拼。
CP="$(cygpath -w "$PLATFORM")"
if [ -d libs ]; then
  for j in libs/*.jar; do
    if [ -e "$j" ]; then CP="$CP;$(cygpath -w "$ROOT/$j")"; fi
  done
fi
javac --release 11 -encoding UTF-8 -nowarn \
  -cp "$CP" -d build/classes @build/sources.txt

step "5/9  d8 -> classes.dex"
# 内置 SPAKE2 后 class 数量过百，Windows 命令行长度上限会让 d8 直接报
#「命令行太长」。D8 支持 @argfile，所有参数（含 class 列表）都写进文件。
ARG=build/d8.args
{
  printf -- '--lib\n%s\n' "$(cygpath -w "$PLATFORM")"
  printf -- '--min-api\n26\n'
  printf -- '--output\n%s\n' "$(cygpath -w "$PWD/build/dex")"
  while IFS= read -r c; do printf '%s\n' "$(cygpath -w "$c")"; done < <(find build/classes -name '*.class')
  if [ -d libs ]; then
    for j in libs/*.jar; do [ -e "$j" ] && printf '%s\n' "$(cygpath -w "$PWD/$j")"; done
  fi
} > "$ARG"
"$BT/d8.bat" @"$ARG"
test -f build/dex/classes.dex

step "6/9  NDK clang -> lib/arm64-v8a/libtmdiff.so"
"$NDK_BIN/aarch64-linux-android26-clang++" \
  -shared -fPIC -O2 -std=c++17 -Wall -Wextra \
  -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 \
  jni/tm_diff.cpp -o build/lib/arm64-v8a/libtmdiff.so
if [ -x "$NDK_BIN/llvm-strip" ]; then
  "$NDK_BIN/llvm-strip" --strip-unneeded build/lib/arm64-v8a/libtmdiff.so || true
fi
"$NDK_BIN/llvm-readelf" -h build/lib/arm64-v8a/libtmdiff.so | grep -E "Class:|Machine:"

step "7/9  Assemble APK (dex + native lib)"
python tools/assemble.py build/base.apk build/unsigned.apk \
  build/dex/classes.dex build/lib/arm64-v8a/libtmdiff.so

step "8/9  zipalign + sign"
"$BT/zipalign.exe" -P 16 -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias rewind \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=Rewind, OU=Independent Rebuild, O=Rewind, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign \
  --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT" build/aligned.apk 2>&1 | grep -v "^WARNING" || true
test -f "$OUT"

step "9/9  Verify"
"$BT/apksigner.bat" verify --verbose --print-certs "$OUT" 2>&1 | grep -v "^WARNING" || true
echo "--- aapt badging ---"
"$BT/aapt.exe" dump badging "$OUT" | grep -E "^package:|sdkVersion|targetSdkVersion|native-code|application-label|uses-permission|launchable-activity" || true
echo "--- APK entries ---"
unzip -l "$OUT" | grep -E "classes.dex|lib/|assets/www/|resources.arsc|AndroidManifest.xml|META-INF/.*\.(RSA|SF|MF)" | head -25
echo
echo "BUILD OK: $OUT"
ls -lh "$OUT"
