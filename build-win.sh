#!/bin/bash
# Windows 版构建脚本：与 build.sh 逻辑一致，只把工具链换成 Windows 的 .exe / java -jar 调用。
# 用法（Git Bash）：bash build-win.sh
# 依赖：JDK17（含 keytool）、Android SDK build-tools 34.0.0 + platform 33、openssl、zip、sha256sum。
# 产物：dist/StarRange.apk 与 dist/SHA256SUMS
set -euo pipefail
cd "$(dirname "$0")"

# ---------- 工具链路径（可用环境变量覆盖） ----------
JAVA_HOME="${JAVA_HOME:-/c/Users/yyheh/.workbuddy/tools/jdk17}"
ANDROID_HOME="${ANDROID_HOME:-/c/Users/yyheh/.workbuddy/tools/sdk}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

BT="$ANDROID_HOME/build-tools/34.0.0"
PLAT="$ANDROID_HOME/platforms/android-33"
ANDROID="$PLAT/android.jar"
CAR="$PLAT/optional/android.car.jar"
OUT="dist/StarRange.apk"

AAPT2="$BT/aapt2.exe"
ZIPALIGN="$BT/zipalign.exe"
# bash 变量展开不能带空格，d8/apksigner 都用函数包一层
d8() { java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 "$@"; }
apksigner() { java -jar "$BT/lib/apksigner.jar" "$@"; }

for tool in java javac jar keytool openssl zip sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || { echo "缺少工具：$tool" >&2; exit 1; }
done
[ -f "$ANDROID" ] && [ -f "$CAR" ] && [ -f "$AAPT2" ] && [ -f "$ZIPALIGN" ] && [ -f "$BT/lib/d8.jar" ] \
  || { echo "Android SDK 不完整（需要 build-tools 34.0.0 与 platform 33）：$ANDROID_HOME" >&2; exit 1; }

mkdir -p build dist
TMP="$(mktemp -d "$PWD/build/run.XXXXXXXX")"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP"/{classes,dex}

# ---------- 编译资源与代码 ----------
"$AAPT2" compile --dir res -o "$TMP/res.zip"
"$AAPT2" link -I "$ANDROID" --manifest AndroidManifest.xml --java "$TMP" -o "$TMP/base.apk" "$TMP/res.zip"
javac --release 8 -encoding UTF-8 -cp "$ANDROID:$CAR" -d "$TMP/classes" \
  src/com/sgmwstarlight/starrange/*.java "$TMP/com/sgmwstarlight/starrange/R.java"
(cd "$TMP/classes" && jar cf "$TMP/app.jar" .)
d8 --lib "$ANDROID" --lib "$CAR" --min-api 25 --output "$TMP/dex" "$TMP/app.jar"
(cd "$TMP/dex" && zip -q "$TMP/base.apk" classes.dex)
"$ZIPALIGN" -f 4 "$TMP/base.apk" "$TMP/aligned.apk"

# ---------- 签名（首次构建会生成新密钥；与已装版本签名不一致时必须先卸载旧版） ----------
KEYDIR="${STARRANGE_KEYS:-$HOME/.android/StarRange}"
(
  umask 077
  mkdir -p "$KEYDIR"
  if [[ ! -e "$KEYDIR/release.p12" ]]; then
    if [[ -e "$OUT" ]]; then
      echo "缺少与已有 APK 对应的签名。请先恢复 $KEYDIR 或为新安装另设输出目录。" >&2
      exit 1
    fi
    openssl rand -hex 26 > "$KEYDIR/pass"
    keytool -genkeypair -keystore "$KEYDIR/release.p12" -storetype PKCS12 \
      -storepass:file "$KEYDIR/pass" -alias starrange -keyalg RSA -keysize 3072 -validity 10950 \
      -dname "CN=StarRange"
  fi
)
KEYPASS="$(cat "$KEYDIR/pass")"
apksigner sign --ks "$KEYDIR/release.p12" --ks-pass "pass:$KEYPASS" \
  --v4-signing-enabled false --out "$TMP/signed.apk" "$TMP/aligned.apk"
apksigner verify "$TMP/signed.apk"
mv "$TMP/signed.apk" "$OUT"
(cd dist && sha256sum StarRange.apk > SHA256SUMS && sha256sum -c SHA256SUMS)
cat dist/SHA256SUMS
