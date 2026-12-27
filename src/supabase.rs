//! Supabase Auth + PostgREST untuk akun Azusa.
//! Header `apikey` selalu publishable key (publik, keamanan di RLS);
//! `Authorization: Bearer` hanya access token user, tidak pernah
//! publishable key.

use crate::http;
use base64::Engine;
use serde_json::{json, Value};
use sha2::Digest;

const SUPABASE_URL: &str = "https://vexdikewrsbtvapeexom.supabase.co";
const PUBLISHABLE_KEY: &str = "sb_publishable_oG4dXGO6ksI-953ZhNiqbQ_BOMKRAmY";
// Redirect login Google/lupa password lewat halaman callback https di
// domain web: domain itu sudah terdaftar di Supabase Redirect URLs
// (https://azusa-music.vercel.app/**), sedangkan skema azusa:// belum,
// sehingga redirect langsung ke azusa://auth-callback dibuang Supabase
// ke Site URL dan aplikasi tidak pernah menerima callback. Halaman
// app-callback.html meneruskan parameter ke deep link aplikasi.
const REDIRECT: &str = "https://azusa-music.vercel.app/app-callback.html";
const TIMEOUT: u64 = 15;

fn req_str<'a>(payload: &'a Value, key: &str) -> Result<&'a str, String> {
    payload
        .get(key)
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| format!("parameter wajib kosong: {key}"))
}

/// Pesan error auth ramah Bahasa Indonesia, sama seperti friendlyError web.
pub fn friendly_error(msg: &str) -> String {
    let m = msg.to_lowercase();
    if m.contains("invalid login credentials") {
        "Email atau password salah.".into()
    } else if m.contains("email not confirmed") {
        "Email belum dikonfirmasi. Cek inbox kamu, lalu masuk lagi.".into()
    } else if m.contains("already registered") || m.contains("already exists") {
        "Email itu sudah terdaftar. Langsung masuk saja.".into()
    } else if m.contains("password")
        && (m.contains("least") || m.contains("weak") || m.contains("short"))
    {
        "Password minimal 6 karakter.".into()
    } else if m.contains("provider") && m.contains("not enabled")
        || m.contains("unsupported provider")
    {
        "Login Google belum diaktifkan. Pakai email + password dulu ya.".into()
    } else if m.contains("rate limit") || m.contains("too many") {
        "Terlalu banyak percobaan. Tunggu sebentar lalu coba lagi.".into()
    } else if m.contains("invalid refresh token") || m.contains("refresh token not found") {
        "Sesi berakhir. Masuk lagi ya.".into()
    } else if msg.trim().is_empty() {
        "Terjadi kesalahan. Coba lagi.".into()
    } else {
        msg.to_string()
    }
}

/// Ambil pesan dari body error Supabase (msg/message/error_description/error).
fn error_message(resp: &http::Resp) -> String {
    if let Ok(j) = resp.json() {
        for key in ["msg", "message", "error_description", "error"] {
            if let Some(s) = j.get(key).and_then(|v| v.as_str()) {
                if !s.is_empty() {
                    return friendly_error(s);
                }
            }
        }
    }
    friendly_error(&format!("permintaan gagal ({})", resp.status))
}

fn auth_headers(access_token: Option<&str>) -> Vec<(&'static str, String)> {
    let mut h = vec![
        ("apikey", PUBLISHABLE_KEY.to_string()),
        ("Content-Type", "application/json".to_string()),
    ];
    if let Some(token) = access_token {
        h.push(("Authorization", format!("Bearer {token}")));
    }
    h
}

fn call(
    method: &str,
    path: &str,
    access_token: Option<&str>,
    body: Option<&Value>,
    extra_headers: &[(&str, &str)],
) -> Result<http::Resp, String> {
    let mut headers = auth_headers(access_token);
    for (k, v) in extra_headers {
        headers.push((k, v.to_string()));
    }
    let refs: Vec<(&str, &str)> = headers.iter().map(|(k, v)| (*k, v.as_str())).collect();
    http::request(
        method,
        &format!("{SUPABASE_URL}{path}"),
        &refs,
        body,
        TIMEOUT,
    )
}

fn user_shape(user: &Value) -> Value {
    let display_name = user
        .get("user_metadata")
        .and_then(|m| {
            m.get("display_name")
                .or_else(|| m.get("full_name"))
                .or_else(|| m.get("name"))
        })
        .and_then(|v| v.as_str());
    json!({
        "id": user.get("id").cloned().unwrap_or(Value::Null),
        "email": user.get("email").cloned().unwrap_or(Value::Null),
        "displayName": display_name,
    })
}

/// Bentuk session dari respons token Supabase.
fn session_shape(j: &Value) -> Option<Value> {
    let access = j.get("access_token").and_then(|v| v.as_str())?;
    let expires_at = j
        .get("expires_at")
        .and_then(|v| v.as_i64())
        .or_else(|| {
            j.get("expires_in").and_then(|v| v.as_i64()).map(|secs| {
                std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_secs() as i64 + secs)
                    .unwrap_or(0)
            })
        });
    Some(json!({
        "accessToken": access,
        "refreshToken": j.get("refresh_token").cloned().unwrap_or(Value::Null),
        "expiresAt": expires_at,
        "user": j.get("user").map(user_shape).unwrap_or(Value::Null),
    }))
}

fn token_grant(grant: &str, body: Value) -> Result<Value, String> {
    let resp = call(
        "POST",
        &format!("/auth/v1/token?grant_type={grant}"),
        None,
        Some(&body),
        &[],
    )?;
    if !resp.ok() {
        return Err(error_message(&resp));
    }
    let j = resp
        .json()
        .map_err(|_| "respons server tidak valid".to_string())?;
    session_shape(&j).ok_or_else(|| "respons server tidak valid".to_string())
}

pub fn auth_login(payload: &Value) -> Result<Value, String> {
    let email = req_str(payload, "email")?;
    let password = req_str(payload, "password")?;
    token_grant(
        "password",
        json!({ "email": email, "password": password }),
    )
}

pub fn auth_signup(payload: &Value) -> Result<Value, String> {
    let email = req_str(payload, "email")?;
    let password = req_str(payload, "password")?;
    let name = payload.get("name").and_then(|v| v.as_str()).unwrap_or("");
    let mut body = json!({ "email": email, "password": password });
    if !name.is_empty() {
        body["data"] = json!({ "display_name": name });
    }
    let resp = call("POST", "/auth/v1/signup", None, Some(&body), &[])?;
    if !resp.ok() {
        return Err(error_message(&resp));
    }
    let j = resp
        .json()
        .map_err(|_| "respons server tidak valid".to_string())?;
    // Confirm email menyala -> respons user tanpa session.
    let session = session_shape(&j);
    Ok(json!({
        "needsConfirm": session.is_none(),
        "session": session,
    }))
}

pub fn auth_refresh(payload: &Value) -> Result<Value, String> {
    let refresh = req_str(payload, "refreshToken")?;
    token_grant("refresh_token", json!({ "refresh_token": refresh }))
}

pub fn auth_user(payload: &Value) -> Result<Value, String> {
    let token = req_str(payload, "accessToken")?;
    let resp = call("GET", "/auth/v1/user", Some(token), None, &[])?;
    if !resp.ok() {
        return Err(error_message(&resp));
    }
    let j = resp
        .json()
        .map_err(|_| "respons server tidak valid".to_string())?;
    Ok(user_shape(&j))
}

pub fn auth_logout(payload: &Value) -> Result<Value, String> {
    let token = req_str(payload, "accessToken")?;
    let resp = call(
        "POST",
        "/auth/v1/logout?scope=local",
        Some(token),
        Some(&json!({})),
        &[],
    )?;
    if !resp.ok() && resp.status != 401 {
        return Err(error_message(&resp));
    }
    Ok(json!({}))
}

pub fn auth_recover(payload: &Value) -> Result<Value, String> {
    let email = req_str(payload, "email")?;
    let resp = call(
        "POST",
        &format!("/auth/v1/recover?redirect_to={}", http::enc(REDIRECT)),
        None,
        Some(&json!({ "email": email })),
        &[],
    )?;
    if !resp.ok() {
        return Err(error_message(&resp));
    }
    Ok(json!({}))
}

/// code_challenge PKCE: base64url tanpa padding dari SHA-256 verifier.
pub fn pkce_challenge(verifier: &str) -> String {
    let digest = sha2::Sha256::digest(verifier.as_bytes());
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(digest)
}

pub fn auth_google_url() -> Result<Value, String> {
    // Verifier acak 64 karakter dari /dev/urandom (charset unreserved
    // RFC 7636). Gagal baca urandom = error, bukan fallback lemah:
    // ini kredensial PKCE.
    // Baca tepat 64 byte: fs::read("/dev/urandom") tidak pernah EOF.
    let mut bytes = [0u8; 64];
    std::fs::File::open("/dev/urandom")
        .and_then(|mut f| {
            use std::io::Read;
            f.read_exact(&mut bytes)
        })
        .map_err(|_| "tidak bisa membuat kode keamanan acak".to_string())?;
    const CHARS: &[u8] =
        b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";
    let verifier: String = bytes
        .iter()
        .take(64)
        .map(|b| CHARS[(*b as usize) % CHARS.len()] as char)
        .collect();
    if verifier.len() != 64 {
        return Err("tidak bisa membuat kode keamanan acak".into());
    }
    let challenge = pkce_challenge(&verifier);
    let url = format!(
        "{SUPABASE_URL}/auth/v1/authorize?provider=google&redirect_to={}&code_challenge={}&code_challenge_method=s256",
        http::enc(REDIRECT),
        challenge
    );
    Ok(json!({ "url": url, "codeVerifier": verifier }))
}

/// Keputusan callback deep link azusa:// (login CSRF, audit R2).
/// Murni tanpa network supaya bisa di-unit-test; Java hanya meneruskan
/// fakta URI + keadaan lokal, lalu bertindak sesuai "decision":
/// - "exchange": hanya azusa://auth-callback?code=... dengan verifier
///   PKCE pending dari login yang dimulai perangkat ini, tanpa sesi aktif.
/// - "error": callback error pada flow pending yang sama (ditampilkan).
/// - "ignore": sisanya, termasuk token mentah access_token/refresh_token
///   di query/fragment, host lain, code tanpa verifier pending, dan
///   callback apa pun saat sesi sudah aktif. Sesi tidak diubah.
pub fn auth_callback_decision(payload: &Value) -> Value {
    let flag = |k: &str| payload.get(k).and_then(|v| v.as_bool()).unwrap_or(false);
    let scheme = payload.get("scheme").and_then(|v| v.as_str()).unwrap_or("");
    let host = payload.get("host").and_then(|v| v.as_str()).unwrap_or("");
    let pending = flag("verifierPending");
    let decision = if scheme != "azusa" || host != "auth-callback" || flag("rawToken") || flag("hasSession") || !pending {
        "ignore"
    } else if flag("hasCode") {
        "exchange"
    } else if flag("hasError") {
        "error"
    } else {
        "ignore"
    };
    json!({ "decision": decision })
}

pub fn auth_google_exchange(payload: &Value) -> Result<Value, String> {
    let code = req_str(payload, "code")?;
    let verifier = req_str(payload, "codeVerifier")?;
    if code.trim().is_empty() || verifier.trim().is_empty() {
        return Err("parameter tidak valid: code/codeVerifier".into());
    }
    token_grant(
        "pkce",
        json!({ "auth_code": code, "code_verifier": verifier }),
    )
}

pub fn auth_update_name(payload: &Value) -> Result<Value, String> {
    let token = req_str(payload, "accessToken")?;
    let name = req_str(payload, "name")?;
    let resp = call(
        "PUT",
        "/auth/v1/user",
        Some(token),
        Some(&json!({ "data": { "display_name": name } })),
        &[],
    )?;
    if !resp.ok() {
        return Err(error_message(&resp));
    }
    Ok(json!({}))
}

/// Executor PostgREST generik: /rest/v1/<path>. Path divalidasi supaya
/// tidak bisa keluar dari /rest/v1/ (tanpa "..", tanpa skema/host).
pub fn rest(payload: &Value) -> Result<Value, String> {
    let token = req_str(payload, "accessToken")?;
    let method = req_str(payload, "method")?.to_uppercase();
    if !["GET", "POST", "PATCH", "DELETE"].contains(&method.as_str()) {
        return Err("parameter tidak valid: method".into());
    }
    let path = req_str(payload, "path")?;
    if path.contains("..")
        || path.contains("://")
        || path.starts_with('/')
        || path.contains('\\')
        || path.chars().any(|c| c.is_control() || c == ' ')
    {
        return Err("parameter tidak valid: path".into());
    }
    let body = payload.get("body").filter(|b| !b.is_null());
    let prefer = payload.get("prefer").and_then(|v| v.as_str());
    let extra: Vec<(&str, &str)> = prefer.map(|p| vec![("Prefer", p)]).unwrap_or_default();
    let resp = call(
        &method,
        &format!("/rest/v1/{path}"),
        Some(token),
        body,
        &extra,
    )?;
    rest_response(resp.status, &resp.body)
}

/// Respons PostgREST -> hasil core. Status non-2xx adalah ERROR, bukan
/// data: dulu body error {code,message} dikembalikan sebagai Ok lalu
/// dibaca Java sebagai satu baris lagu kosong (rak personal kosong).
fn rest_response(status: u16, body: &str) -> Result<Value, String> {
    if !(200..300).contains(&status) {
        let msg = serde_json::from_str::<Value>(body)
            .ok()
            .and_then(|j| {
                ["message", "msg", "error_description", "error"]
                    .iter()
                    .find_map(|k| j.get(k).and_then(|v| v.as_str()).map(str::to_string))
            })
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| format!("permintaan gagal ({status})"));
        return Err(friendly_error(&msg));
    }
    // Body bisa kosong (204) atau JSON; kembalikan apa adanya.
    let parsed: Value = if body.trim().is_empty() {
        Value::Null
    } else {
        serde_json::from_str(body).unwrap_or_else(|_| json!(body))
    };
    Ok(json!({ "status": status, "body": parsed }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pkce_challenge_vector() {
        // Vektor RFC 7636 Appendix B.
        assert_eq!(
            pkce_challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        );
    }

    #[test]
    fn auth_callback_rejects_raw_tokens_and_unbound_callbacks() {
        let base = json!({"scheme":"azusa","host":"auth-callback","hasCode":true,
            "rawToken":false,"hasError":false,"verifierPending":true,"hasSession":false});
        assert_eq!(auth_callback_decision(&base)["decision"], "exchange");
        // Token mentah (login CSRF) ditolak walau ada code + verifier.
        let mut p = base.clone(); p["rawToken"] = json!(true);
        assert_eq!(auth_callback_decision(&p)["decision"], "ignore");
        // Host lain / skema lain.
        let mut p = base.clone(); p["host"] = json!("evil");
        assert_eq!(auth_callback_decision(&p)["decision"], "ignore");
        let mut p = base.clone(); p["scheme"] = json!("https");
        assert_eq!(auth_callback_decision(&p)["decision"], "ignore");
        // Code tanpa login pending (verifier kosong/basi sudah dibersihkan).
        let mut p = base.clone(); p["verifierPending"] = json!(false);
        assert_eq!(auth_callback_decision(&p)["decision"], "ignore");
        // Sudah login: callback tidak boleh mengganti sesi.
        let mut p = base.clone(); p["hasSession"] = json!(true);
        assert_eq!(auth_callback_decision(&p)["decision"], "ignore");
        // Error hanya ditampilkan pada flow pending tanpa sesi.
        let mut p = base.clone(); p["hasCode"] = json!(false); p["hasError"] = json!(true);
        assert_eq!(auth_callback_decision(&p)["decision"], "error");
        p["verifierPending"] = json!(false);
        assert_eq!(auth_callback_decision(&p)["decision"], "ignore");
        // Exchange tanpa verifier ditolak sebelum network.
        assert!(auth_google_exchange(&json!({"code":"x","codeVerifier":""})).is_err());
    }

    #[test]
    fn friendly_error_mapping() {
        assert_eq!(
            friendly_error("Invalid login credentials"),
            "Email atau password salah."
        );
        assert_eq!(
            friendly_error("User already registered"),
            "Email itu sudah terdaftar. Langsung masuk saja."
        );
    }

    #[test]
    fn rest_error_status_is_error_not_data() {
        // Bentuk error PostgREST kolom tidak ada (penyebab rak kosong).
        let err = rest_response(
            400,
            r#"{"code":"42703","details":null,"hint":null,"message":"column favorites.created_at does not exist"}"#,
        );
        assert!(err.is_err());
        let ok = rest_response(200, r#"[{"video_id":"abc","title":"Lagu"}]"#).unwrap();
        assert_eq!(ok["body"][0]["video_id"], "abc");
        let empty = rest_response(204, "").unwrap();
        assert!(empty["body"].is_null());
    }

    #[test]
    fn rest_path_validation() {
        let bad = json!({
            "accessToken": "x", "method": "GET", "path": "../auth/v1/user"
        });
        assert!(rest(&bad).is_err());
        let bad2 = json!({
            "accessToken": "x", "method": "GET", "path": "https://evil.example/x"
        });
        assert!(rest(&bad2).is_err());
    }
}
