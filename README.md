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
./build-apk.sh   # hasil: dist/azusa-music-rust-v1.0.5.apk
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
