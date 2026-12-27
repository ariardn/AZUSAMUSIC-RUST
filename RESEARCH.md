# Azusa Music Rust — Riset Fase 0 (27 Des 2026)

Riset dilakukan sebelum menulis kode aplikasi, atas instruksi Ari: cek dokumentasi
resmi + internet dulu, minimalkan kesalahan. Sumber: dokumentasi resmi
(docs.slint.dev, developer.android.com, supabase.com/docs, docs.rs/crates.io),
repo resmi (rust-mobile/android-activity, slint-ui/cargo-apk2, jni-rs, yt-dlp,
NewPipeExtractor, Metrolist), dan bedah kode web Azusa sendiri
(`azusa-music/source`: app.js, styles.css, server.js) + APK pembungkus lama
(`azusa-apk`, Java manual, terbukti terpasang/terbuka/memutar di HP Ari).

## 1. Kenapa APK Slint kemarin gagal (dan cara tidak mengulanginya)

Tiga kegagalan berurutan 26 Des 2026, penyebabnya sekarang teridentifikasi:

1. **Tidak terpasang** — repack manual membuat `resources.arsc` terkompresi.
   Aturan Android targetSdk ≥30: `resources.arsc` wajib *stored* (tidak
   terkompresi) dan align 4-byte, kalau tidak install gagal. Mitigasi: tidak
   pernah re-zip APK jadi; APK final selalu keluaran langsung pipeline build,
   dan isi zip diverifikasi (`unzip -v`) sebelum serah.
2. **Terpasang tapi tidak bisa dibuka** — manifest hasil cargo-apk2 tanpa
   activity/launcher. cargo-apk2 memang **tidak membuat activity implisit**
   (beda cargo-apk lama); activity harus dideklarasikan eksplisit.
   Sumber: https://github.com/slint-ui/cargo-apk2
3. **Force close langsung** — dokumentasi resmi Slint Android terbaru:
   build mengunduh binary prebuilt renderer Skia yang **membutuhkan libc++
   NDK r30+; dengan NDK lebih lama aplikasi berhasil di-build tapi crash saat
   startup**. VM ini NDK 27.2 — persis pola itu.
   Sumber: https://docs.slint.dev/latest/docs/slint/guide/platforms/mobile/android/

Kesimpulan: jalur Slint menuntut upgrade NDK ke r30+ (atau `FORCE_SKIA_BUILD=1`,
compile Skia dari source, lama dan belum terbukti di VM ini), dan tetap tidak
menyediakan foreground service/MediaSession yang wajib untuk pemutaran latar —
itu komponen Android yang harus ditulis di sisi Java/Kotlin juga. Ditambah
issue Slint yang belum terverifikasi perbaikannya (blank screen setelah
Back/destroy, https://github.com/slint-ui/slint/issues/6626; IME keyboard),
Slint bukan jalur paling bisa dibuktikan untuk aplikasi musik ini.

Kandidat lain yang ditolak dari riset:
- **Dioxus mobile**: render lewat WebView; renderer native (Blitz) masih
  eksperimental. Itu pada dasarnya membungkus web — dilarang brief.
  https://dioxuslabs.com/blog/release-070/
- **egui/eframe**: immediate-mode gaya tools/game, breaking changes tiap minor,
  bukan UI musik konsumen. https://docs.rs/crate/eframe
- **xbuild**: repo berlabel "(unmaintained)". **cargo-apk** lama: tidak ada
  rilis ±3 tahun. **Media3/ExoPlayer tanpa Gradle**: bisa, tapi belasan AAR
  harus di-merge resource/manifest/R-class manual — rapuh; dan mati-saat-layar-
  mati kemarin bukan soal player, tapi foreground service/OEM (lihat §3).

## 2. Keputusan stack

**Rust core (`cdylib`) + lapisan Android Java programmatic, packaging manual
`aapt2 → javac → d8 → zipalign → apksigner`, `.so` dibangun cargo langsung
target `aarch64-linux-android` dengan linker NDK.**

Alasan:
- Pipeline Java manual ini **persis yang terbukti jalan** di APK pembungkus lama
  (terpasang, terbuka, login, stream InnerTube dari IP HP lolos, MediaPlayer
  memutar, notifikasi/MediaSession tampil di Infinix NOTE 30 Pro Ari). Tool-nya
  adalah tool resmi SDK yang sama dengan yang dijalankan Gradle.
- Semua logika aplikasi di Rust: klien InnerTube (katalog, stream, radio,
  lirik, SponsorBlock, impor playlist, resolve link), Supabase Auth +
  PostgREST sinkron library, model data. Java hanya lapisan platform:
  rendering UI native (bukan WebView), MediaPlayer, MediaSession,
  foreground service, notifikasi, intent/deep-link. Ari mengizinkan bahasa lain
  tipis-tipis bila penting banget; foreground service + MediaSession adalah
  kasus itu (tidak ada jalur full-Rust yang menyediakannya).
- Jembatan JNI satu pintu: `nativeCall(method, payloadJson) -> String` (JSON).
  Satu signature stabil, error jadi field JSON, panic Rust tidak boleh
  menyeberangi FFI (semua fallible jadi `Result`, `catch_unwind` di batas).
- HTTP Rust: **ureq blocking + rustls + ring + webpki-roots**. Tanpa tokio,
  tanpa native-tls/OpenSSL, tanpa aws-lc-rs (default ureq 3.6 — butuh
  CMake/toolchain C di NDK), tanpa rustls-platform-verifier (butuh inisialisasi
  JNI/Context, jebakan panic handshake pertama di Android). Konfigurasi resmi
  ureq untuk provider ring: matikan default features, aktifkan
  `rustls-no-provider` + `rustls-webpki-roots` + `gzip`, pasang provider ring
  di agent. https://docs.rs/ureq/3.6.0/ureq/ (bagian "Selecting a rustls
  cryptographic provider", diverifikasi dari source crate terunduh).

### Versi yang di-pin

| Komponen | Pin | Catatan |
|---|---|---|
| rustc/cargo | 1.101.0 (VM) | `~/.cargo/bin` |
| NDK | 27.2.12479018 (VM) | + flag linker 16 KB page size (wajib target API 35; NDK r28+ default, r27 manual): `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`. https://developer.android.com/guide/practices/page-sizes |
| Android SDK | platform 35, build-tools 35.0.0, JDK 17 | minSdk 24, targetSdk 35, arm64-v8a saja |
| ureq | `=3.6.0`, default-features=false, features `rustls-no-provider`, `rustls-webpki-roots`, `gzip`, `json` | provider ring dipasang eksplisit |
| rustls | `0.23` features `ring`, `std`, `tls12` (default-features=false) | hanya untuk tipe provider |
| serde | `=1.0.230` + derive | 1.0.229 di-yank, jangan pakai |
| serde_json | `=1.0.157` | ≤1.0.154 kena RUSTSEC-2026-0649/0650/0659 |
| percent-encoding | `=2.3.2` | |
| sha2 | `0.10` | PKCE code_challenge + SponsorBlock hashed prefix |
| base64 | `0.22` | PKCE base64url |
| jni crate | **tidak dipakai** | permukaan JNI hanya 1 method string→string; raw JNI dengan deklarasi function-table minimal lebih kecil dan terkendali daripada API jni 0.22 yang berubah besar (EnvUnowned dll). Risiko raw JNI (local ref, exception pending, modified-UTF8) dimitigasi: hanya `GetStringUTFChars`/`NewStringUTF`/`ReleaseStringUTFChars`, tidak ada FindClass/callback dari thread native. https://github.com/jni-rs/jni-rs/blob/master/crates/jni/docs/0.22-MIGRATION.md |

Package: `id.web.ariardn.azusamusic`. Install pertama v1.0.0 di HP
pengembang sempat gagal "paket tampaknya tidak valid" (tersangka bentrok
sertifikat dengan APK spike Slint lama ber-package sama; APK pembungkus
`id.web.ariardn.azusa` yang terpasang normal membuktikan skema v2+v3 bukan
penyebabnya), tetapi akhirnya terpasang juga, jadi package dan keystore
dipertahankan persis sama dan perbaikan v1.0.1 cukup menaikkan versi agar
menimpa instalasi yang ada. Signing dibuat v1+v2+v3 eksplisit.
Login Google v1.0.0 tidak kembali ke aplikasi karena redirect_to
`azusa://auth-callback` belum terdaftar di Supabase Redirect URLs;
v1.0.1 redirect lewat https://azusa-music.vercel.app/app-callback.html
(domain terdaftar) yang meneruskan parameter ke deep link.

Jebakan packaging yang dijaga pipeline + verifikasi:
- `resources.arsc` stored: aapt2 link dengan `-0 arsc` (minSdk 24 < 30, jadi
  tidak otomatis stored), assert via `unzip -v`.
- `.so` stored + page-aligned: `extractNativeLibs="false"`, simpan `.so`
  metode Stored, `zipalign -P 16`, segmen LOAD align ≥0x4000
  (`llvm-readelf -lW`), simbol JNI ada (`llvm-nm -D`).
- Urutan wajib zipalign dulu baru apksigner (tanda tangan v2 mencakup file).
- Launcher activity `exported="true"` eksplisit (targetSdk ≥31).
- Tidak ada re-zip/repack setelah signing.

## 3. Pemutaran latar (alasan utama versi aplikasi)

Temuan riset: mati saat layar mati di Infinix hampir pasti bukan player-nya,
tapi foreground service (FGS) + OEM. Aturan Android 14/15
(https://developer.android.com/develop/background-work/services/fgs/service-types):
- Permission `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK`,
  `android:foregroundServiceType="mediaPlayback"` di manifest, konstanta tipe
  diteruskan ke `startForeground()`. Tanpa tipe → crash
  `MissingForegroundServiceTypeException`.
- `startForeground()` harus dipanggil **segera** di `onCreate/onStartCommand`
  (batas ±5 detik) — sebelum resolve stream/network. Menunggu `onPrepared`
  adalah pola yang menghasilkan "main sebentar lalu mati".
- FGS dimulai dari aksi user saat aplikasi foreground (tekan play) atau aksi
  notifikasi; start dari background ditolak sejak Android 12.
- Urutan Android 15: FGS naik dulu, baru request audio focus, baru play.
- `MediaPlayer.setWakeMode(PARTIAL_WAKE_LOCK)` + WifiLock manual selama
  streaming; lepas saat pause/stop. https://developer.android.com/media/platform/mediaplayer/background
- MediaSession platform + `Notification.MediaStyle` untuk panel media/lock
  screen; `POST_NOTIFICATIONS` runtime permission (API 33+).
- OEM Transsion (Infinix XOS): Phone Master auto-start, "Stop app when idle",
  Battery Lab bisa membunuh aplikasi walau FGS sah; tidak ada workaround kode,
  mitigasinya panduan pengaturan di dalam aplikasi (layar cek kesehatan) +
  minta pengecualian optimasi baterai. https://dontkillmyapp.com (pola umum
  OEM agresif) dan laporan lapangan Transsion.

Player: `android.media.MediaPlayer` (terbukti memutar itag 140 m4a dari
googlevideo di HP Ari). Media3 1.11.2 adalah peningkatan jangka panjang bila
opus/WebM atau header kustom jadi masalah, tapi integrasi AAR manual tanpa
Gradle rapuh — tidak diambil sekarang.

## 4. InnerTube (keadaan akhir 2026)

Dari yt-dlp/NewPipeExtractor/Metrolist + resep server.js web sendiri:
- **Katalog**: `POST music.youtube.com/youtubei/v1/{browse,search,next,...}`
  client `WEB_REMIX`, anonim tanpa API key/cookie/poToken, `hl=id, gl=ID`.
  Web memakai clientVersion lama `1.20240101.00.00` dan terbukti jalan;
  proyek publik memakai versi lebih baru (fallback tercatat
  `1.20260804.16.00`). Dipakai versi web yang terbukti, tabel client disimpan
  sebagai data yang mudah dirotasi.
- **Stream**: sejak ±Agu 2026 ANDROID_VR mewajibkan GVS poToken (URL jalan
  ±60 detik lalu 403; yt-dlp membuangnya dari default). **VISIONOS adalah
  satu-satunya client anonim tanpa poToken/cipher yang URL langsungnya
  dihormati sampai akhir lagu.** IOS/IPADOS SABR-only. Urutan coba:
  VISIONOS 1.04 (resep NewPipeExtractor, persis server.js) → VISIONOS 1.02 →
  ANDROID_VR 1.65.10 (last-resort, wajib probe range >65 detik) → error jujur.
  Format: itag 140 → audio/mp4 bitrate tertinggi → audio apa pun tertinggi;
  wajib `playabilityStatus=OK` dan `url` langsung (cipher tersisih).
  URL diputar dengan User-Agent client yang menerbitkannya.
  Probe URL (Range awal + ekor) sebelum diserahkan ke player, karena pola
  kegagalan dominan 2026 adalah "resolve sukses, 403 di tengah".
- poToken/BotGuard (bgutils + jsdom di server web) **tidak diporting**: di HP
  IP residensial tidak dibutuhkan, dan token terikat IP.
- **Lirik**: LRCLIB (`lrclib.net/api/get|search`, wajib User-Agent
  teridentifikasi) → lirik bawaan YouTube Music (browse `MPLYt*` dari next).
  https://lrclib.net/docs.txt
- **SponsorBlock**: `sponsor.ajay.app/api/skipSegments`, 404 = tidak ada
  segmen (normal). https://wiki.sponsor.ajay.app/index.php?title=API_Docs
- **Impor Spotify publik**: embed `open.spotify.com/embed/<type>/<id>` parse
  `__NEXT_DATA__` (persis server.js), tanpa login/cookie. Fitur login/cookie
  Spotify yang sudah dihapus dari web **tidak** dihidupkan lagi.

## 5. Supabase (akun Azusa)

Project `hqhnxrprikfrqvckngmm`, publishable key publik tertanam di web dipakai
lagi (keamanan di RLS). Docs: https://supabase.com/docs/guides/auth ,
https://supabase.com/docs/guides/auth/native-mobile-deep-linking ,
https://docs.postgrest.org/en/v16/references/api/tables_views.html
- Header: `apikey: <publishable>` selalu; `Authorization: Bearer <access_token>`
  hanya untuk sesi user. Publishable key jangan dikirim sebagai Bearer.
- Email+password: `POST /auth/v1/token?grant_type=password`; daftar
  `POST /auth/v1/signup` (Confirm email menyala → respons tanpa session, UI
  bilang cek email); refresh `grant_type=refresh_token` (token berotasi tiap
  dipakai — simpan atomik, jangan refresh paralel); logout
  `POST /auth/v1/logout?scope=local`; reset `POST /auth/v1/recover`.
- Google: browser sistem/Custom Tab (Google menolak WebView tertanam) +
  PKCE: `GET /auth/v1/authorize?provider=google&redirect_to=azusa://auth-callback&code_challenge=...&code_challenge_method=s256`,
  tangkap deep link, tukar `POST /auth/v1/token?grant_type=pkce`
  `{auth_code, code_verifier}`. **Prasyarat dashboard**: `azusa://auth-callback`
  harus ada di Authentication → URL Configuration → Redirect URLs; redirect
  di luar allow-list diabaikan diam-diam (penyebab kegagalan OAuth nomor satu).
  Bila belum terdaftar, login Google akan gagal sampai Ari menambahkannya —
  login email+password tidak tergantung itu.
- PostgREST: `GET/POST/PATCH/DELETE /rest/v1/<tabel>`, upsert
  `?on_conflict=...` + `Prefer: resolution=merge-duplicates`; maks 1.000 baris
  per respons (paginasi); selalu filter (tanpa filter = semua baris terlihat
  RLS); 7 tabel sama seperti web: profiles, favorites, playlists,
  playlist_tracks, saved_items, history, settings.

## 6. Tampilan & fitur yang disamai (dari bedah web)

Tema gelap default (bg `#000`, main `#121212`, card `#181818`, teks putih,
muted `#b3b3b3`), tema terang, 6 aksen (hijau `#1ed760` default, ungu
`#a78bfa`, pink `#f472b6`, biru `#60a5fa`, oranye `#fb923c`, merah `#f87171`),
bahasa Indonesia default/English, navigasi bawah 5 item (Beranda, Cari,
Tangga Lagu, Library Kamu, Pengaturan), sapaan nama user, rak personal
(Karena kamu dengar…, Baru diputar, Mix buat kamu, Putar lagi, Lagu disukai,
Playlist kamu, Tersimpan, lalu rak katalog), cari+saran+filter, charts, mood,
detail album/artis/playlist, library (playlist/favorit/tersimpan/riwayat/
statistik), impor playlist link, cadangkan/pulihkan, miniplayer, Now Playing
tab Lagu/Lirik/Antrean/Terkait, antrean user sebelum radio, acak/ulang/
kecepatan/timer tidur/SponsorBlock, pengaturan akun/tampilan/data/tentang,
gerbang wajib login.

## 7. Acceptance test sebelum serah ke Ari

Statis di VM (semua wajib lulus):
1. `cargo test` core lolos (parser InnerTube, pemilihan format, PKCE, model).
2. Core host menjalankan request nyata: search/home/next/stream-resolve +
   probe Range URL stream (awal + ekor) dari VM — membuktikan resep client.
3. `aapt2 dump badging`: launchable-activity ada, sdkVersion 24,
   targetSdkVersion 35, native-code arm64-v8a.
4. `aapt2 dump xmltree`: launcher exported=true, FGS mediaPlayback, deep link.
5. `unzip -v`: resources.arsc Stored, lib/arm64-v8a/*.so Stored, classes.dex ada.
6. `zipalign -c -P 16 -v 4` sukses; `apksigner verify --verbose` sukses (v2).
7. `llvm-readelf -lW` segmen LOAD align ≥0x4000; `llvm-nm -D` simbol JNI ada.
8. Emulator: SDK VM tidak punya emulator/system-image dan tidak ada device;
   unduh system image ±1,5 GB dinilai tidak sepadan dan RAM VM terbatas —
   launch di perangkat hanya bisa dibuktikan di HP Ari (disebut jujur).
   Pengganti parsial: spike APK terkecil (activity + JNI hello) dibangun dan
   diverifikasi statis dulu sebelum fitur penuh, pola pipeline sama dengan
   APK lama yang terbukti terbuka di HP yang sama.

Di HP Ari (satu langkah tes): install APK, login, putar lagu, matikan layar
beberapa menit — lagu harus lanjut + notifikasi media tampil. Bila mati juga,
yang dibutuhkan adalah logcat/screenshot gejala persis, bukan varian tebakan.
