//! Probe live core dari host: ping, search, home, next, stream.
//! URL stream tidak dicetak penuh (hanya host + itag + client).

use azusa_core::call;
use serde_json::json;

fn main() {
    let ping = call("ping", &json!({})).expect("ping");
    println!("ping: {ping}");

    // Argumen opsional videoId: langsung uji stream saja (berguna bila
    // katalog sedang 403 dari IP ini tapi endpoint player masih jalan).
    // "warm <videoId>...": streamWarm dulu (seperti aplikasi dibuka),
    // lalu stream tiap videoId dalam satu proses (visitor hangat,
    // cache stream dingin per lagu) untuk ukur tap->URL.
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().map(|a| a.as_str()) == Some("warm") {
        let t = std::time::Instant::now();
        let snap = call("streamWarm", &json!({})).expect("streamWarm");
        println!(
            "streamWarm: {} ms, kunci snapshot: {}",
            t.elapsed().as_millis(),
            snap.as_object()
                .map(|o| o.keys().cloned().collect::<Vec<_>>().join(","))
                .unwrap_or_default()
        );
        for video_id in &args[1..] {
            let t = std::time::Instant::now();
            print_stream(video_id);
            println!("  wallMs={}", t.elapsed().as_millis());
        }
        return;
    }
    // "download <videoId>": alur converter seperti aplikasi
    // (downloadStart -> poll downloadProgress), URL akhir hanya host-nya.
    if args.first().map(|a| a.as_str()) == Some("download") {
        let video_id = args.get(1).expect("videoId");
        let start = call("downloadStart", &json!({ "videoId": video_id })).expect("downloadStart");
        println!("downloadStart: title={:?}", start["title"].as_str().unwrap_or("?"));
        let purl = start["progressUrl"].as_str().expect("progressUrl").to_string();
        for i in 0..40 {
            let r = call("downloadProgress", &json!({ "progressUrl": purl }))
                .expect("downloadProgress");
            println!("poll {i}: progress={} done={} failed={} text={:?}",
                r["progress"], r["done"], r["failed"], r["text"].as_str().unwrap_or(""));
            if r["done"].as_bool() == Some(true) {
                let url = r["url"].as_str().unwrap_or("");
                let host = url.split('/').nth(2).unwrap_or("?");
                println!("download_url valid: https host={host} len={}", url.len());
                if let Ok(out) = std::env::var("AZUSA_DL_URL_OUT") {
                    std::fs::write(out, url).expect("tulis url");
                }
                return;
            }
            if r["failed"].as_bool() == Some(true) { panic!("converter gagal"); }
            std::thread::sleep(std::time::Duration::from_secs(3));
        }
        panic!("timeout polling converter");
    }
    // "streamurl <videoId> <outfile>": tulis {url,userAgent,mimeType}
    // JSON ke outfile untuk uji unduh fallback stream langsung.
    if args.first().map(|a| a.as_str()) == Some("streamurl") {
        let video_id = args.get(1).expect("videoId");
        let out = args.get(2).expect("outfile");
        let stream = call("stream", &json!({ "videoId": video_id, "hq": true }))
            .expect("stream");
        let doc = json!({
            "url": stream["url"], "userAgent": stream["userAgent"],
            "mimeType": stream["mimeType"], "itag": stream["itag"],
        });
        std::fs::write(out, doc.to_string()).expect("tulis stream json");
        println!("streamurl: itag={} mime={:?}", stream["itag"],
            stream["mimeType"].as_str().unwrap_or("?"));
        return;
    }
    if let Some(video_id) = args.first() {
        print_stream(video_id);
        return;
    }

    let search = call("search", &json!({ "q": "tulus" })).expect("search");
    let sections = search["sections"].as_array().cloned().unwrap_or_default();
    println!("search 'tulus': {} sections", sections.len());
    let mut first_video: Option<String> = None;
    for s in &sections {
        let items = s["items"].as_array().cloned().unwrap_or_default();
        println!(
            "  - {} ({} items)",
            s["title"].as_str().unwrap_or("?"),
            items.len()
        );
        if first_video.is_none() {
            first_video = items
                .iter()
                .find_map(|i| i["videoId"].as_str().map(|v| v.to_string()));
        }
    }
    let video_id = first_video.expect("search tidak memberi videoId");
    println!("videoId pertama: {video_id}");

    let home = call("home", &json!({})).expect("home");
    let home_sections = home["sections"].as_array().cloned().unwrap_or_default();
    let home_items: usize = home_sections
        .iter()
        .map(|s| s["items"].as_array().map(|a| a.len()).unwrap_or(0))
        .sum();
    println!("home: {} sections, {} items", home_sections.len(), home_items);

    let next = call("next", &json!({ "videoId": video_id })).expect("next");
    let queue = next["queue"].as_array().cloned().unwrap_or_default();
    println!(
        "next: {} antrean, lyricsBrowseId={}, relatedBrowseId={}",
        queue.len(),
        next["lyricsBrowseId"].as_str().unwrap_or("-"),
        next["relatedBrowseId"].as_str().unwrap_or("-")
    );
    if let Some(first) = queue.first() {
        println!(
            "  antrean pertama: {} — {}",
            first["title"].as_str().unwrap_or("?"),
            first["artist"].as_str().unwrap_or("?")
        );
    }

    print_stream(&video_id);
}

fn print_stream(video_id: &str) {
    let stream = call("stream", &json!({ "videoId": video_id })).expect("stream");
    let url = stream["url"].as_str().unwrap_or("");
    let host = url
        .split("://")
        .nth(1)
        .and_then(|rest| rest.split('/').next())
        .unwrap_or("?");
    println!(
        "stream: client={} itag={} mime={} bitrate={} durasi={}s host={} cached={} tier={} resolveMs={} probeMs={}",
        stream["client"].as_str().unwrap_or("?"),
        stream["itag"],
        stream["mimeType"].as_str().unwrap_or("?"),
        stream["bitrate"],
        stream["durationSeconds"],
        host,
        stream["cached"],
        stream["probeTier"].as_str().unwrap_or("-"),
        stream["_timing"]["resolveMs"],
        stream["_timing"]["probeMs"]
    );
    // Panggilan kedua videoId sama: harus kena cache URL stream.
    let t = std::time::Instant::now();
    let again = call("stream", &json!({ "videoId": video_id })).expect("stream cache");
    println!(
        "stream#2 (cache): cached={} resolveMs={} wallMs={}",
        again["cached"],
        again["_timing"]["resolveMs"],
        t.elapsed().as_millis()
    );
}
