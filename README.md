# Azusa Music

**Musik favoritmu, kapan saja, di mana saja.**

Azusa Music adalah aplikasi musik Android untuk menemukan, memutar, dan
menyimpan lagu favoritmu. Jelajahi katalog lagu yang luas, buat playlist
sendiri, ikuti lirik sambil bernyanyi, dan lanjutkan mendengarkan saat
layar mati — semua tersinkron ke akunmu.

## Download

Ambil APK terbaru di
[GitHub Releases](https://github.com/ariardn/AZUSAMUSIC-RUST/releases) —
pilih file `azusa-music-vX.Y.Z.apk` paling baru, lalu install.

- Android arm64-v8a, minimal Android 7.0 (API 24)
- Update berikutnya cukup install menimpa, tidak perlu uninstall —
  data dan akunmu tetap aman

## Fitur

### Temukan musik baru

- **Beranda personal** — rak Baru diputar, Lagu disukai, Tersimpan,
  Mix buat kamu, dan rekomendasi katalog dalam satu halaman
- **Cari** — saran pencarian langsung, filter lagu/album/artis/playlist,
  dan kartu mood untuk mulai dari suasana hati
- **Tangga Lagu** — lagu-lagu yang sedang naik daun
- **Halaman album, artis, dan playlist** — lengkap dengan lagu terkait
  dan radio dari lagu yang kamu dengar

### Putar sesukamu

- **Miniplayer & Now Playing** — sampul besar, warna mengikuti cover,
  tab Lagu / Lirik / Antrean / Terkait
- **Lirik sinkron** — baris lirik menyala mengikuti lagu
- **Antrean & radio** — susun antrean sendiri, autoplay lanjut ke lagu
  serupa saat antrean habis
- **Acak, ulang, kecepatan putar, dan timer tidur**
- **SponsorBlock** — lewati bagian non-musik secara otomatis
- **Pemutaran latar** — lagu lanjut saat keluar aplikasi atau layar
  mati, dengan kontrol di notifikasi dan lock screen
- **Kualitas audio** bisa dipilih, dan lagu bisa **diunduh sebagai MP3**
  atau **dibagikan** ke teman

### Library milikmu

- **Akun Azusa** — masuk dengan email + password atau Google; favorit,
  playlist, riwayat, dan pengaturan tersinkron antar perangkat
- **Library** — lagu disukai, playlist buatanmu, item tersimpan, dan
  statistik mendengarkan
- **Impor playlist** — tempel link playlist Spotify atau YouTube, lagu-
  lagunya dicocokkan dan masuk jadi playlist di akunmu
- **Cadangkan & pulihkan** — ekspor library ke file JSON dan pulihkan
  kapan pun

### Nyaman dipakai

- Tema **gelap / terang** dengan **6 warna aksen**
- Bahasa **Indonesia** dan **English**
- Font Figtree dan gradien warna cover di seluruh aplikasi

## Dibuat oleh Ari

---

## Untuk pengembang

Aplikasi Android dengan inti Rust (`src/`, cdylib) untuk logika —
katalog, stream, lirik, SponsorBlock, impor playlist, unduhan, dan akun —
dan lapisan Java (`android/`) hanya untuk tampilan serta player/service
Android. Java tidak memegang logika; utang pemindahan yang tersisa
(logika antrean/radio/shuffle/repeat, model library/sinkron, parsing
model UI, format durasi, serialisasi persistensi) dipindah bertahap ke
core Rust dengan state di Rust.

Build lokal (cargo + target `aarch64-linux-android`, Android SDK
platform 35 + build-tools 35.0.0, NDK 27, JDK 17):

```bash
cargo test
bash build-apk.sh   # hasil: dist/azusa-music-rust-v<versi>.apk
```

Package `id.web.ariardn.azusamusic`, minSdk 24, targetSdk 35, arm64-v8a.
Font Figtree bobot 400–900 disimpan sebagai base64 teks di
`android/font/` (lisensi SIL OFL 1.1 di `OFL.txt`) dan di-decode saat
build, jadi build ulang dari repo tidak butuh unduh manual.

Rilis dibuat otomatis GitHub Actions
([`.github/workflows/release.yml`](.github/workflows/release.yml)):
push ke `main`, push tag `v*`, atau jalankan manual dari tab Actions.
Workflow menjalankan `cargo test`, membangun APK dengan pipeline yang
sama, mengunggah artifact, dan menerbitkan APK ke Release
`v<versionName>` dari `android/AndroidManifest.xml`. Untuk rilis versi
baru, naikkan `versionCode`/`versionName` di manifest (dan default di
`build-apk.sh`), lalu push ke `main`.

Syarat sekali pasang: secret repo `KEYSTORE_BASE64` berisi base64
keystore penandatangan tetap (alias `azusa-debug`); file keystore-nya
sendiri tidak masuk repo dan jangan digenerate ulang — sertifikat beda
pada package yang sama membuat install update gagal. Pasang dari
GitHub: repo → Settings → Secrets and variables → Actions → New
repository secret → nama `KEYSTORE_BASE64`. Tanpa secret itu workflow
tetap membangun artifact tes dengan keystore sementara, tapi Release
sengaja dilewati supaya APK publik tidak terbit dengan sertifikat yang
berubah tiap run.

Catatan: katalog dan stream memakai API privat YouTube Music
(InnerTube) tanpa kontrak stabilitas. Pemutaran latar di HP dengan
penghemat baterai agresif bisa dibunuh sistem; aplikasi menyediakan
panduan pengaturan baterai di Pengaturan.
