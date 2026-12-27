#!/usr/bin/env bash
# Build APK Azusa Music (Rust core + lapisan Java) tanpa Gradle:
# cargo -> aapt2 compile/link -> javac -> d8 -> zip -> zipalign -> apksigner.
# Verifikasi statis di akhir bersifat keras: script gagal bila ada yang meleset
# (resources.arsc/.so Stored, alignment 16 KB, tanda tangan, simbol JNI).
set -euo pipefail

cd "$(dirname "$0")"
export PATH="$HOME/.cargo/bin:$PATH"

SDK="$HOME/Android/Sdk"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
BUILD="build-apk"
SO="target/aarch64-linux-android/release/libazusa_core.so"
APK_OUT="dist/azusa-music-rust.apk"
JNI_SYMBOL="Java_id_web_ariardn_azusamusic_Core_nativeCall"

for tool in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$ANDROID_JAR"; do
    if [ ! -e "$tool" ]; then
        echo "ERROR: tidak ditemukan: $tool" >&2
        exit 1
    fi
done

echo "==> [1/8] cargo build core Rust (aarch64-linux-android, release)"
CARGO_BUILD_JOBS=2 cargo build --release --target aarch64-linux-android
if [ ! -f "$SO" ]; then
    echo "ERROR: $SO tidak ada setelah cargo build" >&2
    exit 1
fi

echo "==> [2/8] aapt2 compile + link resource"
rm -rf "$BUILD"
mkdir -p "$BUILD/compiled" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" \
         "$BUILD/pkg/lib/arm64-v8a" dist
"$BT/aapt2" compile --dir android/res -o "$BUILD/compiled/res.zip"
# -0 arsc: resources.arsc wajib Stored (tidak terkompresi) untuk targetSdk >= 30.
"$BT/aapt2" link -0 arsc \
    -o "$BUILD/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest android/AndroidManifest.xml \
    --min-sdk-version 24 \
    --target-sdk-version 35 \
    --version-code 1 \
    --version-name 1.0.0 \
    --java "$BUILD/gen" \
    "$BUILD/compiled/res.zip"

echo "==> [3/8] javac lapisan Java"
mapfile -t JAVA_SOURCES < <(find android/src "$BUILD/gen" -name '*.java' | sort)
if [ "${#JAVA_SOURCES[@]}" -eq 0 ]; then
    echo "ERROR: tidak ada sumber Java" >&2
    exit 1
fi
javac -encoding UTF-8 -source 17 -target 17 \
    -cp "$ANDROID_JAR" \
    -d "$BUILD/classes" \
    "${JAVA_SOURCES[@]}"

echo "==> [4/8] d8 -> classes.dex (min-api 24)"
mapfile -t CLASS_FILES < <(find "$BUILD/classes" -name '*.class' | sort)
"$BT/d8" --lib "$ANDROID_JAR" --min-api 24 \
    --output "$BUILD/dex" "${CLASS_FILES[@]}"
if [ ! -f "$BUILD/dex/classes.dex" ]; then
    echo "ERROR: classes.dex tidak dihasilkan d8" >&2
    exit 1
fi

echo "==> [5/8] masukkan classes.dex + libazusa_core.so (Stored)"
cp "$BUILD/unsigned.apk" "$BUILD/with-dex.apk"
(cd "$BUILD/dex" && zip -q "../with-dex.apk" classes.dex)
cp "$SO" "$BUILD/pkg/lib/arm64-v8a/libazusa_core.so"
# .so Stored agar bisa di-mmap langsung (extractNativeLibs=false).
(cd "$BUILD/pkg" && zip -0 -q "../with-dex.apk" lib/arm64-v8a/libazusa_core.so)

echo "==> [6/8] zipalign -P 16 (halaman 16 KB)"
"$BT/zipalign" -f -P 16 4 "$BUILD/with-dex.apk" "$BUILD/aligned.apk"

echo "==> [7/8] apksigner (keystore debug lokal)"
if [ ! -f debug.keystore ]; then
    keytool -genkeypair -v \
        -keystore debug.keystore \
        -alias azusa-debug \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass android -keypass android \
        -dname "CN=Azusa Music Debug,O=Azusa,C=ID"
fi
"$BT/apksigner" sign \
    --ks debug.keystore \
    --ks-key-alias azusa-debug \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$APK_OUT" \
    "$BUILD/aligned.apk"

echo "==> [8/8] verifikasi"
BADGING="$("$BT/aapt2" dump badging "$APK_OUT")"
echo "$BADGING" | grep -E "^(package|minSdkVersion|targetSdkVersion|launchable-activity|native-code):" || true
echo "$BADGING" | grep -q "^launchable-activity:" \
    || { echo "ERROR: launchable-activity tidak ada di badging" >&2; exit 1; }
echo "$BADGING" | grep -q "^minSdkVersion:'24'" \
    || { echo "ERROR: minSdkVersion bukan 24" >&2; exit 1; }
echo "$BADGING" | grep -q "^targetSdkVersion:'35'" \
    || { echo "ERROR: targetSdkVersion bukan 35" >&2; exit 1; }
echo "$BADGING" | grep -q "native-code:.*'arm64-v8a'" \
    || { echo "ERROR: native-code arm64-v8a tidak ada" >&2; exit 1; }

ZIP_LISTING="$(unzip -v "$APK_OUT")"
echo "$ZIP_LISTING" | grep -E "resources\.arsc|classes\.dex|libazusa_core\.so" || true
echo "$ZIP_LISTING" | grep -Eq "Stored.*[[:space:]]resources\.arsc$" \
    || { echo "ERROR: resources.arsc tidak Stored" >&2; exit 1; }
echo "$ZIP_LISTING" | grep -Eq "Stored.*lib/arm64-v8a/libazusa_core\.so$" \
    || { echo "ERROR: libazusa_core.so tidak Stored" >&2; exit 1; }
echo "$ZIP_LISTING" | grep -Eq "[[:space:]]classes\.dex$" \
    || { echo "ERROR: classes.dex tidak ada di APK" >&2; exit 1; }

"$BT/zipalign" -c -P 16 -v 4 "$APK_OUT" >/dev/null \
    || { echo "ERROR: zipalign -c -P 16 gagal" >&2; exit 1; }
echo "zipalign -c -P 16: OK"

"$BT/apksigner" verify --verbose "$APK_OUT" \
    || { echo "ERROR: apksigner verify gagal" >&2; exit 1; }

NDK_DIR="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
LLVM_BIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [ -x "$LLVM_BIN/llvm-nm" ]; then
    if ! "$LLVM_BIN/llvm-nm" -D --defined-only "$SO" | grep -q " $JNI_SYMBOL\$"; then
        echo "ERROR: simbol JNI $JNI_SYMBOL tidak ada di $SO" >&2
        exit 1
    fi
    echo "simbol JNI $JNI_SYMBOL: OK"
else
    echo "ERROR: llvm-nm tidak ditemukan di $LLVM_BIN" >&2
    exit 1
fi
if [ -x "$LLVM_BIN/llvm-readelf" ]; then
    while read -r align; do
        if [ -n "$align" ] && [ "$((align))" -lt 16384 ]; then
            echo "ERROR: segmen LOAD align $align < 0x4000 (16 KB page)" >&2
            exit 1
        fi
    done <<EOF
$("$LLVM_BIN/llvm-readelf" -lW "$SO" | awk '$1 == "LOAD" {print $NF}')
EOF
    echo "segmen LOAD align >= 0x4000: OK"
fi

ls -lh "$APK_OUT"
echo "BUILD OK: $APK_OUT"
