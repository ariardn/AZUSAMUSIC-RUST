//! Azusa Music — aplikasi Android full Rust (Slint).
//! Nol Kotlin/Java: API Android dipanggil dari Rust lewat JNI.

slint::include_modules!();

#[cfg(target_os = "android")]
mod android;

pub fn run() {
    let app = AppWindow::new().expect("gagal membuat jendela Azusa");
    let weak = app.as_weak();
    app.on_login_spotify(move || {
        if let Some(app) = weak.upgrade() {
            app.set_status("Login Spotify: membuka WebView…".into());
        }
        #[cfg(target_os = "android")]
        android::open_spotify_login();
    });
    let weak = app.as_weak();
    app.on_test_stream(move || {
        if let Some(app) = weak.upgrade() {
            app.set_status("Tes stream: fase 0, decoder Rust menyusul.".into());
        }
    });
    app.run().expect("event loop Azusa berhenti dengan error");
}

#[cfg(target_os = "android")]
#[no_mangle]
fn android_main(app: slint::android::AndroidApp) {
    slint::android::init(app).expect("inisialisasi backend Android Slint gagal");
    run();
}
