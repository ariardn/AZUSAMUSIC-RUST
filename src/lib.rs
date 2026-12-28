//! Azusa Music core (Rust) untuk Android.
//!
//! Satu pintu JNI: `Core.nativeCall(method, payloadJson) -> String`
//! dengan JSON `{"ok":true,"data":...}` / `{"ok":false,"error":"..."}`.
//! Semua logika aplikasi (InnerTube, stream, lirik, Supabase) di sini;
//! Java hanya lapisan platform.
//!
//! JNI ditulis raw tanpa crate `jni`: permukaan yang dibutuhkan hanya
//! GetStringUTFChars / ReleaseStringUTFChars / NewStringUTF. Indeks
//! function table diverifikasi dari jni.h NDK 27.2.12479018
//! (struct JNINativeInterface, dihitung dari reserved0=0):
//! NewStringUTF=167, GetStringUTFChars=169, ReleaseStringUTFChars=170.

mod http;
mod innertube;
mod parse;
mod supabase;

use serde_json::{json, Value};
use std::ffi::{c_char, c_void, CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};

/// Dispatch utama, juga dipakai test host dan examples/probe.rs.
pub fn call(method: &str, payload: &Value) -> Result<Value, String> {
    match method {
        "ping" => Ok(json!({ "version": "1.0.11", "core": "rust" })),
        "greeting" => Ok(json!({ "period": greeting_period(
            payload["hour"].as_u64().unwrap_or(0) as u32,
            payload["minute"].as_u64().unwrap_or(0) as u32,
        ) })),
        "home" => innertube::home(),
        "charts" => innertube::charts(),
        "moods" => innertube::moods(),
        "search" => innertube::search(payload),
        "suggest" => innertube::suggest(payload),
        "browse" => innertube::browse(payload),
        "next" => innertube::next(payload),
        "related" => innertube::related(payload),
        "stream" => innertube::stream(payload),
        "streamForget" => innertube::stream_forget(payload),
        "streamWarm" => innertube::stream_warm(payload),
        "streamCancel" => innertube::stream_cancel(payload),
        "lyrics" => innertube::lyrics(payload),
        "sponsorblock" => innertube::sponsorblock(payload),
        "resolve" => innertube::resolve(payload),
        "importSpotify" => innertube::import_spotify(payload),
        "downloadStart" => innertube::download_start(payload),
        "downloadProgress" => innertube::download_progress(payload),
        "downloadedParse" => innertube::downloaded_parse(payload),
        "authLogin" => supabase::auth_login(payload),
        "authSignup" => supabase::auth_signup(payload),
        "authRefresh" => supabase::auth_refresh(payload),
        "authUser" => supabase::auth_user(payload),
        "authLogout" => supabase::auth_logout(payload),
        "authRecover" => supabase::auth_recover(payload),
        "authGoogleUrl" => supabase::auth_google_url(),
        "authGoogleExchange" => supabase::auth_google_exchange(payload),
        "authCallbackDecision" => Ok(supabase::auth_callback_decision(payload)),
        "authUpdateName" => supabase::auth_update_name(payload),
        "rest" => supabase::rest(payload),
        other => Err(format!("method tidak dikenal: {other}")),
    }
}

/// Periode sapaan dari jam lokal perangkat (Java mengirim jam lokalnya;
/// batasnya logika, jadi di Rust). Pagi 04.00-10.59, siang 11.00-14.59,
/// sore 15.00-18.29, malam 18.30-03.59.
pub fn greeting_period(hour: u32, minute: u32) -> &'static str {
    let t = (hour % 24) * 60 + minute.min(59);
    match t {
        240..=659 => "morning",
        660..=899 => "midday",
        900..=1109 => "afternoon",
        _ => "night",
    }
}

/// Escape semua karakter non-ASCII dalam teks JSON menjadi \uXXXX
/// (termasuk surrogate pair untuk di luar BMP). Hasilnya ASCII murni,
/// sehingga aman untuk NewStringUTF yang menuntut modified UTF-8
/// (UTF-8 4-byte biasa tidak valid di sana). Karakter non-ASCII dalam
/// JSON hanya muncul di dalam string, jadi escape ini selalu sah.
pub fn escape_non_ascii_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        if c.is_ascii() && c != '\0' {
            out.push(c);
        } else if (c as u32) <= 0xFFFF {
            out.push_str(&format!("\\u{:04x}", c as u32));
        } else {
            let v = c as u32 - 0x10000;
            let hi = 0xD800 + (v >> 10);
            let lo = 0xDC00 + (v & 0x3FF);
            out.push_str(&format!("\\u{hi:04x}\\u{lo:04x}"));
        }
    }
    out
}

fn call_json(method: &str, payload_json: &str) -> String {
    let payload: Value = if payload_json.trim().is_empty() {
        json!({})
    } else {
        match serde_json::from_str(payload_json) {
            Ok(v) => v,
            Err(_) => {
                return escape_non_ascii_json(
                    &json!({ "ok": false, "error": "payload bukan JSON valid" }).to_string(),
                )
            }
        }
    };
    let result = catch_unwind(AssertUnwindSafe(|| call(method, &payload)));
    let envelope = match result {
        Ok(Ok(data)) => json!({ "ok": true, "data": data }),
        Ok(Err(e)) => json!({ "ok": false, "error": e }),
        Err(_) => json!({ "ok": false, "error": "kesalahan internal (panic) di core" }),
    };
    escape_non_ascii_json(&envelope.to_string())
}

// --- raw JNI ---

#[repr(C)]
pub struct JNINativeInterface {
    functions: [*const c_void; 233],
}

/// Di C: `typedef const struct JNINativeInterface* JNIEnv;` dan fungsi
/// native menerima `JNIEnv*`.
pub type JNIEnv = *const JNINativeInterface;
pub type JString = *mut c_void;

const IDX_NEW_STRING_UTF: usize = 167;
const IDX_GET_STRING_UTF_CHARS: usize = 169;
const IDX_RELEASE_STRING_UTF_CHARS: usize = 170;

type NewStringUtfFn = unsafe extern "system" fn(*mut JNIEnv, *const c_char) -> JString;
type GetStringUtfCharsFn =
    unsafe extern "system" fn(*mut JNIEnv, JString, *mut u8) -> *const c_char;
type ReleaseStringUtfCharsFn =
    unsafe extern "system" fn(*mut JNIEnv, JString, *const c_char);

/// Baca jstring jadi String Rust. GetStringUTFChars memberi modified
/// UTF-8: payload JSON biasa (ASCII + UTF-8 BMP) terbaca persis;
/// keterbatasan: karakter di luar BMP (emoji) datang sebagai pasangan
/// surrogate CESU-8 yang tidak valid UTF-8 dan akan menjadi karakter
/// pengganti oleh to_string_lossy. Method/payload aplikasi tidak
/// bergantung pada emoji mentah (judul lagu datang dari server, bukan
/// dari Java), dan arah sebaliknya diamankan escape \uXXXX di atas.
unsafe fn read_jstring(env: *mut JNIEnv, table: &JNINativeInterface, s: JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    let get: GetStringUtfCharsFn =
        std::mem::transmute(table.functions[IDX_GET_STRING_UTF_CHARS]);
    let release: ReleaseStringUtfCharsFn =
        std::mem::transmute(table.functions[IDX_RELEASE_STRING_UTF_CHARS]);
    let chars = get(env, s, std::ptr::null_mut());
    if chars.is_null() {
        return None;
    }
    let owned = CStr::from_ptr(chars).to_string_lossy().into_owned();
    release(env, s, chars);
    Some(owned)
}

#[no_mangle]
pub extern "system" fn Java_id_web_ariardn_azusamusic_Core_nativeCall(
    env: *mut JNIEnv,
    _class: *mut c_void,
    method: JString,
    payload: JString,
) -> JString {
    // Panic tidak boleh menyeberangi FFI.
    let result = catch_unwind(AssertUnwindSafe(|| {
        if env.is_null() {
            return std::ptr::null_mut();
        }
        let table_ptr = unsafe { *env };
        if table_ptr.is_null() {
            return std::ptr::null_mut();
        }
        let table = unsafe { &*table_ptr };
        let method_str = unsafe { read_jstring(env, table, method) }.unwrap_or_default();
        let payload_str = unsafe { read_jstring(env, table, payload) }.unwrap_or_else(|| "{}".into());
        let out = if method_str.is_empty() {
            escape_non_ascii_json(
                &json!({ "ok": false, "error": "method kosong" }).to_string(),
            )
        } else {
            call_json(&method_str, &payload_str)
        };
        // out ASCII murni tanpa NUL (sudah di-escape), CString aman.
        let c_out = match CString::new(out) {
            Ok(c) => c,
            Err(_) => CString::new("{\"ok\":false,\"error\":\"internal\"}").unwrap(),
        };
        let new_string: NewStringUtfFn =
            unsafe { std::mem::transmute(table.functions[IDX_NEW_STRING_UTF]) };
        unsafe { new_string(env, c_out.as_ptr()) }
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn escape_non_ascii() {
        assert_eq!(escape_non_ascii_json("{\"a\":\"halo\"}"), "{\"a\":\"halo\"}");
        assert_eq!(escape_non_ascii_json("é"), "\\u00e9");
        // Di luar BMP: 🎵 U+1F3B5 -> surrogate pair D83C DFB5
        assert_eq!(escape_non_ascii_json("🎵"), "\\ud83c\\udfb5");
        assert_eq!(escape_non_ascii_json("a\0b"), "a\\u0000b");
        // Hasil escape tetap JSON valid dan setara
        let original = json!({ "judul": "Lagu 🎵 é" }).to_string();
        let escaped = escape_non_ascii_json(&original);
        assert!(escaped.is_ascii());
        let back: Value = serde_json::from_str(&escaped).unwrap();
        assert_eq!(back["judul"], "Lagu 🎵 é");
    }

    #[test]
    fn greeting_boundaries() {
        assert_eq!(greeting_period(3, 59), "night");
        assert_eq!(greeting_period(4, 0), "morning");
        assert_eq!(greeting_period(10, 59), "morning");
        assert_eq!(greeting_period(11, 0), "midday");
        assert_eq!(greeting_period(14, 59), "midday");
        assert_eq!(greeting_period(15, 0), "afternoon");
        assert_eq!(greeting_period(16, 14), "afternoon"); // sore, bukan malam
        assert_eq!(greeting_period(18, 29), "afternoon");
        assert_eq!(greeting_period(18, 30), "night");
        assert_eq!(greeting_period(0, 0), "night");
        let data = call("greeting", &json!({ "hour": 16, "minute": 14 })).unwrap();
        assert_eq!(data["period"], "afternoon");
    }

    #[test]
    fn ping_and_unknown() {
        let data = call("ping", &json!({})).unwrap();
        assert_eq!(data["version"], "1.0.11");
        assert_eq!(data["core"], "rust");
        assert!(call("tidakAda", &json!({})).is_err());
        let env: Value = serde_json::from_str(&call_json("ping", "{}")).unwrap();
        assert_eq!(env["ok"], true);
        let env: Value = serde_json::from_str(&call_json("ping", "bukan json")).unwrap();
        assert_eq!(env["ok"], false);
    }
}
