//! HTTP blocking bersama: satu Agent ureq global (rustls + ring +
//! webpki-roots), timeout global diatur per panggilan lewat
//! `RequestBuilder::config().timeout_global(..)`.

use percent_encoding::{utf8_percent_encode, AsciiSet, CONTROLS};
use serde_json::Value;
use std::sync::{Arc, OnceLock};
use std::time::Duration;

/// Setara `encodeURIComponent` JavaScript: semua kecuali
/// A-Z a-z 0-9 - _ . ~ di-encode.
const ENCODE_SET: &AsciiSet = &CONTROLS
    .add(b' ')
    .add(b'"')
    .add(b'#')
    .add(b'$')
    .add(b'%')
    .add(b'&')
    .add(b'\'')
    .add(b'(')
    .add(b')')
    .add(b'*')
    .add(b'+')
    .add(b',')
    .add(b'/')
    .add(b':')
    .add(b';')
    .add(b'<')
    .add(b'=')
    .add(b'>')
    .add(b'?')
    .add(b'@')
    .add(b'[')
    .add(b'\\')
    .add(b']')
    .add(b'^')
    .add(b'`')
    .add(b'{')
    .add(b'|')
    .add(b'}');

pub fn enc(s: &str) -> String {
    utf8_percent_encode(s, ENCODE_SET).to_string()
}

/// Root cert dari SSL_CERT_FILE bila env itu ada (konvensi curl/OpenSSL;
/// dipakai probe host di VM yang egress-nya lewat proxy TLS dengan CA
/// sendiri). Di Android env ini tidak ada -> webpki-roots bawaan ureq.
fn root_certs_from_env() -> Option<ureq::tls::RootCerts> {
    let path = std::env::var("SSL_CERT_FILE").ok()?;
    let pem = std::fs::read(path).ok()?;
    let certs: Vec<ureq::tls::Certificate<'static>> = ureq::tls::parse_pem(&pem)
        .filter_map(|item| match item {
            Ok(ureq::tls::PemItem::Certificate(cert)) => Some(cert),
            _ => None,
        })
        .collect();
    if certs.is_empty() {
        None
    } else {
        Some(ureq::tls::RootCerts::new_with_certs(&certs))
    }
}

fn agent() -> &'static ureq::Agent {
    static AGENT: OnceLock<ureq::Agent> = OnceLock::new();
    AGENT.get_or_init(|| {
        // Provider ring memang pilihan sadar (aws-lc-rs butuh CMake di
        // NDK); deprecation-nya soal post-quantum, bukan keamanan TLS
        // yang dipakai di sini.
        #[allow(deprecated)]
        let provider = rustls::crypto::ring::default_provider();
        let mut tls_builder = ureq::tls::TlsConfig::builder()
            .provider(ureq::tls::TlsProvider::Rustls)
            .unversioned_rustls_crypto_provider(Arc::new(provider));
        if let Some(roots) = root_certs_from_env() {
            tls_builder = tls_builder.root_certs(roots);
        }
        let tls = tls_builder.build();
        ureq::Agent::config_builder()
            .tls_config(tls)
            // Hormati HTTPS_PROXY bila ada (probe host di VM lewat proxy
            // egress); di Android env ini tidak ada -> koneksi langsung.
            .proxy(ureq::Proxy::try_from_env())
            // Status HTTP bukan error transport: pemanggil yang memutuskan
            // arti 404/403/dll (SponsorBlock 404 = kosong, Supabase, probe).
            .http_status_as_error(false)
            .timeout_global(Some(Duration::from_secs(15)))
            .build()
            .new_agent()
    })
}

pub struct Resp {
    pub status: u16,
    pub body: String,
}

impl Resp {
    pub fn ok(&self) -> bool {
        (200..300).contains(&self.status)
    }
    pub fn json(&self) -> Result<Value, String> {
        serde_json::from_str(&self.body).map_err(|_| "respons bukan JSON".to_string())
    }
}

/// Satu request. `body` Some -> dikirim sebagai JSON (Content-Type
/// application/json kecuali pemanggil menimpanya lewat headers).
/// Error transport dipetakan ke pesan pendek TANPA URL (URL stream /
/// progress bisa membawa token dan tidak boleh masuk log/pesan).
pub fn request(
    method: &str,
    url: &str,
    headers: &[(&str, &str)],
    body: Option<&Value>,
    timeout_secs: u64,
) -> Result<Resp, String> {
    request_inner(method, url, headers, body, timeout_secs, true)
}

fn request_inner(
    method: &str,
    url: &str,
    headers: &[(&str, &str)],
    body: Option<&Value>,
    timeout_secs: u64,
    follow_redirects: bool,
) -> Result<Resp, String> {
    let agent = agent();
    let timeout = Some(Duration::from_secs(timeout_secs));
    let result = match method {
        "GET" | "DELETE" | "HEAD" => {
            let mut req = match method {
                "GET" => agent.get(url),
                "DELETE" => agent.delete(url),
                _ => agent.head(url),
            }
            .config()
            .timeout_global(timeout)
            // max_redirects(0): respons 3xx dikembalikan apa adanya,
            // pemanggil yang memvalidasi host memutuskan (lihat get_no_redirect).
            .max_redirects(if follow_redirects { 5 } else { 0 })
            .build();
            for (k, v) in headers {
                req = req.header(*k, *v);
            }
            match body {
                // GET/DELETE dengan body (PostgREST DELETE kadang): paksa.
                Some(b) => req.force_send_body().send_json(b),
                None => req.call(),
            }
        }
        "POST" | "PUT" | "PATCH" => {
            let mut req = match method {
                "POST" => agent.post(url),
                "PUT" => agent.put(url),
                _ => agent.patch(url),
            }
            .config()
            .timeout_global(timeout)
            .build();
            for (k, v) in headers {
                req = req.header(*k, *v);
            }
            match body {
                Some(b) => req.send_json(b),
                None => req.send_empty(),
            }
        }
        other => return Err(format!("method HTTP tidak dikenal: {other}")),
    };
    let mut resp = result.map_err(|e| transport_error(&e))?;
    let status = resp.status().as_u16();
    let body = resp
        .body_mut()
        .with_config()
        .limit(16 * 1024 * 1024)
        .lossy_utf8(true)
        .read_to_string()
        .map_err(|e| format!("gagal membaca respons server: {}", transport_error(&e)))?;
    Ok(Resp { status, body })
}

pub fn get(url: &str, headers: &[(&str, &str)], timeout_secs: u64) -> Result<Resp, String> {
    request("GET", url, headers, None, timeout_secs)
}

/// GET yang TIDAK mengikuti redirect: untuk URL yang host-nya sudah
/// divalidasi allowlist (progress converter), redirect tidak boleh
/// membawa request ke host lain di luar allowlist.
pub fn get_no_redirect(
    url: &str,
    headers: &[(&str, &str)],
    timeout_secs: u64,
) -> Result<Resp, String> {
    request_inner("GET", url, headers, None, timeout_secs, false)
}

pub fn post_json(
    url: &str,
    headers: &[(&str, &str)],
    body: &Value,
    timeout_secs: u64,
) -> Result<Resp, String> {
    request("POST", url, headers, Some(body), timeout_secs)
}

/// Probe Range untuk URL stream: hanya status yang diambil, body tidak
/// dibaca sama sekali (menunggu body googlevideo yang di-throttle bisa
/// menambah detik; status 200/206 sudah membuktikan URL bisa di-GET).
/// Mengembalikan status HTTP.
pub fn probe_range(url: &str, user_agent: &str, range: &str) -> Result<u16, String> {
    let resp = agent()
        .get(url)
        .config()
        .timeout_global(Some(Duration::from_secs(6)))
        .build()
        .header("User-Agent", user_agent)
        .header("Range", range)
        .call()
        .map_err(|e| transport_error(&e))?;
    Ok(resp.status().as_u16())
}

/// Probe Range dengan header tambahan (fallback proxy server Azusa:
/// Authorization JWT + X-Pinggy-No-Screen). Status saja yang kembali;
/// header/token tidak pernah masuk pesan error.
pub fn probe_range_headers(
    url: &str,
    headers: &[(&str, &str)],
    range: &str,
) -> Result<u16, String> {
    let mut req = agent()
        .get(url)
        .config()
        .timeout_global(Some(Duration::from_secs(10)))
        .build()
        .header("Range", range);
    for (k, v) in headers {
        req = req.header(*k, *v);
    }
    let resp = req.call().map_err(|e| transport_error(&e))?;
    Ok(resp.status().as_u16())
}

fn transport_error(e: &ureq::Error) -> String {
    // Jangan sertakan URL: pesan ureq bisa memuat URI lengkap. Jenis
    // error saja cukup untuk diagnosis.
    match e {
        ureq::Error::Timeout(_) => "permintaan ke server timeout".to_string(),
        ureq::Error::HostNotFound => "server tidak ditemukan".to_string(),
        ureq::Error::ConnectionFailed => "koneksi ke server gagal".to_string(),
        ureq::Error::Tls(m) => format!("koneksi aman (TLS) gagal: {m}"),
        ureq::Error::Rustls(err) => format!("koneksi aman (TLS) gagal: {err}"),
        ureq::Error::Io(err) => format!("koneksi ke server gagal ({})", err.kind()),
        ureq::Error::Protocol(err) => format!("respons server tidak valid ({err})"),
        ureq::Error::StatusCode(code) => format!("server merespons {code}"),
        _ => "permintaan ke server gagal".to_string(),
    }
}
