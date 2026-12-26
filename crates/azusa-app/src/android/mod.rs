//! Panggilan API Android langsung dari Rust lewat JNI.
//! Tidak ada kode Kotlin/Java di repo ini.

/// Buka halaman login Spotify di WebView Android dan tangkap cookie
/// `sp_dc` dari CookieManager setelah login berhasil.
///
/// Implementasi penuh (WebView + CookieManager via JNI) adalah item
/// fase 0 berikutnya; fungsi ini sengaja belum membuka apa pun agar
/// scaffold bisa diverifikasi build-nya lebih dulu.
pub fn open_spotify_login() {}
