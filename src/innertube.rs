//! Klien InnerTube YouTube Music + layanan katalog/playback terkait
//! (stream, lirik, SponsorBlock, resolve link, impor Spotify, unduhan
//! loader.to). Resep client & parser diporting dari server.js web Azusa.

use crate::http;
use crate::parse::*;
use serde_json::{json, Map, Value};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const YTM: &str = "https://music.youtube.com/youtubei/v1";
const YT_TIMEOUT: u64 = 12;
const STREAM_TIMEOUT: u64 = 6;

const WEB_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";

fn context() -> Value {
    json!({
        "client": {
            "clientName": "WEB_REMIX",
            "clientVersion": "1.20240101.00.00",
            "hl": "id",
            "gl": "ID"
        }
    })
}

/// Satu panggilan InnerTube katalog (WEB_REMIX anonim).
fn yt(endpoint: &str, mut body: Value, timeout_secs: u64) -> Result<Value, String> {
    if let Value::Object(map) = &mut body {
        map.insert("context".into(), context());
    }
    let resp = http::post_json(
        &format!("{YTM}/{endpoint}?prettyPrint=false"),
        &[
            ("Content-Type", "application/json"),
            ("Origin", "https://music.youtube.com"),
            ("Referer", "https://music.youtube.com/"),
            ("User-Agent", WEB_UA),
        ],
        &body,
        timeout_secs,
    )?;
    if !resp.ok() {
        return Err(format!(
            "permintaan ke YouTube Music gagal ({})",
            resp.status
        ));
    }
    resp.json()
        .map_err(|_| "YouTube Music mengembalikan respons tidak valid".to_string())
}

// --- validasi id (padanan regex server.js) ---

pub fn is_id(s: &str, min: usize, max: usize) -> bool {
    s.len() >= min
        && s.len() <= max
        && s.chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

pub fn is_params(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 1024
        && s.chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '+' | '/' | '='))
}

fn req_str<'a>(payload: &'a Value, key: &str) -> Result<&'a str, String> {
    payload
        .get(key)
        .and_then(|v| v.as_str())
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| format!("parameter wajib kosong: {key}"))
}

fn opt_str<'a>(payload: &'a Value, key: &str) -> Option<&'a str> {
    payload
        .get(key)
        .and_then(|v| v.as_str())
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
}

// --- katalog ---

pub fn home() -> Result<Value, String> {
    let d = yt("browse", json!({ "browseId": "FEmusic_home" }), YT_TIMEOUT)?;
    let sl = find_first(&d, "sectionListRenderer");
    let mut sections = sl
        .and_then(|s| s.get("contents"))
        .and_then(|c| c.as_array())
        .map(|c| parse_sections(Some(c)))
        .unwrap_or_default();
    let mut token = continuation_token(&d).or_else(|| {
        sl.and_then(|s| s.get("continuations"))
            .and_then(|c| c.as_array())
            .and_then(|a| a.first())
            .and_then(|c| c.get("nextContinuationData"))
            .and_then(|n| n.get("continuation"))
            .and_then(|c| c.as_str())
            .map(|s| s.to_string())
    });
    let mut n = 0;
    while let Some(t) = token.take() {
        if n >= 3 {
            break;
        }
        // Continuation gagal di tengah: kembalikan section yang sudah
        // didapat daripada menggagalkan seluruh Beranda.
        let Ok(d2) = yt("browse", json!({ "continuation": t }), YT_TIMEOUT) else {
            break;
        };
        let added = continuation_contents(&d2);
        if added.is_empty() {
            break;
        }
        sections.extend(parse_sections(Some(&added)));
        token = continuation_token(&d2);
        n += 1;
    }
    Ok(json!({ "sections": sections }))
}

pub fn charts() -> Result<Value, String> {
    let d = yt("browse", json!({ "browseId": "FEmusic_charts" }), YT_TIMEOUT)?;
    let sections = find_first(&d, "sectionListRenderer")
        .and_then(|s| s.get("contents"))
        .and_then(|c| c.as_array())
        .map(|c| parse_sections(Some(c)))
        .unwrap_or_default();
    Ok(json!({ "sections": sections }))
}

pub fn moods() -> Result<Value, String> {
    let d = yt(
        "browse",
        json!({ "browseId": "FEmusic_moods_and_genres" }),
        YT_TIMEOUT,
    )?;
    let mut buttons = Vec::new();
    find_all(&d, "musicNavigationButtonRenderer", &mut buttons);
    let categories: Vec<Value> = buttons
        .iter()
        .filter_map(|b| {
            let be = b.get("clickCommand")?.get("browseEndpoint")?;
            let browse_id = be.get("browseId")?.as_str()?;
            let color = b
                .get("solid")
                .and_then(|s| s.get("leftStripeColor"))
                .and_then(|c| c.as_u64())
                .map(|c| format!("#{:06x}", (c as u32) & 0x00ff_ffff));
            Some(json!({
                "title": text(b.get("buttonText")),
                "color": color,
                "browseId": browse_id,
                "params": be.get("params").cloned().unwrap_or(Value::Null),
            }))
        })
        .collect();
    Ok(json!({ "categories": categories }))
}

const SEARCH_PARAMS: &[(&str, &str)] = &[
    ("songs", "EgWKAQIIAWoMEA4QChADEAQQCRAF"),
    ("videos", "EgWKAQIQAWoMEA4QChADEAQQCRAF"),
    ("albums", "EgWKAQIYAWoMEA4QChADEAQQCRAF"),
    ("artists", "EgWKAQIgAWoMEA4QChADEAQQCRAF"),
    ("playlists", "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU="),
];

pub fn search(payload: &Value) -> Result<Value, String> {
    let q = req_str(payload, "q")?;
    if q.chars().count() > 200 {
        return Err("parameter terlalu panjang: q".into());
    }
    let filter = opt_str(payload, "filter").unwrap_or("");
    let mut body = json!({ "query": q });
    if !filter.is_empty() && filter != "all" {
        let params = SEARCH_PARAMS
            .iter()
            .find(|(name, _)| *name == filter)
            .map(|(_, p)| *p)
            .ok_or_else(|| "parameter tidak valid: filter".to_string())?;
        body["params"] = json!(params);
    }
    let d = yt("search", body, YT_TIMEOUT)?;
    let mut sections: Vec<Value> = Vec::new();
    let mut shelves = Vec::new();
    find_all(&d, "musicShelfRenderer", &mut shelves);
    for shelf in shelves {
        let items: Vec<Value> = shelf
            .get("contents")
            .and_then(|c| c.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|c| c.get("musicResponsiveListItemRenderer").map(parse_list_item))
                    .filter(|x| {
                        x.get("title")
                            .and_then(|t| t.as_str())
                            .is_some_and(|t| !t.is_empty())
                    })
                    .collect()
            })
            .unwrap_or_default();
        if !items.is_empty() {
            sections.push(json!({ "title": text(shelf.get("title")), "items": items }));
        }
    }
    if sections.is_empty() {
        // Layout pencarian umum baru: itemSectionRenderer datar.
        let mut flat: Vec<Value> = Vec::new();
        let mut seen: Vec<String> = Vec::new();
        let mut secs = Vec::new();
        find_all(&d, "itemSectionRenderer", &mut secs);
        for sec in secs {
            if let Some(contents) = sec.get("contents").and_then(|c| c.as_array()) {
                for c in contents {
                    if let Some(r) = c.get("musicResponsiveListItemRenderer") {
                        let it = parse_list_item(r);
                        let key = it
                            .get("videoId")
                            .and_then(|v| v.as_str())
                            .or_else(|| it.get("browseId").and_then(|v| v.as_str()))
                            .or_else(|| it.get("title").and_then(|v| v.as_str()))
                            .unwrap_or("")
                            .to_string();
                        let title_ok = it
                            .get("title")
                            .and_then(|t| t.as_str())
                            .is_some_and(|t| !t.is_empty());
                        if title_ok && !seen.contains(&key) {
                            seen.push(key);
                            flat.push(it);
                        }
                    }
                }
            }
        }
        if !flat.is_empty() {
            sections.push(json!({ "title": "Results", "items": flat }));
        }
    }
    if let Some(top) = find_first(&d, "musicCardShelfRenderer") {
        let nav = top
            .get("title")
            .and_then(|t| find_first(t, "navigationEndpoint"));
        let info = endpoint_info(nav);
        let ty = if info.get("videoId").and_then(|v| v.as_str()).is_some() {
            "song".to_string()
        } else {
            info.get("browseType")
                .and_then(|v| v.as_str())
                .unwrap_or("song")
                .to_string()
        };
        let mut item = Map::new();
        item.insert("type".into(), json!(ty));
        item.insert("title".into(), json!(text(top.get("title"))));
        item.insert("subtitle".into(), json!(text(top.get("subtitle"))));
        item.insert(
            "thumbnail".into(),
            thumbs(top.get("thumbnail")).map_or(Value::Null, Value::String),
        );
        for (k, v) in info {
            item.insert(k, v);
        }
        sections.insert(
            0,
            json!({ "title": "Top result", "items": [Value::Object(item)] }),
        );
    }
    Ok(json!({ "sections": sections }))
}

pub fn suggest(payload: &Value) -> Result<Value, String> {
    let q = req_str(payload, "q")?;
    let d = yt(
        "music/get_search_suggestions",
        json!({ "input": q }),
        YT_TIMEOUT,
    )?;
    let mut renderers = Vec::new();
    find_all(&d, "searchSuggestionRenderer", &mut renderers);
    let suggestions: Vec<String> = renderers
        .iter()
        .map(|s| text(s.get("suggestion")))
        .collect();
    Ok(json!({ "suggestions": suggestions }))
}

// --- playback: next / related / browse ---

pub fn next(payload: &Value) -> Result<Value, String> {
    let video_id = opt_str(payload, "videoId");
    let playlist_id = opt_str(payload, "playlistId");
    let params = opt_str(payload, "params");
    if video_id.is_none() && playlist_id.is_none() {
        return Err("parameter wajib kosong: videoId atau playlistId".into());
    }
    if let Some(v) = video_id {
        if !is_id(v, 6, 20) {
            return Err("parameter tidak valid: videoId".into());
        }
    }
    if let Some(p) = playlist_id {
        if !is_id(p, 2, 128) {
            return Err("parameter tidak valid: playlistId".into());
        }
    }
    let mut body = json!({
        "isAudioOnly": true,
        "tunerSettingValue": "AUTOMIX_SETTING_NORMAL"
    });
    if let Some(v) = video_id {
        body["videoId"] = json!(v);
        body["playlistId"] = json!(playlist_id
            .map(|p| p.to_string())
            .unwrap_or_else(|| format!("RDAMVM{v}")));
        body["watchEndpointMusicSupportedConfigs"] = json!({
            "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
        });
    } else {
        body["playlistId"] = json!(playlist_id.unwrap());
    }
    if let Some(p) = params {
        if !is_params(p) {
            return Err("parameter tidak valid: params".into());
        }
        body["params"] = json!(p);
    }
    let d = yt("next", body, YT_TIMEOUT)?;
    let mut panels = Vec::new();
    find_all(&d, "playlistPanelVideoRenderer", &mut panels);
    let queue: Vec<Value> = panels
        .iter()
        .map(|p| {
            json!({
                "videoId": p.get("videoId").cloned().unwrap_or(Value::Null),
                "title": display_title(&text(p.get("title"))),
                "artist": text(p.get("shortBylineText").or_else(|| p.get("longBylineText"))),
                "artists": runs_info(p.get("longBylineText")),
                "duration": text(p.get("lengthText")),
                "thumbnail": thumbs(p.get("thumbnail")),
                "selected": p.get("selected").and_then(|v| v.as_bool()).unwrap_or(false),
            })
        })
        .collect();
    let mut lyrics_browse_id: Option<String> = None;
    let mut related_browse_id: Option<String> = None;
    let mut tabs = Vec::new();
    find_all(&d, "tabRenderer", &mut tabs);
    for tab in tabs {
        let id = tab
            .get("endpoint")
            .and_then(|e| e.get("browseEndpoint"))
            .and_then(|b| b.get("browseId"))
            .and_then(|v| v.as_str());
        if let Some(id) = id {
            if id.starts_with("MPLYt") {
                lyrics_browse_id = Some(id.to_string());
            }
            if id.starts_with("MPTRt") {
                related_browse_id = Some(id.to_string());
            }
        }
    }
    Ok(json!({
        "queue": queue,
        "lyricsBrowseId": lyrics_browse_id,
        "relatedBrowseId": related_browse_id,
    }))
}

pub fn related(payload: &Value) -> Result<Value, String> {
    let browse_id = req_str(payload, "browseId")?;
    if !is_id(browse_id, 2, 128) {
        return Err("parameter tidak valid: browseId".into());
    }
    let d = yt("browse", json!({ "browseId": browse_id }), YT_TIMEOUT)?;
    let mut sections = find_first(&d, "sectionListRenderer")
        .and_then(|s| s.get("contents"))
        .and_then(|c| c.as_array())
        .map(|c| parse_sections(Some(c)))
        .unwrap_or_default();
    let mut grids = Vec::new();
    find_all(&d, "gridRenderer", &mut grids);
    for g in grids {
        let items: Vec<Value> = g
            .get("items")
            .and_then(|c| c.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|c| {
                        if let Some(r) = c.get("musicTwoRowItemRenderer") {
                            Some(parse_two_row(r))
                        } else {
                            c.get("musicResponsiveListItemRenderer").map(parse_list_item)
                        }
                    })
                    .filter(|x| {
                        x.get("title")
                            .and_then(|t| t.as_str())
                            .is_some_and(|t| !t.is_empty())
                    })
                    .collect()
            })
            .unwrap_or_default();
        if !items.is_empty() {
            let title = g
                .get("header")
                .and_then(|h| find_first(h, "title"))
                .map(|t| text(Some(t)))
                .unwrap_or_default();
            sections.push(json!({ "title": title, "items": items }));
        }
    }
    sections.retain(|s| {
        s.get("items")
            .and_then(|i| i.as_array())
            .is_some_and(|a| !a.is_empty())
    });
    Ok(json!({ "sections": sections }))
}

pub fn browse(payload: &Value) -> Result<Value, String> {
    let raw_id = req_str(payload, "id")?;
    if !is_id(raw_id, 2, 128) {
        return Err("parameter tidak valid: id".into());
    }
    let params = opt_str(payload, "params");
    if let Some(p) = params {
        if !is_params(p) {
            return Err("parameter tidak valid: params".into());
        }
    }
    let mut id = raw_id.to_string();
    if (id.starts_with("PL") || id.starts_with("RDCLAK") || id.starts_with("OLAK"))
        && !id.starts_with("VL")
    {
        id = format!("VL{id}");
    }
    let mut body = json!({ "browseId": id });
    if let Some(p) = params {
        body["params"] = json!(p);
    }
    let d = yt("browse", body, YT_TIMEOUT)?;

    // header
    let h_resp = [
        "musicResponsiveHeaderRenderer",
        "musicDetailHeaderRenderer",
        "musicImmersiveHeaderRenderer",
        "musicVisualHeaderRenderer",
        "musicEditablePlaylistDetailHeaderRenderer",
    ]
    .iter()
    .find_map(|k| find_first(&d, k));
    let mut header: Option<Value> = h_resp.map(|h| {
        let subtitle = [text(h.get("subtitle")), text(h.get("secondSubtitle"))]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join(" • ");
        let description = {
            let direct = text(h.get("description"));
            if !direct.is_empty() {
                direct
            } else {
                find_first(h, "description")
                    .map(|v| text(Some(v)))
                    .unwrap_or_default()
            }
        };
        let mut artists = runs_info(h.get("subtitle"));
        artists.extend(runs_info(h.get("straplineTextOne")));
        let thumbnail = thumbs(h.get("thumbnail").or_else(|| h.get("foregroundThumbnail")))
            .or_else(|| thumbs(Some(h)));
        json!({
            "title": text(h.get("title")),
            "subtitle": subtitle,
            "description": description,
            "thumbnail": thumbnail,
            "artists": artists,
            "strapline": text(h.get("straplineTextOne")),
        })
    });

    let playlist_id = find_first(&d, "watchPlaylistEndpoint")
        .and_then(|w| w.get("playlistId"))
        .cloned()
        .unwrap_or(Value::Null);

    // daftar trek
    let mut shelves = Vec::new();
    find_all(&d, "musicShelfRenderer", &mut shelves);
    let mut playlist_shelves = Vec::new();
    find_all(&d, "musicPlaylistShelfRenderer", &mut playlist_shelves);
    shelves.extend(playlist_shelves);
    let mut tracks: Vec<Value> = Vec::new();
    for shelf in shelves {
        let items: Vec<Value> = shelf
            .get("contents")
            .and_then(|c| c.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|c| c.get("musicResponsiveListItemRenderer").map(parse_list_item))
                    .filter(|x| {
                        x.get("title")
                            .and_then(|t| t.as_str())
                            .is_some_and(|t| !t.is_empty())
                    })
                    .collect()
            })
            .unwrap_or_default();
        let with_video = items
            .iter()
            .filter(|i| i.get("videoId").and_then(|v| v.as_str()).is_some())
            .count();
        if !items.is_empty() && with_video * 2 >= items.len() && tracks.is_empty() {
            tracks = items;
        }
    }

    let mut sections = find_first(&d, "sectionListRenderer")
        .and_then(|s| s.get("contents"))
        .and_then(|c| c.as_array())
        .map(|c| parse_sections(Some(c)))
        .unwrap_or_default();
    sections.retain(|s| {
        let is_list = s.get("list").and_then(|v| v.as_bool()).unwrap_or(false);
        !is_list || tracks.is_empty()
    });
    if !tracks.is_empty() {
        let first_vid = tracks[0]
            .get("videoId")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        sections.retain(|s| {
            let is_list = s.get("list").and_then(|v| v.as_bool()).unwrap_or(false);
            let first = s
                .get("items")
                .and_then(|i| i.as_array())
                .and_then(|a| a.first())
                .and_then(|i| i.get("videoId"))
                .and_then(|v| v.as_str())
                .unwrap_or("");
            !(is_list && first == first_vid)
        });
    }

    let mut grids = Vec::new();
    find_all(&d, "gridRenderer", &mut grids);
    for g in grids {
        let items: Vec<Value> = g
            .get("items")
            .and_then(|c| c.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|c| c.get("musicTwoRowItemRenderer").map(parse_two_row))
                    .collect()
            })
            .unwrap_or_default();
        if !items.is_empty() {
            let title = g
                .get("header")
                .and_then(|h| find_first(h, "title"))
                .map(|t| text(Some(t)))
                .unwrap_or_default();
            sections.push(json!({ "title": title, "items": items }));
        }
    }

    if let Some(h) = &mut header {
        if h.get("thumbnail").map_or(true, |t| t.is_null()) {
            if let Some(first) = tracks.first() {
                h["thumbnail"] = first.get("thumbnail").cloned().unwrap_or(Value::Null);
            }
        }
    }
    // Halaman album sering tidak mencantumkan artis per trek: salin dari header.
    if let Some(h) = &header {
        if !tracks.is_empty() {
            let ha = h
                .get("artists")
                .and_then(|a| a.as_array())
                .and_then(|a| a.first())
                .cloned()
                .or_else(|| {
                    h.get("strapline")
                        .and_then(|s| s.as_str())
                        .filter(|s| !s.is_empty())
                        .map(|s| json!({ "name": s }))
                });
            if let Some(ha) = ha {
                if let Some(name) = ha.get("name").and_then(|n| n.as_str()) {
                    if !name.is_empty() {
                        for t in tracks.iter_mut() {
                            let has_artist = t
                                .get("artist")
                                .and_then(|a| a.as_str())
                                .is_some_and(|a| !a.is_empty())
                                || t.get("artists")
                                    .and_then(|a| a.as_array())
                                    .is_some_and(|a| !a.is_empty());
                            if !has_artist {
                                t["artist"] = json!(name);
                                t["artists"] = json!([ha.clone()]);
                                if let Some(bid) = ha.get("browseId") {
                                    t["artistBrowseId"] = bid.clone();
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Ok(json!({
        "header": header,
        "tracks": tracks,
        "sections": sections,
        "playlistId": playlist_id,
    }))
}

// --- SponsorBlock ---

pub fn sponsorblock(payload: &Value) -> Result<Value, String> {
    let video_id = req_str(payload, "videoId")?;
    if !is_id(video_id, 6, 20) {
        return Err("parameter tidak valid: videoId".into());
    }
    let cats = http::enc(
        &json!(["sponsor", "selfpromo", "interaction", "intro", "outro", "music_offtopic"])
            .to_string(),
    );
    let resp = http::get(
        &format!(
            "https://sponsor.ajay.app/api/skipSegments?videoID={}&categories={cats}",
            http::enc(video_id)
        ),
        &[],
        8,
    )?;
    if resp.status == 404 {
        return Ok(json!({ "segments": [] }));
    }
    if !resp.ok() {
        return Err(format!("permintaan SponsorBlock gagal ({})", resp.status));
    }
    let arr = resp
        .json()
        .map_err(|_| "SponsorBlock mengembalikan respons tidak valid".to_string())?;
    let mut segments: Vec<Value> = arr
        .as_array()
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .filter(|s| {
            s.get("actionType").and_then(|v| v.as_str()) == Some("skip")
                && s.get("segment").and_then(|v| v.as_array()).is_some()
        })
        .filter(|s| {
            let locked = s.get("locked");
            locked.and_then(|v| v.as_i64()) == Some(1)
                || locked.and_then(|v| v.as_bool()) == Some(true)
                || s.get("votes").and_then(|v| v.as_f64()).map_or(true, |v| v >= 0.0)
        })
        .filter_map(|s| {
            let seg = s.get("segment")?.as_array()?;
            let start = seg.first()?.as_f64()?;
            let end = seg.get(1)?.as_f64()?;
            if end > start && start >= 0.0 {
                Some(json!({
                    "category": s.get("category").cloned().unwrap_or(Value::Null),
                    "start": start,
                    "end": end,
                }))
            } else {
                None
            }
        })
        .collect();
    segments.sort_by(|a, b| {
        a["start"]
            .as_f64()
            .unwrap_or(0.0)
            .partial_cmp(&b["start"].as_f64().unwrap_or(0.0))
            .unwrap_or(std::cmp::Ordering::Equal)
    });
    Ok(json!({ "segments": segments }))
}

// --- stream audio langsung ---

struct StreamClient {
    name: &'static str,
    client: Value,
    ua: &'static str,
    /// Some("101") untuk VISIONOS 1.02 (header X-YouTube-Client-Name).
    client_id: Option<&'static str>,
    /// Resep NewPipe: endpoint youtubei.googleapis.com + visitor_id.
    new_pipe: bool,
}

fn stream_clients() -> Vec<StreamClient> {
    vec![
        StreamClient {
            name: "VISIONOS_1.04",
            client: json!({
                "clientName": "VISIONOS", "clientVersion": "1.04",
                "deviceMake": "Apple", "deviceModel": "RealityDevice17,1",
                "osName": "visionOS", "osVersion": "26.6.0.23O770",
                "hl": "en", "gl": "US"
            }),
            ua: "com.google.visionos.youtube/1.04 (RealityDevice17,1; visionOS 26.6.0.23O770)",
            client_id: None,
            new_pipe: true,
        },
        StreamClient {
            name: "VISIONOS_1.02",
            client: json!({
                "clientName": "VISIONOS", "clientVersion": "1.02",
                "deviceMake": "Apple", "deviceModel": "RealityDevice17,1",
                "osName": "visionOS", "osVersion": "26.5.23O471",
                "hl": "en", "gl": "US"
            }),
            ua: "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            client_id: Some("101"),
            new_pipe: false,
        },
        StreamClient {
            name: "ANDROID_VR_1.65.10",
            client: json!({
                "clientName": "ANDROID_VR", "clientVersion": "1.65.10",
                "deviceMake": "Oculus", "deviceModel": "Quest 3",
                "osName": "Android", "osVersion": "12L",
                "androidSdkVersion": 32, "hl": "en", "gl": "US"
            }),
            ua: "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            client_id: None,
            new_pipe: false,
        },
    ]
}

type VisitorCache = Mutex<Option<(String, Instant)>>;
static GUIDE_VISITOR: VisitorCache = Mutex::new(None);
static NEWPIPE_VISITOR: VisitorCache = Mutex::new(None);

fn cache_get(cache: &VisitorCache) -> Option<String> {
    let guard = cache.lock().ok()?;
    let (v, t) = guard.as_ref()?;
    if t.elapsed() < Duration::from_secs(60 * 60) {
        Some(v.clone())
    } else {
        None
    }
}

fn cache_put(cache: &VisitorCache, v: &str) {
    if let Ok(mut guard) = cache.lock() {
        *guard = Some((v.to_string(), Instant::now()));
    }
}

/// visitorData dari guide WEB_REMIX, cache 60 menit.
fn guide_visitor_data() -> Option<String> {
    if let Some(v) = cache_get(&GUIDE_VISITOR) {
        return Some(v);
    }
    let d = yt("guide", json!({}), STREAM_TIMEOUT).ok()?;
    let vd = d
        .get("responseContext")
        .and_then(|r| r.get("visitorData"))
        .and_then(|v| v.as_str())?
        .to_string();
    cache_put(&GUIDE_VISITOR, &vd);
    Some(vd)
}

/// visitorData resep NewPipe: endpoint visitor_id dengan UA visionOS.
fn newpipe_visitor_data(def: &StreamClient) -> Option<String> {
    if let Some(v) = cache_get(&NEWPIPE_VISITOR) {
        return Some(v);
    }
    let resp = http::post_json(
        "https://youtubei.googleapis.com/youtubei/v1/visitor_id?prettyPrint=false",
        &[
            ("Content-Type", "application/json"),
            ("User-Agent", def.ua),
            ("X-Goog-Api-Format-Version", "2"),
        ],
        &json!({ "context": { "client": def.client } }),
        STREAM_TIMEOUT,
    )
    .ok()?;
    if !resp.ok() {
        return None;
    }
    let d = resp.json().ok()?;
    let vd = d
        .get("responseContext")
        .and_then(|r| r.get("visitorData"))
        .and_then(|v| v.as_str())?
        .to_string();
    cache_put(&NEWPIPE_VISITOR, &vd);
    Some(vd)
}

pub fn random_token(n: usize) -> String {
    const CHARS: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let mut buf = vec![0u8; n];
    // Baca tepat n byte: fs::read("/dev/urandom") tidak pernah EOF.
    let urandom_ok = std::fs::File::open("/dev/urandom")
        .and_then(|mut f| {
            use std::io::Read;
            f.read_exact(&mut buf)
        })
        .is_ok();
    if urandom_ok {
    } else {
        // Cadangan sangat jarang: waktu sistem.
        let t = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        for (i, b) in buf.iter_mut().enumerate() {
            *b = ((t >> (i % 16 * 8)) & 0xff) as u8;
        }
    }
    buf.iter()
        .map(|b| CHARS[(*b as usize) % CHARS.len()] as char)
        .collect()
}

static STS_CACHE: Mutex<Option<(i64, Instant)>> = Mutex::new(None);

/// signatureTimestamp player JS terkini (scrape halaman watch, cache 6
/// jam, fallback 20802 seperti server.js).
fn signature_timestamp() -> i64 {
    if let Ok(guard) = STS_CACHE.lock() {
        if let Some((v, t)) = *guard {
            if t.elapsed() < Duration::from_secs(6 * 3600) {
                return v;
            }
        }
    }
    let mut sts: i64 = 20802;
    let scraped = (|| -> Option<i64> {
        let page = http::get(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            &[("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/140 Safari/537.36")],
            4,
        )
        .ok()?;
        let marker = "\"jsUrl\":\"";
        let start = page.body.find(marker)? + marker.len();
        let end = page.body[start..].find('"')? + start;
        let js_url = &page.body[start..end];
        let js = http::get(&format!("https://www.youtube.com{js_url}"), &[], 6).ok()?;
        let m = "signatureTimestamp:";
        let s = js.body.find(m)? + m.len();
        let digits: String = js.body[s..]
            .chars()
            .take_while(|c| c.is_ascii_digit())
            .collect();
        digits.parse().ok()
    })();
    if let Some(v) = scraped {
        sts = v;
    }
    if let Ok(mut guard) = STS_CACHE.lock() {
        *guard = Some((sts, Instant::now()));
    }
    sts
}

/// Pilih format audio. Mode YouTube Music (hq=false): itag 140 ->
/// audio/mp4 bitrate tertinggi -> audio apa pun bitrate tertinggi.
/// Mode Maks (hq=true): audio/mp4 bitrate tertinggi yang didukung
/// MediaPlayer (mis. itag 141/256/258 bila tersedia, bukan webm/opus
/// yang tidak selalu bisa diputar MediaPlayer) -> audio apa pun
/// bitrate tertinggi. Hanya format dengan URL langsung (cipher tersisih).
pub fn pick_audio_format(formats: &[Value], hq: bool) -> Option<Value> {
    let audio: Vec<&Value> = formats
        .iter()
        .filter(|f| {
            f.get("url").and_then(|u| u.as_str()).is_some()
                && f.get("mimeType")
                    .and_then(|m| m.as_str())
                    .is_some_and(|m| m.starts_with("audio/"))
        })
        .collect();
    if audio.is_empty() {
        return None;
    }
    if !hq {
        if let Some(f) = audio
            .iter()
            .find(|f| f.get("itag").and_then(|i| i.as_i64()) == Some(140))
        {
            return Some((*f).clone());
        }
    }
    let bitrate = |f: &Value| f.get("bitrate").and_then(|b| b.as_i64()).unwrap_or(0);
    let mp4: Vec<&&Value> = audio
        .iter()
        .filter(|f| {
            f.get("mimeType")
                .and_then(|m| m.as_str())
                .is_some_and(|m| m.starts_with("audio/mp4"))
        })
        .collect();
    if let Some(f) = mp4.iter().max_by_key(|f| bitrate(f)) {
        return Some((**f).clone());
    }
    audio
        .iter()
        .max_by_key(|f| bitrate(f))
        .map(|f| (*f).clone())
}

fn try_stream_client(
    video_id: &str,
    def: &StreamClient,
    visitor_data: Option<&str>,
    hq: bool,
) -> Result<Value, String> {
    let mut client = def.client.clone();
    if let Some(vd) = visitor_data {
        client["visitorData"] = json!(vd);
    }
    let (url, headers, body): (String, Vec<(&str, String)>, Value) = if def.new_pipe {
        (
            format!(
                "https://youtubei.googleapis.com/youtubei/v1/player?t={}&id={}&prettyPrint=false",
                random_token(16),
                http::enc(video_id)
            ),
            vec![
                ("Content-Type", "application/json".into()),
                ("User-Agent", def.ua.into()),
                ("X-Goog-Api-Format-Version", "2".into()),
            ],
            json!({
                "context": { "client": client },
                "videoId": video_id,
                "cpn": random_token(16),
                "contentCheckOk": true,
                "racyCheckOk": true
            }),
        )
    } else {
        let mut headers = vec![
            ("Content-Type", "application/json".to_string()),
            ("User-Agent", def.ua.to_string()),
            ("Origin", "https://www.youtube.com".to_string()),
            ("Referer", "https://www.youtube.com/".to_string()),
        ];
        if let Some(cid) = def.client_id {
            headers.push(("X-YouTube-Client-Name", cid.to_string()));
            headers.push((
                "X-YouTube-Client-Version",
                def.client["clientVersion"]
                    .as_str()
                    .unwrap_or("")
                    .to_string(),
            ));
            if let Some(vd) = visitor_data {
                headers.push(("X-Goog-Visitor-Id", vd.to_string()));
            }
        }
        (
            "https://www.youtube.com/youtubei/v1/player?prettyPrint=false".to_string(),
            headers,
            json!({
                "context": { "client": client },
                "videoId": video_id,
                "playbackContext": {
                    "contentPlaybackContext": { "signatureTimestamp": signature_timestamp() }
                },
                "contentCheckOk": true,
                "racyCheckOk": true
            }),
        )
    };
    let header_refs: Vec<(&str, &str)> = headers
        .iter()
        .map(|(k, v)| (*k, v.as_str()))
        .collect();
    let resp = http::post_json(&url, &header_refs, &body, STREAM_TIMEOUT)
        .map_err(|_| "permintaan player gagal".to_string())?;
    if !resp.ok() {
        return Err(format!("permintaan player gagal ({})", resp.status));
    }
    let d = resp
        .json()
        .map_err(|_| "player mengembalikan respons tidak valid".to_string())?;
    let status = d
        .get("playabilityStatus")
        .and_then(|p| p.get("status"))
        .and_then(|s| s.as_str())
        .unwrap_or("");
    let formats = d
        .get("streamingData")
        .and_then(|s| s.get("adaptiveFormats"))
        .and_then(|f| f.as_array())
        .cloned()
        .unwrap_or_default();
    let pick = pick_audio_format(&formats, hq);
    if status != "OK" || pick.is_none() {
        let shown = if status.is_empty() { "no formats" } else { status };
        return Err(format!("tidak bisa diputar via stream ({shown})"));
    }
    let pick = pick.unwrap();
    let duration = d
        .get("videoDetails")
        .and_then(|v| v.get("lengthSeconds"))
        .and_then(|l| {
            l.as_i64()
                .or_else(|| l.as_str().and_then(|s| s.parse().ok()))
        });
    Ok(json!({
        "url": pick.get("url").cloned().unwrap_or(Value::Null),
        "userAgent": def.ua,
        "mimeType": pick.get("mimeType").cloned().unwrap_or(Value::Null),
        "itag": pick.get("itag").cloned().unwrap_or(Value::Null),
        "bitrate": pick.get("bitrate").cloned().unwrap_or(Value::Null),
        "durationSeconds": duration,
        "client": def.name,
        "_contentLength": pick.get("contentLength").cloned().unwrap_or(Value::Null),
    }))
}

/// Probe URL terpilih: Range awal 1 KiB + Range ekor bila contentLength
/// diketahui, dijalankan paralel. Lolos bila keduanya 200/206.
///
/// WAJIB untuk semua client (v1.0.5, mengembalikan jaminan v1.0.2):
/// optimasi v1.0.3 menyerahkan URL client pertama tanpa visitorData dan
/// tanpa probe demi cepat; di VM URL itu lolos GET, tetapi di HP Ari
/// semua lagu gagal diputar. URL hanya boleh masuk cache / diserahkan
/// ke MediaPlayer sesudah terbukti benar-benar bisa di-GET.
fn probe_stream(stream: &Value) -> bool {
    let Some(url) = stream.get("url").and_then(|u| u.as_str()) else {
        return false;
    };
    let ua = stream
        .get("userAgent")
        .and_then(|u| u.as_str())
        .unwrap_or("");
    let len = stream.get("_contentLength").and_then(|l| {
        l.as_i64()
            .or_else(|| l.as_str().and_then(|s| s.parse().ok()))
    });
    let tail_range = match len {
        Some(len) if len > 2048 => Some(format!("bytes={}-", len - 1024)),
        _ => None,
    };
    let head_ok = |url: &str, ua: &str| {
        matches!(http::probe_range(url, ua, "bytes=0-1023"), Ok(200) | Ok(206))
    };
    match tail_range {
        None => head_ok(url, ua),
        Some(range) => std::thread::scope(|scope| {
            let head = scope.spawn(|| head_ok(url, ua));
            let tail = scope.spawn(|| {
                matches!(http::probe_range(url, ua, &range), Ok(200) | Ok(206))
            });
            head.join().unwrap_or(false) && tail.join().unwrap_or(false)
        }),
    }
}

// --- cache URL stream ---
// URL googlevideo berlaku ±6 jam (parameter expire= epoch detik).
// Cache per (videoId, hq) supaya putar ulang / prev / repeat / prefetch
// lagu berikutnya tidak resolve ulang. Entri kedaluwarsa dibuang saat
// dibaca; force=true selalu resolve baru dan menimpa cache.

type StreamCache = Mutex<std::collections::HashMap<(String, bool), (Value, Instant)>>;
static STREAM_CACHE: std::sync::LazyLock<StreamCache> =
    std::sync::LazyLock::new(|| Mutex::new(std::collections::HashMap::new()));

fn stream_cache_get(video_id: &str, hq: bool) -> Option<Value> {
    let mut guard = STREAM_CACHE.lock().ok()?;
    let key = (video_id.to_string(), hq);
    let fresh = guard
        .get(&key)
        .map(|(_, expiry)| *expiry > Instant::now())
        .unwrap_or(false);
    if fresh {
        guard.get(&key).map(|(v, _)| v.clone())
    } else {
        guard.remove(&key);
        None
    }
}

fn stream_cache_put(video_id: &str, hq: bool, result: &Value) {
    // Masa berlaku dari expire= di URL, dikurangi margin 5 menit;
    // tanpa expire anggap 30 menit. Batas atas 5 jam.
    let now_epoch = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let expire = result
        .get("url")
        .and_then(|u| u.as_str())
        .and_then(|u| {
            u.split(['?', '&'])
                .find_map(|kv| kv.strip_prefix("expire="))
                .and_then(|v| v.parse::<i64>().ok())
        });
    let ttl_secs = match expire {
        Some(e) => (e - now_epoch - 300).clamp(60, 5 * 3600),
        None => 30 * 60,
    };
    if let Ok(mut guard) = STREAM_CACHE.lock() {
        if guard.len() > 64 {
            guard.retain(|_, (_, expiry)| *expiry > Instant::now());
        }
        guard.insert(
            (video_id.to_string(), hq),
            (result.clone(), Instant::now() + Duration::from_secs(ttl_secs as u64)),
        );
    }
}

pub fn stream(payload: &Value) -> Result<Value, String> {
    let t_start = Instant::now();
    let video_id = req_str(payload, "videoId")?;
    if !is_id(video_id, 6, 20) {
        return Err("parameter tidak valid: videoId".into());
    }
    // Kualitas: hq=true = "Kualitas · Maks", selain itu YouTube Music.
    let hq = payload.get("hq").and_then(|v| v.as_bool()).unwrap_or(false)
        || payload.get("yt_hq").and_then(|v| v.as_bool()).unwrap_or(false)
        || payload.get("quality").and_then(|v| v.as_str()) == Some("max");
    // force=true: retry sesudah MediaPlayer error — bypass cache dan
    // probe penuh tiap client sebelum URL diserahkan ke player.
    let force = payload.get("force").and_then(|v| v.as_bool()).unwrap_or(false);
    if !force {
        if let Some(mut cached) = stream_cache_get(video_id, hq) {
            if let Value::Object(map) = &mut cached {
                map.insert("cached".into(), json!(true));
                map.insert(
                    "_timing".into(),
                    json!({ "resolveMs": t_start.elapsed().as_millis() as u64,
                            "probeMs": 0, "cached": true }),
                );
            }
            return Ok(cached);
        }
    }
    // Jalur yang terbukti bunyi di HP (v1.0.2): visitorData SELALU
    // dipakai dan URL SELALU di-probe sebelum diserahkan ke player.
    // Kecepatan dipertahankan lewat cache URL ter-probe, prefetch lagu
    // berikutnya, probe paralel, dan visitorData ter-cache 60 menit —
    // bukan dengan melewatkan visitorData/probe.
    //
    // force=true (retry sesudah MediaPlayer menolak URL): bypass cache
    // dan coba client LAIN dulu (VISIONOS 1.02, ANDROID_VR) sebelum
    // mengulang client pertama, supaya retry tidak menghasilkan URL
    // sejenis yang sama-sama ditolak player.
    let mut clients = stream_clients();
    if force && clients.len() > 1 {
        clients.rotate_left(1);
    }
    let mut guide_vd: Option<Option<String>> = None; // lazy
    let mut last_err = "tidak ada client yang berhasil".to_string();
    let mut probe_ms: u64 = 0;
    for def in clients.iter() {
        // Percobaan per client, urut dari yang paling terbukti:
        // - VISIONOS 1.04 (resep NewPipe): visitorData visitor_id dulu,
        //   lalu guide visitorData bila player/probe gagal.
        // - Client cadangan: guide visitorData.
        // Tanpa visitorData hanya sebagai usaha terakhir bila kedua
        // sumber visitorData gagal diambil — dan tetap wajib probe.
        let mut attempts: Vec<Option<String>> = Vec::new();
        if def.new_pipe {
            if let Some(v) = newpipe_visitor_data(def) {
                attempts.push(Some(v));
            }
            if guide_vd.is_none() {
                guide_vd = Some(guide_visitor_data());
            }
            if let Some(v) = guide_vd.clone().flatten() {
                if !attempts.iter().any(|a| a.as_deref() == Some(v.as_str())) {
                    attempts.push(Some(v));
                }
            }
        } else {
            if guide_vd.is_none() {
                guide_vd = Some(guide_visitor_data());
            }
            if let Some(v) = guide_vd.clone().flatten() {
                attempts.push(Some(v));
            }
        }
        if attempts.is_empty() {
            attempts.push(None);
        }
        for vd in attempts {
            match try_stream_client(video_id, def, vd.as_deref(), hq) {
                Ok(mut result) => {
                    let t_probe = Instant::now();
                    let probed_ok = probe_stream(&result);
                    probe_ms += t_probe.elapsed().as_millis() as u64;
                    if probed_ok {
                        if let Value::Object(map) = &mut result {
                            map.remove("_contentLength");
                            map.insert("cached".into(), json!(false));
                            map.insert(
                                "_timing".into(),
                                json!({ "resolveMs": t_start.elapsed().as_millis() as u64,
                                        "probeMs": probe_ms, "cached": false }),
                            );
                        }
                        // Hanya URL ter-probe yang masuk cache.
                        stream_cache_put(video_id, hq, &result);
                        return Ok(result);
                    }
                    last_err = format!(
                        "probe stream gagal untuk client {} (URL ditolak server)",
                        def.name
                    );
                }
                Err(e) => {
                    last_err = e;
                }
            }
        }
    }
    Err(format!("stream audio tidak tersedia: {last_err}"))
}

/// Buang URL stream dari cache (dipanggil UI saat MediaPlayer menolak
/// URL yang diserahkan): URL mati tidak boleh disajikan lagi dari
/// cache pada percobaan berikutnya.
pub fn stream_forget(payload: &Value) -> Result<Value, String> {
    let video_id = req_str(payload, "videoId")?;
    if let Ok(mut guard) = STREAM_CACHE.lock() {
        guard.remove(&(video_id.to_string(), false));
        guard.remove(&(video_id.to_string(), true));
    }
    Ok(json!({ "forgotten": true }))
}

// --- lirik ---

fn clean_title_lyrics(t: &str) -> String {
    // Porting ringkas cleanTitle server.js (tanpa regex): buang grup
    // kurung berisi kata kunci, sufiks " - official ...", rapikan spasi.
    let keywords = [
        "feat", "ft", "with", "prod", "official", "lyric", "lyrics", "audio",
        "video", "visualizer", "music video", "mv", "hd", "4k", "remaster",
        "live", "acoustic", "explicit", "clean", "hq", "8d", "1080p", "720p",
    ];
    let mut s = t.to_string();
    loop {
        let chars: Vec<char> = s.chars().collect();
        let mut removed = false;
        let mut i = 0;
        while i < chars.len() {
            let c = chars[i];
            if c == '(' || c == '[' {
                let close = if c == '(' { ')' } else { ']' };
                if let Some(end) = chars[i + 1..].iter().position(|&x| x == close) {
                    let inner: String = chars[i + 1..i + 1 + end].iter().collect();
                    let lower = inner.to_lowercase();
                    if keywords.iter().any(|kw| lower.contains(kw)) {
                        s = chars[..i]
                            .iter()
                            .chain(chars[i + 1 + end + 1..].iter())
                            .collect();
                        removed = true;
                        break;
                    }
                }
            }
            i += 1;
        }
        if !removed {
            break;
        }
    }
    let lower = s.to_lowercase();
    for kw in ["official", "lyric", "lyrics", "audio", "video", "visualizer", "topic"] {
        if let Some(pos) = lower.find(&format!("- {kw}")) {
            s.truncate(pos);
            break;
        }
    }
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn primary_artist(a: &str) -> String {
    let lower = a.to_lowercase();
    let mut cut = a.len();
    for sep in [",", "&", "•", "·"] {
        if let Some(pos) = a.find(sep) {
            cut = cut.min(pos);
        }
    }
    for sep in [" feat", " ft", " with ", " x ", " vs"] {
        if let Some(pos) = lower.find(sep) {
            cut = cut.min(pos);
        }
    }
    let first = a[..cut].trim();
    let first = first
        .strip_suffix("- Topic")
        .or_else(|| first.strip_suffix("- topic"))
        .unwrap_or(first);
    first.trim().to_string()
}

fn norm(s: &str) -> String {
    // Tanpa NFKD (tidak ada crate unicode-normalization): lowercase +
    // sisakan alfanumerik & aksara CJK/kana/hangul seperti server.js.
    let mut out = String::new();
    for c in s.to_lowercase().chars() {
        let keep = c.is_ascii_alphanumeric()
            || ('\u{4e00}'..='\u{9fff}').contains(&c)
            || ('\u{3040}'..='\u{30ff}').contains(&c)
            || ('\u{ac00}'..='\u{d7af}').contains(&c);
        if keep {
            out.push(c);
        } else if !out.ends_with(' ') && !out.is_empty() {
            out.push(' ');
        }
    }
    out.trim().to_string()
}

fn sim_score(a: &str, b: &str) -> f64 {
    let (a, b) = (norm(a), norm(b));
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    if a == b {
        return 1.0;
    }
    if a.contains(&b) || b.contains(&a) {
        return 0.85;
    }
    let aw: Vec<&str> = a.split(' ').collect();
    let bw: Vec<&str> = b.split(' ').collect();
    let hit = aw.iter().filter(|w| bw.contains(w)).count();
    hit as f64 / aw.len().max(bw.len()) as f64
}

fn lrclib_get(title: &str, artist: &str, duration: f64) -> Option<Value> {
    let mut url = format!(
        "https://lrclib.net/api/get?track_name={}&artist_name={}",
        http::enc(title),
        http::enc(artist)
    );
    if duration > 0.0 {
        url.push_str(&format!("&duration={}", duration.round() as i64));
    }
    let resp = http::get(&url, &[("User-Agent", "AzusaMusic/1.0")], 4).ok()?;
    if !resp.ok() {
        return None;
    }
    let j = resp.json().ok()?;
    if j.get("instrumental").and_then(|v| v.as_bool()) == Some(true) {
        return None;
    }
    let has = ["syncedLyrics", "plainLyrics"]
        .iter()
        .any(|k| j.get(k).and_then(|v| v.as_str()).is_some_and(|s| !s.is_empty()));
    if has {
        Some(j)
    } else {
        None
    }
}

fn lrclib_search(query: &str) -> Vec<Value> {
    let resp = http::get(
        &format!("https://lrclib.net/api/search?{query}"),
        &[("User-Agent", "AzusaMusic/1.0")],
        4,
    );
    match resp {
        Ok(r) if r.ok() => r
            .json()
            .ok()
            .and_then(|j| j.as_array().cloned())
            .unwrap_or_default(),
        _ => Vec::new(),
    }
}

fn pick_best_lyrics(cands: &[Value], title: &str, artist: &str, duration: f64) -> Option<Value> {
    let mut best: Option<Value> = None;
    let mut best_score = 0.0f64;
    for c in cands {
        if c.get("instrumental").and_then(|v| v.as_bool()) == Some(true) {
            continue;
        }
        let synced = c.get("syncedLyrics").and_then(|v| v.as_str());
        let plain = c.get("plainLyrics").and_then(|v| v.as_str());
        if synced.is_none() && plain.is_none() {
            continue;
        }
        let track = c
            .get("trackName")
            .or_else(|| c.get("name"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let t_score = sim_score(track, title);
        let mut score = t_score * 2.0
            + sim_score(
                c.get("artistName").and_then(|v| v.as_str()).unwrap_or(""),
                artist,
            );
        if duration > 0.0 {
            if let Some(d) = c.get("duration").and_then(|v| v.as_f64()) {
                let diff = (d - duration).abs();
                if diff <= 2.0 {
                    score += 1.2;
                } else if diff <= 5.0 {
                    score += 0.6;
                } else if diff > 20.0 {
                    score -= 1.0;
                }
            }
        }
        if synced.is_some() {
            score += 0.8;
        }
        if score > best_score {
            best_score = score;
            best = Some(c.clone());
        }
    }
    let best = best?;
    if best_score >= 1.4 {
        return Some(best);
    }
    let track = best
        .get("trackName")
        .or_else(|| best.get("name"))
        .and_then(|v| v.as_str())
        .unwrap_or("");
    if sim_score(track, title) >= 0.85 && best_score >= 0.95 {
        return Some(best);
    }
    None
}

fn extract_ytm_lyrics(d: &Value) -> Option<String> {
    let mut shelves = Vec::new();
    find_all(d, "musicDescriptionShelfRenderer", &mut shelves);
    for shelf in shelves {
        let lyr = text(shelf.get("description"));
        if lyr.chars().count() > 20 {
            return Some(lyr);
        }
    }
    let mut blocks = Vec::new();
    find_all(d, "formattedDescription", &mut blocks);
    for block in blocks {
        let lyr = text(Some(block));
        if lyr.chars().count() > 40 && lyr.split('\n').count() > 4 {
            return Some(lyr);
        }
    }
    None
}

pub fn lyrics(payload: &Value) -> Result<Value, String> {
    let title = opt_str(payload, "title").unwrap_or("");
    let artist = opt_str(payload, "artist").unwrap_or("");
    let browse_id = opt_str(payload, "browseId");
    if let Some(b) = browse_id {
        if !is_id(b, 2, 128) {
            return Err("parameter tidak valid: browseId".into());
        }
    }
    let duration = payload
        .get("duration")
        .and_then(|v| {
            v.as_f64()
                .or_else(|| v.as_str().and_then(|s| s.parse().ok()))
        })
        .unwrap_or(0.0);

    let ct = clean_title_lyrics(title);
    let pa = primary_artist(artist);
    let mut t_use = if ct.is_empty() { title.to_string() } else { ct };
    let mut a_use = if pa.is_empty() { artist.to_string() } else { pa.clone() };
    // "Artis - Judul" di judul: pisahkan bila cocok.
    if let Some(pos) = t_use.find(" - ") {
        let (left, right) = (&t_use[..pos], &t_use[pos + 3..]);
        if (2..=48).contains(&left.chars().count())
            && (a_use.is_empty() || sim_score(left, &a_use) >= 0.45)
        {
            if a_use.is_empty() {
                a_use = left.to_string();
            }
            t_use = right.to_string();
        }
    }

    let mut synced: Option<String> = None;
    let mut plain: Option<String> = None;
    let mut source: Option<String> = None;

    // 1) LRCLIB exact
    for hit in [
        lrclib_get(&t_use, &a_use, duration),
        lrclib_get(&t_use, &a_use, 0.0),
    ]
    .into_iter()
    .flatten()
    {
        if synced.is_none() {
            synced = hit
                .get("syncedLyrics")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string());
        }
        if plain.is_none() {
            plain = hit
                .get("plainLyrics")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string());
        }
        if synced.is_some() {
            source = Some("LRCLIB".into());
            break;
        }
    }
    if synced.is_none() && plain.is_some() {
        source = Some("LRCLIB".into());
    }

    // 2) LRCLIB search (fuzzy)
    if synced.is_none() && !t_use.is_empty() {
        let mut cands = lrclib_search(&format!(
            "track_name={}&artist_name={}",
            http::enc(&t_use),
            http::enc(&a_use)
        ));
        cands.extend(lrclib_search(&format!(
            "q={}",
            http::enc(&format!("{t_use} {a_use}").trim().to_string())
        )));
        cands.extend(lrclib_search(&format!(
            "track_name={}",
            http::enc(&t_use)
        )));
        if let Some(best) = pick_best_lyrics(&cands, &t_use, &a_use, duration) {
            if let Some(s) = best
                .get("syncedLyrics")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
            {
                synced = Some(s.to_string());
                source = Some("LRCLIB".into());
            }
            if plain.is_none() {
                plain = best
                    .get("plainLyrics")
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.is_empty())
                    .map(|s| s.to_string());
                if plain.is_some() && source.is_none() {
                    source = Some("LRCLIB".into());
                }
            }
        }
    }

    // 3) Fallback lirik bawaan YouTube Music (plain)
    if synced.is_none() && plain.is_none() {
        if let Some(b) = browse_id {
            if let Ok(d) = yt("browse", json!({ "browseId": b }), 5) {
                if let Some(lyr) = extract_ytm_lyrics(&d) {
                    plain = Some(lyr);
                    source = Some("YouTube Music".into());
                }
            }
        }
    }

    Ok(json!({ "synced": synced, "plain": plain, "source": source }))
}

// --- resolve link ---

pub fn pct_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'%' if i + 2 < bytes.len() => {
                let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).unwrap_or("");
                if let Ok(v) = u8::from_str_radix(hex, 16) {
                    out.push(v);
                    i += 3;
                } else {
                    out.push(bytes[i]);
                    i += 1;
                }
            }
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Pecah URL jadi (host, path segments, query pairs). Tanpa crate url.
pub fn split_url(raw: &str) -> Option<(String, Vec<String>, Vec<(String, String)>)> {
    let with_scheme = if raw.contains("://") {
        raw.to_string()
    } else {
        format!("https://{raw}")
    };
    let after = with_scheme.split("://").nth(1)?;
    let (authority_path, query) = match after.split_once('?') {
        Some((a, q)) => (a, q.split('#').next().unwrap_or("")),
        None => (after.split('#').next().unwrap_or(""), ""),
    };
    let (authority, path) = match authority_path.split_once('/') {
        Some((a, p)) => (a, p),
        None => (authority_path, ""),
    };
    // buang userinfo & port
    let host = authority
        .rsplit('@')
        .next()
        .unwrap_or(authority)
        .split(':')
        .next()
        .unwrap_or("")
        .to_lowercase();
    if host.is_empty() {
        return None;
    }
    let segments: Vec<String> = path
        .split('/')
        .filter(|s| !s.is_empty())
        .map(pct_decode)
        .collect();
    let pairs: Vec<(String, String)> = query
        .split('&')
        .filter(|p| !p.is_empty())
        .map(|p| match p.split_once('=') {
            Some((k, v)) => (pct_decode(k), pct_decode(v)),
            None => (pct_decode(p), String::new()),
        })
        .collect();
    Some((host, segments, pairs))
}

pub fn resolve(payload: &Value) -> Result<Value, String> {
    let raw = req_str(payload, "url")?;
    let (host, segments, pairs) =
        split_url(raw).ok_or_else(|| "URL tidak valid".to_string())?;
    let param = |name: &str| {
        pairs
            .iter()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.clone())
            .filter(|v| !v.is_empty())
    };

    // Spotify: open.spotify.com[/intl-xx]/(playlist|album|track)/<id>
    if host == "open.spotify.com" {
        let segs: Vec<&String> = segments
            .iter()
            .filter(|s| !s.starts_with("intl-"))
            .collect();
        if segs.len() >= 2 && ["playlist", "album", "track"].contains(&segs[0].as_str()) {
            let id = segs[1];
            if id.len() == 22 && id.chars().all(|c| c.is_ascii_alphanumeric()) {
                return Ok(json!({ "kind": "spotify", "type": segs[0], "id": id }));
            }
            return Err("id Spotify di link tidak valid".into());
        }
        return Err(
            "link tidak dikenali. Tempel link playlist/album/lagu YouTube Music atau Spotify."
                .into(),
        );
    }

    const HOSTS: &[&str] = &[
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
    ];
    if !HOSTS.contains(&host.as_str()) {
        return Err(
            "link tidak dikenali. Tempel link playlist/album/lagu YouTube Music atau Spotify."
                .into(),
        );
    }
    let list = param("list");
    let v = param("v");
    if let Some(list) = &list {
        if v.is_none() {
            if !is_id(list, 2, 128) {
                return Err("id playlist di link tidak valid".into());
            }
            return Ok(json!({ "kind": "playlist", "id": list, "browseId": list }));
        }
    }
    if let Some(v) = &v {
        if !is_id(v, 6, 20) {
            return Err("id video di link tidak valid".into());
        }
        if let Some(list) = &list {
            if !is_id(list, 2, 128) {
                return Err("id playlist di link tidak valid".into());
            }
        }
        return Ok(json!({ "kind": "song", "videoId": v, "playlistId": list }));
    }
    // youtu.be/<videoId> dan /shorts/<videoId> (tambahan dari server.js
    // yang tidak menangani keduanya)
    if host == "youtu.be" {
        if let Some(id) = segments.first() {
            if is_id(id, 6, 20) {
                return Ok(json!({ "kind": "song", "videoId": id, "playlistId": list }));
            }
        }
    }
    if segments.first().map(|s| s.as_str()) == Some("shorts") {
        if let Some(id) = segments.get(1) {
            if is_id(id, 6, 20) {
                return Ok(json!({ "kind": "song", "videoId": id, "playlistId": list }));
            }
        }
    }
    // /playlist?list= sudah di atas; /channel/<id>, /browse/<id>
    if segments.len() >= 2 {
        match segments[0].as_str() {
            "channel" => {
                if !is_id(&segments[1], 2, 128) {
                    return Err("id channel di link tidak valid".into());
                }
                return Ok(json!({ "kind": "artist", "id": segments[1], "browseId": segments[1] }));
            }
            "browse" => {
                if !is_id(&segments[1], 2, 128) {
                    return Err("id browse di link tidak valid".into());
                }
                let kind = if segments[1].starts_with("MPRE") {
                    "album"
                } else {
                    "playlist"
                };
                return Ok(json!({ "kind": kind, "id": segments[1], "browseId": segments[1] }));
            }
            _ => {}
        }
    }
    Err("link tidak dikenali. Tempel link playlist/album/lagu YouTube Music atau Spotify.".into())
}

// --- impor Spotify publik ---

pub fn import_spotify(payload: &Value) -> Result<Value, String> {
    let ty = req_str(payload, "type")?;
    if ty != "playlist" && ty != "album" {
        return Err("parameter tidak valid: type".into());
    }
    let id = req_str(payload, "id")?;
    if id.len() != 22 || !id.chars().all(|c| c.is_ascii_alphanumeric()) {
        return Err("parameter tidak valid: id".into());
    }
    let resp = http::get(
        &format!("https://open.spotify.com/embed/{ty}/{id}"),
        &[
            ("User-Agent", WEB_UA),
            ("Accept-Language", "id-ID,id;q=0.9,en;q=0.8"),
        ],
        YT_TIMEOUT,
    )?;
    if resp.status == 404 {
        return Err("playlist Spotify tidak ditemukan (mungkin privat)".into());
    }
    if !resp.ok() {
        return Err(format!(
            "permintaan embed Spotify gagal ({})",
            resp.status
        ));
    }
    let marker = "<script id=\"__NEXT_DATA__\" type=\"application/json\">";
    let start = resp
        .body
        .find(marker)
        .map(|p| p + marker.len())
        .ok_or_else(|| "embed Spotify mengembalikan halaman tak terduga".to_string())?;
    let end = resp.body[start..]
        .find("</script>")
        .map(|p| p + start)
        .ok_or_else(|| "embed Spotify mengembalikan halaman tak terduga".to_string())?;
    let data: Value = serde_json::from_str(&resp.body[start..end])
        .map_err(|_| "embed Spotify mengembalikan data tidak valid".to_string())?;
    let entity = data
        .get("props")
        .and_then(|p| p.get("pageProps"))
        .and_then(|p| p.get("state"))
        .and_then(|s| s.get("data"))
        .and_then(|d| d.get("entity"))
        .ok_or_else(|| "playlist Spotify tidak ditemukan (mungkin privat)".to_string())?;
    let track_list = entity
        .get("trackList")
        .and_then(|t| t.as_array())
        .ok_or_else(|| "playlist Spotify tidak ditemukan (mungkin privat)".to_string())?;
    let tracks: Vec<Value> = track_list
        .iter()
        .filter(|t| {
            t.get("title")
                .and_then(|v| v.as_str())
                .is_some_and(|s| !s.is_empty())
        })
        .take(100)
        .map(|t| {
            json!({
                "title": t.get("title").and_then(|v| v.as_str()).unwrap_or("")
                    .chars().take(300).collect::<String>(),
                "artist": t.get("subtitle").and_then(|v| v.as_str()).unwrap_or("")
                    .replace('\u{00a0}', " ")
                    .chars().take(300).collect::<String>(),
            })
        })
        .collect();
    if tracks.is_empty() {
        return Err("playlist Spotify tidak ditemukan (mungkin privat)".into());
    }
    let title = entity
        .get("name")
        .or_else(|| entity.get("title"))
        .and_then(|v| v.as_str())
        .unwrap_or("Imported playlist")
        .chars()
        .take(200)
        .collect::<String>();
    Ok(json!({ "title": title, "type": ty, "tracks": tracks }))
}

// --- unduhan MP3 via loader.to ---

const DL_UA: &str = WEB_UA;

pub fn download_start(payload: &Value) -> Result<Value, String> {
    let video_id = req_str(payload, "videoId")?;
    if !is_id(video_id, 6, 20) {
        return Err("parameter tidak valid: videoId".into());
    }
    // Tanpa API key loader.to (web menyimpannya di env server; di aplikasi
    // tidak ada tempat aman menyimpannya) — endpoint keyless dicoba apa
    // adanya, penolakan diteruskan sebagai error jujur.
    let target = http::enc(&format!("https://www.youtube.com/watch?v={video_id}"));
    let resp = http::get(
        &format!("https://loader.to/ajax/download.php?format=mp3&url={target}"),
        &[("User-Agent", DL_UA), ("Referer", "https://loader.to/")],
        15,
    )?;
    if !resp.ok() {
        return Err(format!("converter merespons {}", resp.status));
    }
    let d = resp.json().map_err(|_| {
        "converter mengembalikan respons non-JSON (mungkin diblokir)".to_string()
    })?;
    let success = d.get("success").and_then(|v| v.as_bool()).unwrap_or(false);
    let progress_url = d.get("progress_url").and_then(|v| v.as_str());
    if !success || d.get("id").is_none() || progress_url.is_none() {
        let reason = d
            .get("text")
            .or_else(|| d.get("message"))
            .or_else(|| d.get("error"))
            .and_then(|v| v.as_str())
            .unwrap_or("converter menolak lagu ini");
        return Err(reason.chars().take(300).collect());
    }
    Ok(json!({
        "jobId": d.get("id").cloned().unwrap_or(Value::Null),
        "progressUrl": progress_url.unwrap(),
        "title": d.get("title").cloned().unwrap_or(Value::Null),
    }))
}

pub fn download_progress(payload: &Value) -> Result<Value, String> {
    let purl = req_str(payload, "progressUrl")?;
    if purl.len() > 2048 {
        return Err("progress url tidak valid".into());
    }
    let (host, _, _) = split_url(purl).ok_or_else(|| "progress url tidak valid".to_string())?;
    const PROGRESS_HOSTS: &[&str] = &[
        "loader.to",
        "savenow.to",
        "affadaffa.com",
        "oceansaver.in",
    ];
    let https = purl.starts_with("https://");
    let no_userinfo = !purl
        .split("://")
        .nth(1)
        .and_then(|rest| rest.split('/').next())
        .is_some_and(|authority| authority.contains('@'));
    let host_ok = PROGRESS_HOSTS
        .iter()
        .any(|h| host == *h || host.ends_with(&format!(".{h}")));
    if !https || !no_userinfo || !host_ok {
        return Err("progress url tidak valid".into());
    }
    let resp = http::get(purl, &[("User-Agent", DL_UA)], 15)?;
    if !resp.ok() {
        return Err(format!(
            "permintaan progress converter gagal ({})",
            resp.status
        ));
    }
    let d = resp
        .json()
        .map_err(|_| "converter mengembalikan progress non-JSON".to_string())?;
    let progress = d
        .get("progress")
        .and_then(|v| v.as_f64())
        .unwrap_or(0.0)
        .clamp(0.0, 1000.0);
    let url = d
        .get("download_url")
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
        .map(|s| s.to_string());
    let success = d.get("success");
    let done = (success.and_then(|v| v.as_i64()) == Some(1)
        || success.and_then(|v| v.as_bool()) == Some(true))
        && url.is_some();
    let failed = !done
        && (progress >= 1000.0
            || success.and_then(|v| v.as_bool()) == Some(false)
            || d.get("error").is_some_and(|v| !v.is_null())
            || d.get("status").and_then(|v| v.as_str()) == Some("error"));
    let text = d
        .get("text")
        .or_else(|| d.get("message"))
        .or_else(|| d.get("error"))
        .and_then(|v| v.as_str())
        .unwrap_or("");
    Ok(json!({
        "progress": progress,
        "done": done,
        "failed": failed,
        "url": url,
        "text": text,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pick_audio_format_prefers_itag140_and_skips_cipher() {
        let formats = vec![
            json!({"itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "url": "https://x/251"}),
            json!({"itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 131000, "signatureCipher": "s=abc"}),
            json!({"itag": 139, "mimeType": "audio/mp4", "bitrate": 48000, "url": "https://x/139"}),
            json!({"itag": 18, "mimeType": "video/mp4", "bitrate": 500000, "url": "https://x/18"}),
        ];
        // itag 140 hanya cipher -> dilewati, audio/mp4 tertinggi menang
        assert_eq!(pick_audio_format(&formats, false).unwrap()["itag"], 139);

        let formats2 = vec![
            json!({"itag": 251, "mimeType": "audio/webm", "bitrate": 160000, "url": "https://x/251"}),
            json!({"itag": 140, "mimeType": "audio/mp4", "bitrate": 131000, "url": "https://x/140"}),
        ];
        assert_eq!(pick_audio_format(&formats2, false).unwrap()["itag"], 140);

        let formats3 = vec![
            json!({"itag": 249, "mimeType": "audio/webm", "bitrate": 50000, "url": "https://x/249"}),
            json!({"itag": 251, "mimeType": "audio/webm", "bitrate": 160000, "url": "https://x/251"}),
        ];
        assert_eq!(pick_audio_format(&formats3, false).unwrap()["itag"], 251);
        assert!(pick_audio_format(&[], false).is_none());

        // Mode Maks: audio/mp4 bitrate tertinggi menang atas itag 140,
        // webm/opus bitrate lebih tinggi tetap dilewati (MediaPlayer).
        let formats_hq = vec![
            json!({"itag": 251, "mimeType": "audio/webm", "bitrate": 160000, "url": "https://x/251"}),
            json!({"itag": 140, "mimeType": "audio/mp4", "bitrate": 131000, "url": "https://x/140"}),
            json!({"itag": 141, "mimeType": "audio/mp4", "bitrate": 256000, "url": "https://x/141"}),
        ];
        assert_eq!(pick_audio_format(&formats_hq, true).unwrap()["itag"], 141);
        assert_eq!(pick_audio_format(&formats_hq, false).unwrap()["itag"], 140);
        // Tanpa mp4 sama sekali, Maks jatuh ke audio bitrate tertinggi.
        assert_eq!(pick_audio_format(&formats3, true).unwrap()["itag"], 251);
    }

    #[test]
    fn stream_cache_forget_removes_dead_url() {
        let vid = "abc123XYZ09";
        stream_cache_put(vid, false, &json!({"url": "https://x/v?expire=9999999999"}));
        assert!(stream_cache_get(vid, false).is_some());
        let r = stream_forget(&json!({"videoId": vid})).unwrap();
        assert_eq!(r["forgotten"], true);
        assert!(stream_cache_get(vid, false).is_none());
    }

    #[test]
    fn resolve_urls() {
        let r = resolve(&json!({"url": "https://music.youtube.com/watch?v=abc123XYZ09&list=RDAMVMabc123XYZ09"})).unwrap();
        assert_eq!(r["kind"], "song");
        assert_eq!(r["videoId"], "abc123XYZ09");
        assert_eq!(r["playlistId"], "RDAMVMabc123XYZ09");

        let r = resolve(&json!({"url": "https://music.youtube.com/playlist?list=PL1234567890"})).unwrap();
        assert_eq!(r["kind"], "playlist");
        assert_eq!(r["id"], "PL1234567890");
        assert_eq!(r["browseId"], "PL1234567890");

        let r = resolve(&json!({"url": "https://music.youtube.com/browse/MPREb_abc123"})).unwrap();
        assert_eq!(r["kind"], "album");

        let r = resolve(&json!({"url": "https://music.youtube.com/channel/UCabc123"})).unwrap();
        assert_eq!(r["kind"], "artist");
        assert_eq!(r["browseId"], "UCabc123");

        let r = resolve(&json!({"url": "https://youtu.be/abc123XYZ09"})).unwrap();
        assert_eq!(r["kind"], "song");

        let r = resolve(&json!({"url": "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"})).unwrap();
        assert_eq!(r["kind"], "spotify");
        assert_eq!(r["type"], "playlist");
        assert_eq!(r["id"], "37i9dQZF1DXcBWIGoYBM5M");

        assert!(resolve(&json!({"url": "https://example.com/watch?v=abc123XYZ09"})).is_err());
    }
}
