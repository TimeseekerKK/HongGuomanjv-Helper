#!/bin/sh
# Build the fresh HG Assist LibXposed API 102 module without Gradle.
set -e
cd "$(dirname "$0")"
ANDROID_JAR=/root/workspace/sdk/platform/android-35/android.jar
AAPT_JAR=/root/workspace/sdk/platform_platform-33/android-13/android.jar
LIBXPOSED_JAR=/root/workspace/sdk/api/classes.jar
D8=/root/workspace/dl/r8-9.6.3.jar
NAME=${1:-hongguo-assist-v1.0.11}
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
if [ ! -f build/hgassist.keystore ]; then
  keytool -genkeypair -keystore build/hgassist.keystore -alias hgassist -keyalg RSA -keysize 2048 -validity 10000 -storepass android -keypass android -dname "CN=HGAssist,O=Local,C=CN" >/dev/null 2>&1
fi
apksigner sign --ks build/hgassist.keystore --ks-key-alias hgassist --ks-pass pass:android --key-pass pass:android --out "build/$NAME.apk" build/aligned.apk
echo "built build/$NAME.apk"
