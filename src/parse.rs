//! Parser respons InnerTube -> bentuk item/section/header yang sama
//! persis dengan web (server.js: text/thumbs/runsInfo/endpointInfo/
//! parseTwoRow/parseListItem/parseSections + continuation helpers).

use serde_json::{json, Map, Value};

/// findAll server.js: kumpulkan semua nilai dengan kunci `key`, urutan
/// penelusuran depth-first mengikuti urutan kunci objek. serde_json
/// mempertahankan urutan sisipan (preserve_order) seperti JS.
pub fn find_all<'a>(obj: &'a Value, key: &str, out: &mut Vec<&'a Value>) {
    match obj {
        Value::Array(arr) => {
            for v in arr {
                find_all(v, key, out);
            }
        }
        Value::Object(map) => {
            for (k, v) in map {
                if k == key {
                    out.push(v);
                }
                find_all(v, key, out);
            }
        }
        _ => {}
    }
}

pub fn find_first<'a>(obj: &'a Value, key: &str) -> Option<&'a Value> {
    let mut out = Vec::new();
    find_all(obj, key, &mut out);
    out.into_iter().next()
}

/// text(o): runs digabung, atau simpleText.
pub fn text(o: Option<&Value>) -> String {
    let Some(o) = o else { return String::new() };
    if let Some(runs) = o.get("runs").and_then(|r| r.as_array()) {
        return runs
            .iter()
            .map(|r| r.get("text").and_then(|t| t.as_str()).unwrap_or(""))
            .collect();
    }
    o.get("simpleText")
        .and_then(|t| t.as_str())
        .unwrap_or("")
        .to_string()
}

pub fn normalize_duration(s: &str) -> String {
    let t = s.trim();
    // /^\d{1,2}(\.\d{2}){1,2}$/ -> titik jadi titik dua
    let parts: Vec<&str> = t.split('.').collect();
    let valid = (2..=3).contains(&parts.len())
        && !parts[0].is_empty()
        && parts[0].len() <= 2
        && parts[0].chars().all(|c| c.is_ascii_digit())
        && parts[1..]
            .iter()
            .all(|p| p.len() == 2 && p.chars().all(|c| c.is_ascii_digit()));
    if valid {
        parts.join(":")
    } else {
        t.to_string()
    }
}

/// displayTitle server.js: buang sufiks "(Official Video)" dsb.
/// Regex JS diporting manual (tanpa crate regex).
pub fn display_title(t: &str) -> String {
    let raw = t.trim();
    if raw.is_empty() {
        return String::new();
    }
    let mut s = raw.to_string();
    // Dua pola kurung berisi official/hd/4k/music/lyric/audio/video/...
    s = strip_bracketed(&s, true);
    s = strip_bracketed(&s, false);
    // Pola kurung berisi hanya 4k/hd/hq/8d/1080p/720p
    s = strip_bracketed_quality(&s);
    // /\s*-\s*(official|lyric(s)?|audio|video|visualizer|topic).*$/i
    if let Some(idx) = find_dash_suffix(&s) {
        s.truncate(idx);
    }
    let cleaned = collapse_spaces(&s);
    let cleaned = cleaned.trim().to_string();
    if cleaned.is_empty() {
        raw.to_string()
    } else {
        cleaned
    }
}

fn collapse_spaces(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut prev_space = false;
    for c in s.chars() {
        if c == ' ' || c == '\t' {
            if !prev_space {
                out.push(' ');
            }
            prev_space = true;
        } else {
            out.push(c);
            prev_space = false;
        }
    }
    out
}

/// Cari grup kurung "(...)" atau "[...]" yang isinya diawali rangkaian
/// kata kunci pola server.js, lalu hapus grup itu beserta spasi di
/// depannya. `require_official=true` untuk pola pertama.
fn strip_bracketed(s: &str, require_official: bool) -> String {
    let mut result = s.to_string();
    loop {
        let bytes: Vec<char> = result.chars().collect();
        let mut removed = false;
        let mut i = 0;
        while i < bytes.len() {
            let c = bytes[i];
            if c == '(' || c == '[' {
                let close = if c == '(' { ')' } else { ']' };
                if let Some(end) = bytes[i + 1..].iter().position(|&x| x == close) {
                    let inner: String = bytes[i + 1..i + 1 + end].iter().collect();
                    if bracket_inner_matches(&inner, require_official) {
                        // hapus spasi sebelum kurung juga (\s* di regex)
                        let mut start = i;
                        while start > 0 && (bytes[start - 1] == ' ' || bytes[start - 1] == '\t') {
                            start -= 1;
                        }
                        result = bytes[..start]
                            .iter()
                            .chain(bytes[i + 1 + end + 1..].iter())
                            .collect();
                        removed = true;
                        break;
                    }
                }
            }
            i += 1;
        }
        if !removed {
            return result;
        }
    }
}

/// Isi kurung cocok pola:
/// \s*(official\s*)?(hd\s*)?(4k\s*)?(music\s*)?(lyrics?\s*)?(audio|video|visualizer|mv)[^)\]]*
/// (urutan hd/4k tertukar di pola pertama server.js; terima dua-duanya).
fn bracket_inner_matches(inner: &str, require_official: bool) -> bool {
    let lower = inner.to_lowercase();
    let mut rest = lower.trim_start();
    let mut saw_official = false;
    if let Some(r) = strip_word(rest, "official") {
        saw_official = true;
        rest = r;
    }
    if require_official && !saw_official {
        return false;
    }
    for kw in ["hd", "4k"] {
        if let Some(r) = strip_word(rest, kw) {
            rest = r;
        }
    }
    // pola pertama: official (hd)? (4k)? ; pola kedua: (official)? (hd)? (music)?
    // terima hd/4k sekali lagi agar kedua urutan lolos
    for kw in ["4k", "hd"] {
        if let Some(r) = strip_word(rest, kw) {
            rest = r;
        }
    }
    if let Some(r) = strip_word(rest, "music") {
        rest = r;
    }
    if let Some(r) = strip_word(rest, "lyrics").or_else(|| strip_word(rest, "lyric")) {
        rest = r;
    }
    ["audio", "video", "visualizer", "mv"]
        .iter()
        .any(|kw| strip_word(rest, kw).is_some())
}

/// strip_word: `rest` diawali `word` lalu spasi opsional; kembalikan sisa
/// setelah kata + spasi. Kata harus utuh (karakter berikutnya bukan
/// alfanumerik) supaya "mv" tidak cocok di "mvp" dsb — regex JS tidak
/// seketat ini, tapi untuk judul lagu perbedaan ini tidak teramati dan
/// lebih aman.
fn strip_word<'a>(rest: &'a str, word: &str) -> Option<&'a str> {
    let after = rest.strip_prefix(word)?;
    if after.chars().next().is_some_and(|c| c.is_alphanumeric()) {
        return None;
    }
    Some(after.trim_start())
}

fn strip_bracketed_quality(s: &str) -> String {
    let mut result = s.to_string();
    loop {
        let bytes: Vec<char> = result.chars().collect();
        let mut removed = false;
        let mut i = 0;
        while i < bytes.len() {
            let c = bytes[i];
            if c == '(' || c == '[' {
                let close = if c == '(' { ')' } else { ']' };
                if let Some(end) = bytes[i + 1..].iter().position(|&x| x == close) {
                    let inner: String = bytes[i + 1..i + 1 + end].iter().collect();
                    let t = inner.trim().to_lowercase();
                    let t = t.strip_prefix("official").map(|r| r.trim()).unwrap_or(&t);
                    if ["4k", "hd", "hq", "8d", "8d audio", "1080p", "720p"].contains(&t) {
                        let mut start = i;
                        while start > 0 && (bytes[start - 1] == ' ' || bytes[start - 1] == '\t') {
                            start -= 1;
                        }
                        result = bytes[..start]
                            .iter()
                            .chain(bytes[i + 1 + end + 1..].iter())
                            .collect();
                        removed = true;
                        break;
                    }
                }
            }
            i += 1;
        }
        if !removed {
            return result;
        }
    }
}

fn find_dash_suffix(s: &str) -> Option<usize> {
    let lower = s.to_lowercase();
    for kw in ["official", "lyrics", "lyric", "audio", "video", "visualizer", "topic"] {
        let mut from = 0;
        while let Some(pos) = lower[from..].find(kw) {
            let idx = from + pos;
            // pola: \s*-\s*<kw>  (kw tepat setelah "- ")
            let before = &lower[..idx];
            let trimmed = before.trim_end();
            if trimmed.ends_with('-') {
                let dash = trimmed.len() - 1;
                let mut start = dash;
                while start > 0 && lower.as_bytes()[start - 1] == b' ' {
                    start -= 1;
                }
                return Some(start);
            }
            from = idx + kw.len();
        }
    }
    None
}

/// runsInfo: artis/album dengan browseId dari runs.
pub fn runs_info(o: Option<&Value>) -> Vec<Value> {
    let mut out = Vec::new();
    let Some(runs) = o.and_then(|v| v.get("runs")).and_then(|r| r.as_array()) else {
        return out;
    };
    for r in runs {
        if let Some(be) = r
            .get("navigationEndpoint")
            .and_then(|n| n.get("browseEndpoint"))
        {
            if let Some(id) = be.get("browseId").and_then(|v| v.as_str()) {
                out.push(json!({
                    "name": r.get("text").and_then(|t| t.as_str()).unwrap_or(""),
                    "browseId": id,
                }));
            }
        }
    }
    out
}

fn upscale(url: &str) -> String {
    if url.contains("googleusercontent.com") {
        if let Some(pos) = url.find("=w") {
            let tail = &url[pos..];
            // /=w\d+-h\d+.*$/ -> =w544-h544-l90-rj
            let rest = &tail[2..];
            let digits: usize = rest.chars().take_while(|c| c.is_ascii_digit()).count();
            if digits > 0 && rest[digits..].starts_with("-h") {
                let after_h = &rest[digits + 2..];
                if after_h.chars().next().is_some_and(|c| c.is_ascii_digit()) {
                    return format!("{}=w544-h544-l90-rj", &url[..pos]);
                }
            }
        }
    }
    url.to_string()
}

/// thumbs(o): thumbnail terlebar dari semua "thumbnails" di dalam o.
pub fn thumbs(o: Option<&Value>) -> Option<String> {
    let o = o?;
    let mut lists = Vec::new();
    find_all(o, "thumbnails", &mut lists);
    let mut best: Option<&Value> = None;
    let mut best_w: i64 = -1;
    for list in lists {
        if let Some(arr) = list.as_array() {
            for t in arr {
                if t.get("url").and_then(|u| u.as_str()).is_none() {
                    continue;
                }
                let w = t.get("width").and_then(|w| w.as_i64()).unwrap_or(0);
                // reduce server.js: (b.width||0) >= (a.width||0) ? b : a
                if w >= best_w {
                    best_w = w;
                    best = Some(t);
                }
            }
        }
    }
    best.and_then(|t| t.get("url")).and_then(|u| u.as_str()).map(upscale)
}

/// endpointInfo(nav) -> map field yang di-spread ke item.
pub fn endpoint_info(nav: Option<&Value>) -> Map<String, Value> {
    let mut out = Map::new();
    let Some(nav) = nav else { return out };
    if let Some(we) = nav.get("watchEndpoint") {
        out.insert(
            "videoId".into(),
            we.get("videoId").cloned().unwrap_or(Value::Null),
        );
        out.insert(
            "playlistId".into(),
            we.get("playlistId").cloned().unwrap_or(Value::Null),
        );
        return out;
    }
    if let Some(wpe) = nav.get("watchPlaylistEndpoint") {
        out.insert(
            "playlistId".into(),
            wpe.get("playlistId").cloned().unwrap_or(Value::Null),
        );
        out.insert("watchPlaylist".into(), json!(true));
        return out;
    }
    if let Some(be) = nav.get("browseEndpoint") {
        if let Some(id) = be.get("browseId").and_then(|v| v.as_str()) {
            let ty = if id.starts_with("MPRE") {
                "album"
            } else if id.starts_with("UC") || id.starts_with("MPLA") {
                "artist"
            } else if id.starts_with("VL") || id.starts_with("PL") || id.starts_with("RDCLAK") {
                "playlist"
            } else {
                "browse"
            };
            out.insert("browseId".into(), json!(id));
            out.insert("browseType".into(), json!(ty));
        }
    }
    out
}

fn has_str(map: &Map<String, Value>, key: &str) -> bool {
    map.get(key).and_then(|v| v.as_str()).is_some()
}

pub fn parse_two_row(r: &Value) -> Value {
    let mut info = endpoint_info(r.get("navigationEndpoint"));
    if !has_str(&info, "browseId") {
        if let Some(tnav) = r
            .get("title")
            .and_then(|t| t.get("runs"))
            .and_then(|runs| runs.as_array())
            .and_then(|runs| runs.first())
            .and_then(|run| run.get("navigationEndpoint"))
        {
            let extra = endpoint_info(Some(tnav));
            if has_str(&extra, "browseId") {
                for (k, v) in extra {
                    info.insert(k, v);
                }
            }
        }
    }
    let browse_type = info
        .get("browseType")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    let mut ty = "song".to_string();
    if ["album", "playlist", "artist"].contains(&browse_type.as_str()) {
        ty = browse_type;
    } else if has_str(&info, "videoId") {
        ty = "song".into();
    } else if has_str(&info, "playlistId")
        || info.get("watchPlaylist").and_then(|v| v.as_bool()) == Some(true)
    {
        ty = "playlist".into();
    }
    let mut item = Map::new();
    item.insert("type".into(), json!(ty));
    item.insert("title".into(), json!(text(r.get("title"))));
    item.insert("subtitle".into(), json!(text(r.get("subtitle"))));
    item.insert(
        "thumbnail".into(),
        thumbs(r.get("thumbnailRenderer")).map_or(Value::Null, Value::String),
    );
    item.insert("artists".into(), json!(runs_info(r.get("subtitle"))));
    for (k, v) in info {
        item.insert(k, v);
    }
    // thumbnail lingkaran => artis
    if r.get("thumbnailRenderer").is_some() {
        if let Some(mtr) = find_first(r, "musicThumbnailRenderer") {
            if mtr.get("thumbnailCrop").and_then(|v| v.as_str())
                == Some("MUSIC_THUMBNAIL_CROP_CIRCLE")
            {
                item.insert("type".into(), json!("artist"));
            }
        }
    }
    Value::Object(item)
}

pub fn parse_list_item(r: &Value) -> Value {
    let cols: Vec<Option<&Value>> = r
        .get("flexColumns")
        .and_then(|c| c.as_array())
        .map(|arr| {
            arr.iter()
                .map(|c| {
                    c.get("musicResponsiveListItemFlexColumnRenderer")
                        .and_then(|f| f.get("text"))
                })
                .collect()
        })
        .unwrap_or_default();
    let title = cols.first().copied().flatten().map(|c| text(Some(c))).unwrap_or_default();
    let subtitle = cols
        .iter()
        .skip(1)
        .map(|c| text(*c))
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" • ");
    let mut video_id: Option<String> = r
        .get("playlistItemData")
        .and_then(|p| p.get("videoId"))
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    if video_id.is_none() {
        if let Some(we) = cols
            .first()
            .copied()
            .flatten()
            .and_then(|c| c.get("runs"))
            .and_then(|runs| runs.as_array())
            .and_then(|runs| runs.first())
            .and_then(|run| run.get("navigationEndpoint"))
            .and_then(|n| n.get("watchEndpoint"))
        {
            video_id = we
                .get("videoId")
                .and_then(|v| v.as_str())
                .map(|s| s.to_string());
        }
    }
    if video_id.is_none() {
        if let Some(overlay) = r.get("overlay") {
            if let Some(we) = find_first(overlay, "watchEndpoint") {
                video_id = we
                    .get("videoId")
                    .and_then(|v| v.as_str())
                    .map(|s| s.to_string());
            }
        }
    }
    let nav_info = endpoint_info(r.get("navigationEndpoint"));
    let mut artists = Vec::new();
    let mut albums = Vec::new();
    for c in cols.iter().skip(1) {
        for e in runs_info(*c) {
            let bid = e
                .get("browseId")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            if bid.starts_with("MPRE") {
                albums.push(e);
            } else {
                artists.push(e);
            }
        }
    }
    let ty = if video_id.is_some() {
        "song".to_string()
    } else {
        nav_info
            .get("browseType")
            .and_then(|v| v.as_str())
            .unwrap_or("song")
            .to_string()
    };
    let mut item = Map::new();
    item.insert("type".into(), json!(ty));
    item.insert("title".into(), json!(title));
    item.insert("subtitle".into(), json!(subtitle));
    item.insert(
        "videoId".into(),
        video_id.map_or(Value::Null, Value::String),
    );
    item.insert(
        "thumbnail".into(),
        thumbs(r.get("thumbnail")).map_or(Value::Null, Value::String),
    );
    item.insert("artists".into(), json!(artists));
    item.insert(
        "album".into(),
        albums.into_iter().next().unwrap_or(Value::Null),
    );
    for (k, v) in nav_info {
        item.insert(k, v);
    }
    if let Some(fixed) = find_first(r, "musicResponsiveListItemFixedColumnRenderer") {
        item.insert(
            "duration".into(),
            json!(normalize_duration(&text(fixed.get("text")))),
        );
    }
    Value::Object(item)
}

fn item_title_nonempty(item: &Value) -> bool {
    item.get("title")
        .and_then(|t| t.as_str())
        .is_some_and(|t| !t.is_empty())
}

pub fn parse_sections(contents: Option<&Vec<Value>>) -> Vec<Value> {
    let mut sections = Vec::new();
    let Some(contents) = contents else { return sections };
    for s in contents {
        if let Some(car) = s.get("musicCarouselShelfRenderer") {
            let header = car
                .get("header")
                .and_then(|h| find_first(h, "title"))
                .map(|t| text(Some(t)))
                .unwrap_or_default();
            let items: Vec<Value> = car
                .get("contents")
                .and_then(|c| c.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|c| {
                            if let Some(r) = c.get("musicTwoRowItemRenderer") {
                                Some(parse_two_row(r))
                            } else if let Some(r) = c.get("musicResponsiveListItemRenderer") {
                                Some(parse_list_item(r))
                            } else {
                                None
                            }
                        })
                        .filter(item_title_nonempty)
                        .collect()
                })
                .unwrap_or_default();
            if !items.is_empty() {
                sections.push(json!({ "title": header, "items": items }));
            }
        } else if let Some(shelf) = s.get("musicShelfRenderer") {
            let items: Vec<Value> = shelf
                .get("contents")
                .and_then(|c| c.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|c| {
                            c.get("musicResponsiveListItemRenderer")
                                .map(parse_list_item)
                        })
                        .filter(item_title_nonempty)
                        .collect()
                })
                .unwrap_or_default();
            if !items.is_empty() {
                sections.push(json!({
                    "title": text(shelf.get("title")),
                    "items": items,
                    "list": true,
                }));
            }
        }
    }
    sections
}

fn continuation_command_token(item: Option<&Value>) -> Option<String> {
    item.and_then(|i| i.get("continuationEndpoint"))
        .and_then(|e| e.get("continuationCommand"))
        .and_then(|c| c.get("token"))
        .and_then(|t| t.as_str())
        .map(|s| s.to_string())
}

pub fn continuation_token(d: &Value) -> Option<String> {
    if let Some(sl) = find_first(d, "sectionListRenderer") {
        if let Some(contents) = sl.get("contents").and_then(|c| c.as_array()) {
            for item in contents {
                if let Some(t) =
                    continuation_command_token(item.get("continuationItemRenderer"))
                {
                    return Some(t);
                }
            }
        }
    }
    let mut cirs = Vec::new();
    find_all(d, "continuationItemRenderer", &mut cirs);
    for item in cirs {
        if let Some(t) = continuation_command_token(Some(item)) {
            return Some(t);
        }
    }
    find_first(d, "nextContinuationData")
        .and_then(|l| l.get("continuation"))
        .and_then(|c| c.as_str())
        .map(|s| s.to_string())
}

pub fn continuation_contents(d: &Value) -> Vec<Value> {
    if let Some(append) = find_first(d, "appendContinuationItemsAction") {
        if let Some(items) = append.get("continuationItems").and_then(|c| c.as_array()) {
            return items.clone();
        }
    }
    if let Some(legacy) = find_first(d, "sectionListContinuation") {
        if let Some(contents) = legacy.get("contents").and_then(|c| c.as_array()) {
            return contents.clone();
        }
    }
    if let Some(items) = find_first(d, "continuationItems").and_then(|c| c.as_array()) {
        return items.clone();
    }
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn display_title_cleaning() {
        assert_eq!(
            display_title("Tulus - Hati-Hati di Jalan (Official Music Video)"),
            "Tulus - Hati-Hati di Jalan"
        );
        assert_eq!(display_title("Song [Official Lyric Video]"), "Song");
        assert_eq!(display_title("Song (4K)"), "Song");
        assert_eq!(display_title("Song - Official Audio"), "Song");
        assert_eq!(display_title("Biasa Saja"), "Biasa Saja");
        // Kurung bukan kata kunci tidak dibuang
        assert_eq!(display_title("Song (feat. Budi)"), "Song (feat. Budi)");
    }

    #[test]
    fn parse_list_item_sample() {
        let r = json!({
            "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [
                    {"text": "Hati-Hati di Jalan", "navigationEndpoint": {"watchEndpoint": {"videoId": "abc123XYZ09"}}}
                ]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [
                    {"text": "Tulus", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCxxxx"}}},
                    {"text": " • "},
                    {"text": "Manusia", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_xxxx"}}}
                ]}}}
            ],
            "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [
                {"url": "https://lh3.googleusercontent.com/a=w60-h60", "width": 60, "height": 60},
                {"url": "https://lh3.googleusercontent.com/a=w120-h120", "width": 120, "height": 120}
            ]}}},
            "fixedColumns": [
                {"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "4.02"}]}}}
            ]
        });
        let item = parse_list_item(&r);
        assert_eq!(item["type"], "song");
        assert_eq!(item["title"], "Hati-Hati di Jalan");
        assert_eq!(item["videoId"], "abc123XYZ09");
        assert_eq!(item["duration"], "4:02");
        assert_eq!(item["artists"][0]["name"], "Tulus");
        assert_eq!(item["album"]["browseId"], "MPREb_xxxx");
        assert_eq!(
            item["thumbnail"],
            "https://lh3.googleusercontent.com/a=w544-h544-l90-rj"
        );
    }

    #[test]
    fn parse_two_row_album() {
        let r = json!({
            "title": {"runs": [{"text": "Manusia"}]},
            "subtitle": {"runs": [{"text": "Album • Tulus"}]},
            "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_abc"}},
            "thumbnailRenderer": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [
                {"url": "https://example.com/x.jpg", "width": 10}
            ]}}}
        });
        let item = parse_two_row(&r);
        assert_eq!(item["type"], "album");
        assert_eq!(item["browseId"], "MPREb_abc");
        assert_eq!(item["browseType"], "album");
    }
}
