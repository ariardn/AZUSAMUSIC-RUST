//! Klien InnerTube YouTube Music (full Rust).
//!
//! Fase 0: memilih format audio yang bisa didecode decoder Rust dan
//! mem-parsing respons player endpoint. Katalog (home/search/charts)
//! menyusul di fase 1, memporting perilaku server Azusa versi web.

use serde_json::Value;

pub const PLAYER_URL: &str = "https://music.youtube.com/youtubei/v1/player";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AudioFormat {
    pub itag: u64,
    pub mime_type: String,
    pub bitrate: u64,
    pub url: String,
}

/// Pilih format audio terbaik yang ramah decoder Rust:
/// m4a/AAC (itag 140) diutamakan, lalu audio mp4 bitrate tertinggi,
/// terakhir audio apa pun yang URL-nya langsung (tanpa signature cipher).
pub fn pick_audio_format(player_response: &Value) -> Option<AudioFormat> {
    let formats = player_response
        .pointer("/streamingData/adaptiveFormats")?
        .as_array()?;
    let mut candidates: Vec<AudioFormat> = formats
        .iter()
        .filter_map(|f| {
            let mime = f.get("mimeType")?.as_str()?;
            if !mime.starts_with("audio/") {
                return None;
            }
            Some(AudioFormat {
                itag: f.get("itag")?.as_u64()?,
                mime_type: mime.to_string(),
                bitrate: f.get("bitrate").and_then(Value::as_u64).unwrap_or(0),
                url: f.get("url")?.as_str()?.to_string(),
            })
        })
        .collect();
    candidates.sort_by_key(|f| {
        let rank = if f.itag == 140 {
            0
        } else if f.mime_type.starts_with("audio/mp4") {
            1
        } else {
            2
        };
        (rank, std::cmp::Reverse(f.bitrate))
    });
    candidates.into_iter().next()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn picks_itag140_first() {
        let resp = json!({"streamingData": {"adaptiveFormats": [
            {"itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "url": "https://x/251"},
            {"itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "url": "https://x/140"},
            {"itag": 137, "mimeType": "video/mp4", "bitrate": 4000000, "url": "https://x/137"}
        ]}});
        let picked = pick_audio_format(&resp).unwrap();
        assert_eq!(picked.itag, 140);
    }

    #[test]
    fn skips_ciphered_formats_without_url() {
        let resp = json!({"streamingData": {"adaptiveFormats": [
            {"itag": 140, "mimeType": "audio/mp4", "bitrate": 128000, "signatureCipher": "s=abc"},
            {"itag": 251, "mimeType": "audio/webm", "bitrate": 160000, "url": "https://x/251"}
        ]}});
        assert_eq!(pick_audio_format(&resp).unwrap().itag, 251);
        assert!(pick_audio_format(&json!({})).is_none());
    }
}
