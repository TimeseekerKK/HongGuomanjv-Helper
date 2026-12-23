#!/bin/sh
# Build the HG Assist LibXposed API 102 module without Gradle.
#
# Required environment variables (or set ANDROID_SDK_ROOT / ANDROID_HOME for the first two):
#   ANDROID_JAR    path to android-35/android.jar   (default: $ANDROID_SDK_ROOT/platforms/android-35/android.jar)
#   AAPT_JAR       android.jar used by aapt/D8      (default: $ANDROID_JAR)
#   LIBXPOSED_JAR  libxposed API 102 classes jar
#   D8             R8/D8 jar (e.g. r8-9.6.3.jar)
#
# Optional signing variables. The defaults auto-generate a LOCAL DEBUG keystore with the
# well-known password "android"; do not use that for release builds. For releases provide
# your own KEYSTORE / KEY_ALIAS / KEYSTORE_PASS / KEY_PASS.
set -e
cd "$(dirname "$0")"

ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
ANDROID_JAR="${ANDROID_JAR:-${ANDROID_SDK_ROOT:+$ANDROID_SDK_ROOT/platforms/android-35/android.jar}}"
AAPT_JAR="${AAPT_JAR:-$ANDROID_JAR}"
LIBXPOSED_JAR="${LIBXPOSED_JAR:-}"
D8="${D8:-}"
NAME=${1:-hongguo-assist-v1.0.11}

KEYSTORE="${KEYSTORE:-build/hgassist.keystore}"
KEY_ALIAS="${KEY_ALIAS:-hgassist}"
KEYSTORE_PASS="${KEYSTORE_PASS:-android}"
KEY_PASS="${KEY_PASS:-android}"

require_file() {
  # $1 = variable name, $2 = value
  if [ -z "$2" ] || [ ! -f "$2" ]; then
    echo "error: \$$1 is not set or does not point to an existing file (value: '$2')" >&2
    exit 1
  fi
}
require_file ANDROID_JAR "$ANDROID_JAR"
require_file AAPT_JAR "$AAPT_JAR"
require_file LIBXPOSED_JAR "$LIBXPOSED_JAR"
require_file D8 "$D8"

rm -rf build/classes build/dex build/gen build/base.apk build/unsigned.apk build/aligned.apk build/classes.jar
mkdir -p build/classes build/dex build/gen
javac --release 17 -Xlint:-options -cp "$ANDROID_JAR:$LIBXPOSED_JAR" -d build/classes src/com/hg/assist/*.java
jar cf build/classes.jar -C build/classes .
java -cp "$D8" com.android.tools.r8.D8 --release --min-api 26 --lib "$AAPT_JAR" --lib "$LIBXPOSED_JAR" --output build/dex build/classes.jar
aapt package -f -m -J build/gen -M AndroidManifest.xml -S res -I "$AAPT_JAR" -F build/base.apk
python3 - <<'PY'
import zipfile, os
base=zipfile.ZipFile('build/base.apk'); out=zipfile.ZipFile('build/unsigned.apk','w')
for item in base.infolist(): out.writestr(item, base.read(item.filename))
out.write('build/dex/classes.dex','classes.dex',compress_type=zipfile.ZIP_STORED)
for root,dirs,files in os.walk('meta'):
    for f in files:
        p=os.path.join(root,f); out.write(p, os.path.relpath(p,'meta'), compress_type=zipfile.ZIP_DEFLATED)
out.close()
PY
zipalign -f -p 4 build/unsigned.apk build/aligned.apk
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -keystore "$KEYSTORE" -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 -storepass "$KEYSTORE_PASS" -keypass "$KEY_PASS" -dname "CN=HGAssist,O=Local,C=CN" >/dev/null 2>&1
fi
apksigner sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" --ks-pass "pass:$KEYSTORE_PASS" --key-pass "pass:$KEY_PASS" --out "build/$NAME.apk" build/aligned.apk
echo "built build/$NAME.apk"
