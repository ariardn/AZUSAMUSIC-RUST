//! Azusa Music — aplikasi Android full Rust (Slint).
//! Nol Kotlin/Java: API Android dipanggil dari Rust lewat JNI.

slint::include_modules!();

#[cfg(target_os = "android")]
mod android;

/// Catat tahap startup ke file yang bisa dibuka dari file manager HP:
/// Android/data/id.web.ariardn.azusamusic/files/azusa-log.txt
/// Dipakai mendiagnosis crash di perangkat tanpa logcat.
#[cfg(target_os = "android")]
pub fn log_checkpoint(msg: &str) {
    use std::io::Write;
    let dir = "/storage/emulated/0/Android/data/id.web.ariardn.azusamusic/files";
    let _ = std::fs::create_dir_all(dir);
    if let Ok(mut f) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(format!("{dir}/azusa-log.txt"))
    {
        let _ = writeln!(f, "{msg}");
    }
}

#[cfg(not(target_os = "android"))]
pub fn log_checkpoint(_msg: &str) {}

pub fn run() {
    log_checkpoint("run: membuat jendela");
    let app = AppWindow::new().expect("gagal membuat jendela Azusa");
    log_checkpoint("run: jendela dibuat");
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
    log_checkpoint("run: masuk event loop");
    app.run().expect("event loop Azusa berhenti dengan error");
    log_checkpoint("run: event loop selesai");
}

#[cfg(target_os = "android")]
#[no_mangle]
fn android_main(app: slint::android::AndroidApp) {
    std::panic::set_hook(Box::new(|info| {
        log_checkpoint(&format!("PANIC: {info}"));
    }));
    log_checkpoint("android_main: mulai");
    slint::android::init(app).expect("inisialisasi backend Android Slint gagal");
    log_checkpoint("android_main: slint init ok");
    run();
}
