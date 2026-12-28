#!/usr/bin/env bash
# Build APK Azusa Music (Rust core + lapisan Java) tanpa Gradle:
# cargo -> aapt2 compile/link -> javac -> d8 -> zip -> zipalign -> apksigner.
# Verifikasi statis di akhir bersifat keras: script gagal bila ada yang meleset
# (resources.arsc/.so Stored, alignment 16 KB, tanda tangan, simbol JNI).
set -euo pipefail

cd "$(dirname "$0")"
export PATH="$HOME/.cargo/bin:$PATH"

# Semua path/versi/signing bisa di-override lewat env (dipakai CI GitHub
# Actions); default = perilaku lokal VM seperti sebelumnya persis.
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
BT="$SDK/build-tools/${BUILD_TOOLS_VERSION:-35.0.0}"
ANDROID_JAR="$SDK/platforms/android-${ANDROID_PLATFORM:-35}/android.jar"
BUILD="build-apk"
SO="target/aarch64-linux-android/release/libazusa_core.so"
VERSION_CODE="${VERSION_CODE:-12}"
VERSION_NAME="${VERSION_NAME:-1.0.11}"
APK_OUT="${APK_OUT:-dist/azusa-music-rust-v$VERSION_NAME.apk}"
KEYSTORE="${AZUSA_KEYSTORE:-debug.keystore}"
KEY_ALIAS="${AZUSA_KEY_ALIAS:-azusa-debug}"
KS_PASS="${AZUSA_KS_PASS:-android}"
KEY_PASS="${AZUSA_KEY_PASS:-android}"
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
mkdir -p "$(dirname "$APK_OUT")" "$BUILD/compiled" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" \
         "$BUILD/pkg/lib/arm64-v8a" "$BUILD/assets/font" dist
# Font Figtree (sama seperti web) disimpan di repo sebagai base64 teks di
# android/font/ karena snapshot push hanya menerima UTF-8; decode di sini
# ke assets/font/ supaya repo bisa build ulang persis sama offline.
for w in 400 500 600 700 800 900; do
    if [ ! -f "android/font/figtree-$w.ttf.b64" ]; then
        echo "ERROR: android/font/figtree-$w.ttf.b64 tidak ada" >&2; exit 1
    fi
    base64 -d "android/font/figtree-$w.ttf.b64" > "$BUILD/assets/font/figtree-$w.ttf"
done
cp android/font/OFL.txt "$BUILD/assets/font/OFL.txt"
# Asset WebView BotGuard tersembunyi (PO token).
cp android/assets/po_token.html "$BUILD/assets/po_token.html"
"$BT/aapt2" compile --dir android/res -o "$BUILD/compiled/res.zip"
# -0 arsc: resources.arsc wajib Stored (tidak terkompresi) untuk targetSdk >= 30.
"$BT/aapt2" link -0 arsc \
    -o "$BUILD/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest android/AndroidManifest.xml \
    -A "$BUILD/assets" \
    --min-sdk-version 24 \
    --target-sdk-version 35 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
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

if [ "${UNSIGNED:-0}" = "1" ]; then
    # CI job build: hasilkan APK unsigned (sudah zipalign). Signing
    # dilakukan job terpisah yang tidak menjalankan kode dependency,
    # supaya keystore produksi tidak pernah ada di runner build.
    cp "$BUILD/aligned.apk" "$APK_OUT"
    echo "==> [7/8] UNSIGNED=1: lewati signing (APK unsigned untuk job signing)"
else
echo "==> [7/8] apksigner (keystore debug lokal)"
# PENTING: debug.keystore yang sama wajib dipakai untuk semua update.
# Sertifikat beda pada package yang sama = install gagal di HP pengguna.
# File ini lokal saja (di-.gitignore), jangan dihapus/digenerate ulang.
if [ ! -f "$KEYSTORE" ]; then
    if [ "${REQUIRE_KEYSTORE:-0}" = "1" ]; then
        echo "ERROR: keystore $KEYSTORE tidak ada dan REQUIRE_KEYSTORE=1 (CI rilis wajib keystore tetap dari secret, bukan generate baru)." >&2
        exit 1
    fi
    echo "PERINGATAN: $KEYSTORE tidak ada, membuat baru. APK hasil build ini TIDAK bisa meng-update instalasi lama." >&2
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KS_PASS" -keypass "$KEY_PASS" \
        -dname "CN=Azusa Music Debug,O=Azusa,C=ID"
fi
# v1+v2+v3 eksplisit: v1 untuk installer lama/OEM yang masih memeriksanya,
# v2/v3 untuk Android modern; v4 dimatikan (tidak ada .idsig pendamping).
"$BT/apksigner" sign \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --v4-signing-enabled false \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KS_PASS" \
    --key-pass "pass:$KEY_PASS" \
    --out "$APK_OUT" \
    "$BUILD/aligned.apk"
fi

echo "==> [8/8] verifikasi"
BADGING="$("$BT/aapt2" dump badging "$APK_OUT")"
echo "$BADGING" | grep -E "^(package|minSdkVersion|targetSdkVersion|launchable-activity|native-code):" || true
echo "$BADGING" | grep -q "^package: name='id.web.ariardn.azusamusic' versionCode='$VERSION_CODE' versionName='$VERSION_NAME'" \
    || { echo "ERROR: package/versi badging tidak sesuai" >&2; exit 1; }
echo "$BADGING" | grep -q "^launchable-activity: name='id.web.ariardn.azusamusic.MainActivity'" \
    || { echo "ERROR: launchable-activity bukan id.web.ariardn.azusamusic.MainActivity" >&2; exit 1; }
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
for w in 400 500 600 700 800 900; do
    echo "$ZIP_LISTING" | grep -Eq "[[:space:]]assets/font/figtree-$w\.ttf$" \
        || { echo "ERROR: assets/font/figtree-$w.ttf tidak ada di APK" >&2; exit 1; }
done
echo "$ZIP_LISTING" | grep -Eq "[[:space:]]assets/font/OFL\.txt$" \
    || { echo "ERROR: assets/font/OFL.txt tidak ada di APK" >&2; exit 1; }
echo "font Figtree 400-900 + OFL.txt di APK: OK"

"$BT/zipalign" -c -P 16 -v 4 "$APK_OUT" >/dev/null \
    || { echo "ERROR: zipalign -c -P 16 gagal" >&2; exit 1; }
echo "zipalign -c -P 16: OK"

if [ "${UNSIGNED:-0}" = "1" ]; then
    if "$BT/apksigner" verify "$APK_OUT" >/dev/null 2>&1; then
        echo "ERROR: APK UNSIGNED ternyata bertanda tangan" >&2; exit 1
    fi
    echo "APK unsigned terkonfirmasi (belum ditandatangani): OK"
else
SIGN_VERIFY="$("$BT/apksigner" verify --verbose "$APK_OUT")" \
    || { echo "ERROR: apksigner verify gagal" >&2; exit 1; }
echo "$SIGN_VERIFY"
echo "$SIGN_VERIFY" | grep -q "Verified using v2 scheme (APK Signature Scheme v2): true" \
    || { echo "ERROR: tanda tangan v2 tidak valid" >&2; exit 1; }
echo "$SIGN_VERIFY" | grep -q "Verified using v3 scheme (APK Signature Scheme v3): true" \
    || { echo "ERROR: tanda tangan v3 tidak valid" >&2; exit 1; }
# v1 hanya diperiksa apksigner untuk minSdk < 24; paksa cek dengan --min-sdk-version 21
# supaya tanda tangan JAR terbukti valid juga.
"$BT/apksigner" verify --verbose --min-sdk-version 21 "$APK_OUT" | grep -q "Verified using v1 scheme (JAR signing): true" \
    || { echo "ERROR: tanda tangan v1 tidak valid" >&2; exit 1; }
echo "tanda tangan v1+v2+v3: OK"
fi

NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)}}"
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
