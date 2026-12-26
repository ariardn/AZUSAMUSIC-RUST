//! Klien Spotify personal Azusa Music (full Rust).
//!
//! Meniru pendekatan plugin Spotube: cookie sesi web `sp_dc` milik pengguna
//! ditukar menjadi access token (dengan TOTP), lalu GraphQL internal
//! Spotify dipakai untuk membaca beranda personal, playlist, album, dan
//! library. Cookie tidak pernah di-log dan tidak meninggalkan perangkat.

use hmac::{Hmac, Mac};
use sha1::Sha1;

pub const NUANCE_URL: &str =
    "https://gist.githubusercontent.com/raw/22ed9c6ba463899e933427f7de1f0eef/nuances.json";
pub const SERVER_TIME_URL: &str = "https://open.spotify.com/api/server-time";
pub const TOKEN_URL: &str = "https://open.spotify.com/api/token";
pub const GRAPHQL_URL: &str = "https://api-partner.spotify.com/pathfinder/v2/query";

/// Hash persisted-query adalah konstanta protokol web player Spotify.
pub mod operations {
    pub const HOME: &str = "3357ffed7961629ba92b4e0a41514e4d5004a14355c964c23ce442205c9e44a1";
    pub const FETCH_PLAYLIST: &str =
        "cd2275433b29f7316176e7b5b5e098ae7744724e1a52d63549c76636b3257749";
    pub const GET_ALBUM: &str = "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10";
    pub const LIBRARY_V3: &str =
        "390c78e5b951029bad359785e69b07b536a509c581cbcd0aded5e5067f187455";
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SpotifyError {
    InvalidCookie(&'static str),
    InvalidSecret,
    Http(String),
    Rejected(u16),
}

impl std::fmt::Display for SpotifyError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            SpotifyError::InvalidCookie(name) => {
                write!(f, "Format cookie {name} tidak valid.")
            }
            SpotifyError::InvalidSecret => write!(f, "Data verifikasi Spotify tidak valid."),
            SpotifyError::Http(msg) => write!(f, "Tidak bisa menghubungi Spotify: {msg}"),
            SpotifyError::Rejected(status) => {
                write!(f, "Spotify menolak permintaan (HTTP {status}).")
            }
        }
    }
}

impl std::error::Error for SpotifyError {}

/// Terima nilai mentah, `sp_dc=<nilai>`, atau string cookie utuh yang
/// mengandung `sp_dc`; kembalikan nilainya saja.
pub fn clean_cookie(raw: &str, name: &'static str) -> Result<String, SpotifyError> {
    let mut value = raw.trim().to_string();
    if let Some(pos) = find_named_cookie(&value, name) {
        value = value[pos..].to_string();
    } else if let Some(eq) = value.find('=') {
        // Hanya potong di '=' pertama bila awalan sebelum '=' bukan bagian
        // dari nilai cookie itu sendiri (nilai sp_dc bisa mengandung '=').
        let head = &value[..eq];
        if head.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') && !head.is_empty() {
            value = value[eq + 1..].trim().to_string();
        }
    }
    if let Some(semi) = value.find(';') {
        value.truncate(semi);
    }
    let value = value.trim().to_string();
    let valid = (20..=500).contains(&value.len())
        && value
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || "._~%+-/=".contains(c));
    if !valid {
        return Err(SpotifyError::InvalidCookie(name));
    }
    Ok(value)
}

fn find_named_cookie(s: &str, name: &str) -> Option<usize> {
    let needle = format!("{name}=");
    let mut start = 0;
    while let Some(idx) = s[start..].find(&needle) {
        let at = start + idx;
        let boundary = at == 0 || s[..at].trim_end().ends_with(';');
        if boundary {
            return Some(at + needle.len());
        }
        start = at + needle.len();
    }
    None
}

const BASE32_ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

pub fn base32_decode(input: &str) -> Result<Vec<u8>, SpotifyError> {
    let clean: String = input
        .to_uppercase()
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '=')
        .collect();
    let mut bits = 0u32;
    let mut value = 0u32;
    let mut bytes = Vec::new();
    for ch in clean.bytes() {
        let idx = BASE32_ALPHABET
            .iter()
            .position(|&a| a == ch)
            .ok_or(SpotifyError::InvalidSecret)? as u32;
        value = (value << 5) | idx;
        bits += 5;
        if bits >= 8 {
            bytes.push(((value >> (bits - 8)) & 0xff) as u8);
            bits -= 8;
        }
    }
    Ok(bytes)
}

/// TOTP RFC 6238, HMAC-SHA1, periode 30 detik, 6 digit.
pub fn totp(key: &[u8], epoch_seconds: u64) -> String {
    let counter = epoch_seconds / 30;
    let mut mac = Hmac::<Sha1>::new_from_slice(key).expect("HMAC menerima kunci ukuran apa pun");
    mac.update(&counter.to_be_bytes());
    let digest = mac.finalize().into_bytes();
    let offset = (digest[digest.len() - 1] & 0x0f) as usize;
    let binary = ((digest[offset] as u32 & 0x7f) << 24)
        | ((digest[offset + 1] as u32) << 16)
        | ((digest[offset + 2] as u32) << 8)
        | digest[offset + 3] as u32;
    format!("{:06}", binary % 1_000_000)
}

pub fn totp_from_base32(secret: &str, epoch_seconds: u64) -> Result<String, SpotifyError> {
    Ok(totp(&base32_decode(secret)?, epoch_seconds))
}

/// URL tukar cookie menjadi token, sama seperti web player Spotify.
pub fn token_url(totp_code: &str, server_time_ms: u64, nuance_version: u32) -> String {
    format!(
        "{TOKEN_URL}?reason=transport&productType=web-player&totp={totp_code}\
         &totpServer={totp_code}&totpVer={nuance_version}&sTime={}&cTime={server_time_ms}",
        server_time_ms / 1000
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn totp_rfc6238_vector() {
        // RFC 6238 Appendix B, SHA-1, secret "12345678901234567890".
        let key = b"12345678901234567890";
        assert_eq!(totp(key, 59), "287082");
        assert_eq!(totp(key, 1_111_111_109), "081804");
        assert_eq!(totp(key, 1_234_567_890), "005924");
    }

    #[test]
    fn base32_roundtrip_known() {
        // "MY======" adalah base32 dari "f"; "MZXW6===" dari "foo".
        assert_eq!(base32_decode("MY======").unwrap(), b"f");
        assert_eq!(base32_decode("MZXW6===").unwrap(), b"foo");
        assert!(base32_decode("bukan base32!").is_err());
    }

    #[test]
    fn clean_cookie_forms() {
        let v = "AQD1234567890abcdefghij";
        assert_eq!(clean_cookie(v, "sp_dc").unwrap(), v);
        assert_eq!(clean_cookie(&format!("sp_dc={v}"), "sp_dc").unwrap(), v);
        assert_eq!(
            clean_cookie(&format!("sp_t=xyz; sp_dc={v}; lain=1"), "sp_dc").unwrap(),
            v
        );
        assert!(clean_cookie("pendek", "sp_dc").is_err());
        assert!(clean_cookie("", "sp_dc").is_err());
    }
}
