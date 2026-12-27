# Azusa Music — versi Rust (Android)

Rewrite aplikasi web [Azusa Music](https://azusa-music.vercel.app) menjadi
aplikasi Android dengan inti Rust: tampilan dan fitur sama seperti web
(Beranda, Cari, Tangga Lagu, Library, Pengaturan, miniplayer, Now Playing
dengan tab Lagu/Lirik/Antrean/Terkait), katalog YouTube Music via InnerTube
langsung dari perangkat, pemutaran latar online dengan foreground service +
MediaSession, dan akun Azusa via Supabase (wajib login email+password/Google,
library tersinkron).

Keputusan stack, riset dokumentasi resmi, penyebab kegagalan APK Slint
sebelumnya, versi yang di-pin, dan acceptance test ada di
[RESEARCH.md](RESEARCH.md). Ringkasnya: **Rust core (`cdylib`)** untuk semua
logika (InnerTube, stream, lirik, SponsorBlock, impor playlist, Supabase
Auth/PostgREST) di belakang satu jembatan JNI JSON, **lapisan Android Java
programmatic** untuk UI native (bukan WebView), MediaPlayer, MediaSession,
dan foreground service `mediaPlayback`. Packaging manual dengan tool resmi
SDK: `aapt2 → javac → d8 → zipalign → apksigner`.

## Download

APK siap install (Android arm64-v8a, minSdk 24) ada di
[GitHub Releases](https://github.com/ariardn/AZUSAMUSIC-RUST/releases) —
ambil file `azusa-music-vX.Y.Z.apk` terbaru lalu install. Update berikutnya
cukup install menimpa, tidak perlu uninstall, karena semua rilis
ditandatangani keystore tetap yang sama.

Build rilis dibuat otomatis GitHub Actions
([`.github/workflows/release.yml`](.github/workflows/release.yml)): push ke
`main`, push tag `v*`, atau jalankan manual dari tab Actions
(workflow_dispatch). Workflow menjalankan `cargo test`, membangun APK dengan
pipeline `build-apk.sh` yang sama seperti lokal (JDK 17, Rust target
aarch64-linux-android, SDK platform 35 + build-tools 35.0.0 + NDK
27.2.12479018), mengunggah artifact, dan menerbitkan APK ke Release
`v<versionName>` dari `android/AndroidManifest.xml`.

Satu syarat sekali pasang: secret repo `KEYSTORE_BASE64` berisi base64
keystore tetap (alias `azusa-debug`, password `android` — keystore yang sama
dengan build lokal sejak v1.0.0, file-nya sendiri tidak masuk repo).
Pasang dari GitHub: repo → Settings → Secrets and variables → Actions →
New repository secret → nama `KEYSTORE_BASE64`, isi base64 keystore.
Tanpa secret itu workflow tetap build artifact tes dengan keystore
sementara, tapi Release sengaja dilewati (dan rilis tag `v*` gagal dengan
pesan jelas) supaya APK publik tidak terbit dengan sertifikat yang berubah
tiap run — sertifikat beda membuat update install gagal.

Cara rilis versi baru: naikkan `versionCode`/`versionName` di
`android/AndroidManifest.xml` (dan default di `build-apk.sh`), push ke
`main` — Release `v<versionName>` terbit otomatis. Atau push tag `vX.Y.Z`
untuk rilis dengan nama versi dari tag (versionCode tetap dari manifest,
jadi tetap naikkan di manifest sebelum tag).

## Struktur

- `src/` — Rust core (`azusa_core`): `lib.rs` (JNI + dispatch), klien
  InnerTube/parser, stream, lirik, Supabase.
- `examples/probe.rs` — probe live katalog/stream dari host.
- `android/` — manifest, resources, dan Java (`MainActivity`, `Ui`, `Store`,
  `I18n`, `Core`, `PlayerEngine`, `PlaybackService`).
- `android/font/` — font Figtree (sama seperti web) bobot 400–900 sebagai
  base64 teks (`figtree-<bobot>.ttf.b64`) + lisensi `OFL.txt`. Snapshot push
  GitHub hanya menerima file UTF-8, jadi font biner disimpan ter-encode;
  `build-apk.sh` men-decode-nya ke `assets/font/` sebelum packaging, build
  ulang dari repo tidak butuh unduh manual.
- `build-apk.sh` — build APK debug + verifikasi statis otomatis.
- `RESEARCH.md` — riset fase 0 dan acceptance test.

## Build

Syarat: cargo/rustc, target `aarch64-linux-android`, Android SDK platform 35 +
build-tools 35.0.0, NDK 27, JDK 17. Path SDK/NDK di `build-apk.sh` dan
`.cargo/config.toml` menunjuk instalasi VM pengembang — sesuaikan bila beda.

```bash
cargo test
./build-apk.sh   # hasil: dist/azusa-music-rust-v1.0.7.apk
```

Package `id.web.ariardn.azusamusic`, minSdk 24, targetSdk 35, arm64-v8a.
APK debug ditandatangani debug keystore lokal (tidak masuk repo, jangan
dihapus/digenerate ulang — sertifikat beda pada package sama membuat
install update gagal; keystore yang sama dipakai sejak v1.0.0).

Catatan v1.0.1 (2026-12-27): signing dibuat v1+v2+v3 eksplisit, dan login
Google diperbaiki. Sebelumnya redirect_to langsung ke
`azusa://auth-callback` yang belum terdaftar di Supabase Redirect URLs,
sehingga sesudah login di browser Supabase melempar ke Site URL web dan
aplikasi tidak pernah menerima callback. Sekarang redirect lewat
`https://azusa-music.vercel.app/app-callback.html` (domain yang sudah
terdaftar) yang meneruskan parameter ke deep link aplikasi.

## Catatan jujur

- Login Google memakai browser sistem + PKCE, redirect lewat
  `https://azusa-music.vercel.app/app-callback.html` lalu deep link
  `azusa://auth-callback`; tidak perlu mendaftarkan skema azusa:// di
  Supabase karena domain web sudah masuk allowlist. Login
  email+password tidak tergantung itu.
- Pemutaran latar di HP dengan penghemat baterai agresif (mis. Infinix XOS)
  bisa tetap dibunuh OEM; aplikasi menyediakan panduan pengaturan baterai
  di Pengaturan.
- Katalog/stream memakai API privat YouTube (InnerTube) tanpa kontrak
  stabilitas; tabel client di kode Rust dirancang mudah dirotasi.
- Fork web dari ramax100/YT-Music-Mod, terima kasih.

Catatan v1.0.4 (2026-12-27): font Figtree seperti versi web (Google Fonts
wght 400;500;600;700;800;900, lisensi SIL OFL 1.1 di `android/font/OFL.txt`
dan ikut di APK sebagai `assets/font/OFL.txt`). Dipakai static per bobot
(instance dari variable font resmi, subset latin) supaya bobot persis di
semua Android API >= 24, diterapkan ke semua teks UI/dialog/toast/input.

Catatan v1.0.5 (2026-12-27): perbaikan regresi play v1.0.3/v1.0.4 (semua
lagu gagal diputar di HP). Optimasi v1.0.3 menyerahkan URL client
pertama tanpa visitorData dan tanpa probe; jalur itu lolos di VM tetapi
ditolak di HP. Sekarang visitorData selalu dipakai dan URL selalu
di-probe (Range awal+ekor paralel) sebelum diserahkan ke MediaPlayer
atau masuk cache — jaminan jalur v1.0.2 yang terbukti bunyi. Cache URL
ter-probe + prefetch lagu berikutnya tetap dipertahankan; URL yang
ditolak player dibuang dari cache dan retry mencoba client lain dulu.

Catatan v1.0.7 (2026-12-27): rak personal Beranda (Baru diputar, Lagu
disukai, Tersimpan) tampil kosong/placeholder dan sapaan tertutup status
bar. Penyebab: query sinkron mengurutkan favorites/saved_items/history
dengan kolom created_at yang tidak ada di skema (added_at/played_at),
core REST menelan status error PostgREST sebagai data, dan body error
{code,message} dibaca Java sebagai satu baris lagu kosong lalu tersimpan
ke cache lokal. Perbaikan: kolom urutan sesuai skema, status non-2xx =
error di core, body error bukan baris data, baris tanpa videoId/browseId
disaring (termasuk cache lokal lama yang teracuni), saved_items membaca
kind, cover kosong diturunkan dari videoId (i.ytimg), judul/artis kosong
ada fallback label, dan window insets diterapkan (targetSdk 35
edge-to-edge) supaya sapaan tidak tertutup status bar.

Catatan v1.0.6 (2026-12-27): play bunyi lagi tapi lama banget dan harus
dipencet berkali-kali. Penyebab di kode: tap berulang memulai resolve
paralel baru tiap tap (generation hanya membuang hasil), client stream
dicoba berurutan sampai timeout, visitorData/signatureTimestamp tidak
persisten antar restart dan tidak dipanaskan, radio/SponsorBlock ikut
berebut jaringan sebelum bunyi, dan tidak ada indikator loading.
Perbaikan TANPA melonggarkan jaminan v1.0.5 (visitorData selalu dipakai,
URL selalu di-probe sebelum ke player/cache): balapan client staggered
(0/600/1200 ms, yang pertama lolos probe menang), dedupe tap lagu yang
sedang loading + spinner miniplayer seketika, tap lagu lain membatalkan
resolve lama di core (streamCancel), visitorData/STS dipersistensikan
Java sebagai snapshot dan dipanaskan core saat aplikasi dibuka
(streamWarm), probe 512 B awal+ekor paralel tanpa membaca body, radio
ditunda 3 detik dan SponsorBlock sesudah prepared, prefetch lagu
berikutnya tetap sesudah prepared dan next memakai cache URL ter-probe.

Aturan arsitektur (Ari, 2026-12-27): Java hanya tampilan + player/service
yang wajib native Android; semua logika/mesin di Rust core. Sudah di
Rust: InnerTube katalog+parser, resolve stream (balapan client, probe,
cache, prefetch, cancel), visitorData/STS, lirik (termasuk parse LRC
`lines`), SponsorBlock, impor playlist, unduhan, Supabase auth/REST.
Tetap Java karena platform: UI programmatic, MediaPlayer/MediaSession/
foreground service/notifikasi/audio focus, Bitmap cover + warna dominan
(piksel native; mengirimnya ke Rust via JSON lebih mahal, hasilnya
di-cache per bitmap), SharedPreferences. Utang berikutnya (belum
dipindah, jangan diam-diam ditinggal): logika antrean/radio/shuffle/
repeat dan model library/sinkron di MainActivity/Store.java, parsing
JSON model UI (songsFromQueue dkk), format durasi/waktu, dan serialisasi
persistensi lokal — dipindah bertahap ke core dengan state di Rust,
bukan sekadar memindahkan fungsi murni lewat JNI JSON yang justru
menambah overhead. Audit v1.0.6: jalur tap didominasi jaringan
(resolve+probe detik-an terukur di VM), kerja Java per tap milidetik;
yang diperbaiki di Java adalah jank main-thread (save() penuh dua kali
per tap -> save parsial, ikon miniplayer dibuat ulang tiap refresh ->
di-cache, averageColor dihitung ulang -> di-cache per bitmap, cover
di-load ulang -> guard URL sama). Ticker progress 500 ms tidak memakai
JNI sama sekali (posisi MediaPlayer langsung), jadi tidak ada overhead
jembatan di jalur sering.
