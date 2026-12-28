package id.web.ariardn.azusamusic;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistensi lokal (SharedPreferences "azusa", nilai JSON string) + model
 * library + sinkron Supabase via Core.rest. Semua push berurutan di executor
 * tunggal; gagal = diam (cache lokal tetap), UI tidak pernah diblokir.
 */
public final class Store {
    public static class Song {
        public String videoId = "", title = "", artist = "", artistBrowseId = "", thumbnail = "", duration = "";
        /** Uri file lokal hasil unduhan; kosong = putar lewat stream. */
        public String localUri = "";
        public Song() {}
        public Song(String videoId, String title, String artist, String artistBrowseId,
                    String thumbnail, String duration) {
            this.videoId = nz(videoId); this.title = nz(title); this.artist = nz(artist);
            this.artistBrowseId = nz(artistBrowseId); this.thumbnail = nz(thumbnail);
            this.duration = nz(duration);
        }
        /** Cover siap render: thumbnail asli, atau turunan dari videoId
         *  bila data lama/server kosong. Placeholder hanya bila tidak
         *  ada videoId sama sekali. */
        public String coverUrl() {
            if (thumbnail != null && !thumbnail.isEmpty() && !"null".equals(thumbnail))
                return thumbnail;
            return videoId == null || videoId.isEmpty() ? ""
                    : "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
        }
        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("videoId", videoId); o.put("title", title); o.put("artist", artist);
                o.put("artistBrowseId", artistBrowseId); o.put("thumbnail", thumbnail);
                o.put("duration", duration);
            } catch (Exception ignored) {}
            return o;
        }
        public static Song fromJson(JSONObject o) {
            if (o == null) return new Song();
            // Toleran bentuk web: artist bisa di subtitle/artists[].
            return fromRow(o);
        }
        /** Dari item katalog Core atau baris PostgREST (nama kolom toleran). */
        public static Song fromRow(JSONObject o) {
            Song s = new Song();
            s.videoId = clean(first(o, "videoId", "video_id"));
            s.title = clean(o.optString("title"));
            s.artist = clean(o.optString("artist"));
            if (s.artist.isEmpty()) s.artist = clean(o.optString("subtitle"));
            s.artistBrowseId = clean(first(o, "artistBrowseId", "artist_browse_id"));
            JSONArray artists = o.optJSONArray("artists");
            if (artists != null && artists.length() > 0) {
                JSONObject a = artists.optJSONObject(0);
                if (a != null) {
                    if (s.artist.isEmpty()) s.artist = clean(a.optString("name"));
                    if (s.artistBrowseId.isEmpty()) s.artistBrowseId = clean(a.optString("browseId"));
                }
            }
            s.thumbnail = clean(o.optString("thumbnail"));
            if (s.thumbnail.isEmpty()) s.thumbnail = s.coverUrl();
            Object d = o.opt("duration");
            s.duration = d == null || JSONObject.NULL.equals(d) ? "" : String.valueOf(d);
            return s;
        }
    }

    public static class Playlist {
        public String id = "", name = "";
        public List<Song> tracks = new ArrayList<Song>();
        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id); o.put("name", name);
                JSONArray arr = new JSONArray();
                for (Song s : tracks) arr.put(s.toJson());
                o.put("tracks", arr);
            } catch (Exception ignored) {}
            return o;
        }
        public static Playlist fromJson(JSONObject o) {
            Playlist p = new Playlist();
            p.id = o.optString("id"); p.name = o.optString("name");
            JSONArray arr = o.optJSONArray("tracks");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject so = arr.optJSONObject(i);
                if (so != null) p.tracks.add(Song.fromJson(so));
            }
            return p;
        }
    }

    public static class SavedItem {
        public String browseId = "", type = "", title = "", subtitle = "", thumbnail = "", params = "";
        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("browseId", browseId); o.put("type", type); o.put("title", title);
                o.put("subtitle", subtitle); o.put("thumbnail", thumbnail); o.put("params", params);
            } catch (Exception ignored) {}
            return o;
        }
        public static SavedItem fromJson(JSONObject o) {
            SavedItem s = new SavedItem();
            // Server: browse_id + kind. Cache lokal: browseId + type.
            s.browseId = clean(first(o, "browseId", "browse_id"));
            s.type = clean(first(o, "type", "kind"));
            s.title = clean(o.optString("title"));
            s.subtitle = clean(o.optString("subtitle"));
            s.thumbnail = clean(o.optString("thumbnail"));
            s.params = clean(o.optString("params"));
            return s;
        }
    }

    /** Satu file lagu hasil unduhan aplikasi (registry lokal; file-nya
     *  sendiri di Downloads/Azusa Music lewat DownloadManager). */
    public static class Downloaded {
        public String title = "", artist = "", videoId = "", thumbnail = "";
        public String fileName = "", uri = "";
        public long downloadId = -1, addedAt = 0;
        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("title", title); o.put("artist", artist);
                o.put("videoId", videoId); o.put("thumbnail", thumbnail);
                o.put("fileName", fileName); o.put("uri", uri);
                o.put("downloadId", downloadId); o.put("addedAt", addedAt);
            } catch (Exception ignored) {}
            return o;
        }
        public static Downloaded fromJson(JSONObject o) {
            Downloaded d = new Downloaded();
            if (o == null) return d;
            d.title = clean(o.optString("title"));
            d.artist = clean(o.optString("artist"));
            d.videoId = clean(o.optString("videoId"));
            d.thumbnail = clean(o.optString("thumbnail"));
            d.fileName = clean(o.optString("fileName"));
            d.uri = clean(o.optString("uri"));
            d.downloadId = o.optLong("downloadId", -1);
            d.addedAt = o.optLong("addedAt", 0);
            return d;
        }
        public Song toSong() {
            Song s = new Song(videoId, title, artist, "", thumbnail, "");
            s.localUri = uri;
            return s;
        }
    }

    private final SharedPreferences prefs;
    private final ExecutorService pushExec = Executors.newSingleThreadExecutor();
    /** Registry unduhan, terbaru dulu. Bukan data akun: tidak ikut sync,
     *  tidak dibersihkan saat logout/ganti akun. */
    public List<Downloaded> downloaded = new ArrayList<Downloaded>();

    // Sesi & pengaturan
    public JSONObject session;           // {accessToken,refreshToken,expiresAt,user:{...}}
    public String codeVerifier = "";
    public String theme = "dark", accent = "green", lang = "id";
    public float volume = 1f, speed = 1f;
    public boolean shuffle = false, autoplay = true, sbOn = true, ytHq = false;
    public int repeat = 0;               // 0 off, 1 all, 2 one
    public String cacheOwner = "";

    // Library
    public List<Song> favorites = new ArrayList<Song>();
    public List<Playlist> playlists = new ArrayList<Playlist>();
    public List<SavedItem> saved = new ArrayList<SavedItem>();
    public List<Song> history = new ArrayList<Song>();        // terbaru dulu, maks 100
    public Map<String, Integer> playCounts = new HashMap<String, Integer>(); // videoId -> n
    public Map<String, Song> statSongs = new HashMap<String, Song>();
    public Map<String, Long> statSecs = new HashMap<String, Long>();   // videoId -> detik dengar
    public Map<String, Long> statLast = new HashMap<String, Long>();   // videoId -> epoch ms terakhir
    public long totalPlays = 0;
    public double totalMinutes = 0;
    public List<String> searchRecents = new ArrayList<String>();
    public JSONObject queueState;        // {queue:[song],index,userQueue:[song],context}

    public Store(Context ctx) {
        prefs = ctx.getSharedPreferences("azusa", Context.MODE_PRIVATE);
        load();
    }

    static String nz(String s) { return s == null ? "" : s; }
    /** org.json mengembalikan string "null" untuk JSON null; samakan kosong. */
    static String clean(String s) { return s == null || "null".equals(s) ? "" : s; }
    static String first(JSONObject o, String a, String b) {
        String v = o.optString(a);
        return v.isEmpty() ? o.optString(b) : v;
    }

    public String userId() {
        if (session == null) return "";
        JSONObject u = session.optJSONObject("user");
        return u == null ? "" : u.optString("id");
    }
    public String userEmail() {
        if (session == null) return "";
        JSONObject u = session.optJSONObject("user");
        return u == null ? "" : u.optString("email");
    }
    public String displayName() {
        if (session == null) return "";
        JSONObject u = session.optJSONObject("user");
        if (u == null) return "";
        String n = u.optString("displayName");
        if (n.isEmpty()) n = u.optString("name");
        if (n.isEmpty()) {
            String e = u.optString("email");
            int at = e.indexOf('@');
            n = at > 0 ? e.substring(0, at) : e;
        }
        return n;
    }
    public String accessToken() { return session == null ? "" : session.optString("accessToken"); }

    // ---------- Persistensi lokal ----------
    private String get(String k) { return prefs.getString(k, ""); }

    private void load() {
        try {
            String s = get("session");
            if (!s.isEmpty()) session = new JSONObject(s);
            codeVerifier = get("codeVerifier");
            theme = orDefault(get("theme"), "dark");
            accent = orDefault(get("accent"), "green");
            lang = orDefault(get("lang"), "id");
            volume = (float) parseDouble(get("vol"), 1);
            speed = (float) parseDouble(get("speed"), 1);
            shuffle = "1".equals(get("shuffle"));
            repeat = (int) parseDouble(get("repeat"), 0);
            autoplay = !"0".equals(get("autoplay"));
            sbOn = !"0".equals(get("sb_on"));
            ytHq = "1".equals(get("yt_hq"));
            cacheOwner = get("cache_owner");
            favorites = songList(get("fav"));
            saved = savedList(get("sav"));
            history = songList(get("hist"));
            playlists = new ArrayList<Playlist>();
            String pls = get("pls");
            if (!pls.isEmpty()) {
                JSONArray arr = new JSONArray(pls);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) playlists.add(Playlist.fromJson(o));
                }
            }
            String st = get("stats");
            if (!st.isEmpty()) {
                JSONObject o = new JSONObject(st);
                totalPlays = o.optLong("totalPlays");
                totalMinutes = o.optDouble("totalMinutes");
                JSONObject counts = o.optJSONObject("counts");
                if (counts != null) {
                    Iterator<String> it = counts.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        playCounts.put(k, counts.optInt(k));
                    }
                }
                JSONObject songs = o.optJSONObject("songs");
                if (songs != null) {
                    Iterator<String> it = songs.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        JSONObject so = songs.optJSONObject(k);
                        if (so != null) statSongs.put(k, Song.fromJson(so));
                    }
                }
                JSONObject secs = o.optJSONObject("secs");
                if (secs != null) {
                    Iterator<String> it = secs.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        statSecs.put(k, secs.optLong(k));
                    }
                }
                JSONObject last = o.optJSONObject("last");
                if (last != null) {
                    Iterator<String> it = last.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        statLast.put(k, last.optLong(k));
                    }
                }
            }
            String sr = get("srec");
            if (!sr.isEmpty()) {
                JSONArray arr = new JSONArray(sr);
                for (int i = 0; i < arr.length(); i++) searchRecents.add(arr.optString(i));
            }
            String qs = get("qstate");
            if (!qs.isEmpty()) queueState = new JSONObject(qs);
            String dl = get("downloaded");
            if (!dl.isEmpty()) {
                JSONArray arr = new JSONArray(dl);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Downloaded d = Downloaded.fromJson(o);
                    if (!d.fileName.isEmpty()) downloaded.add(d);
                }
            }
        } catch (Exception ignored) {}
    }

    private static String orDefault(String v, String d) { return v == null || v.isEmpty() ? d : v; }
    private static double parseDouble(String v, double d) {
        try { return Double.parseDouble(v); } catch (Exception e) { return d; }
    }
    private List<Song> songList(String json) {
        List<Song> out = new ArrayList<Song>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Song s = Song.fromJson(o);
                if (!s.videoId.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }
    private List<SavedItem> savedList(String json) {
        List<SavedItem> out = new ArrayList<SavedItem>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                SavedItem s = SavedItem.fromJson(o);
                if (!s.browseId.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }
    private JSONArray songsJson(List<Song> list) {
        JSONArray arr = new JSONArray();
        for (Song s : list) arr.put(s.toJson());
        return arr;
    }

    /** Simpan semua state lokal. Murah; dipanggil tiap mutasi. */
    public void save() {
        SharedPreferences.Editor e = prefs.edit();
        e.putString("session", session == null ? "" : session.toString());
        e.putString("codeVerifier", codeVerifier);
        e.putString("theme", theme); e.putString("accent", accent); e.putString("lang", lang);
        e.putString("vol", String.valueOf(volume)); e.putString("speed", String.valueOf(speed));
        e.putString("shuffle", shuffle ? "1" : "0"); e.putString("repeat", String.valueOf(repeat));
        e.putString("autoplay", autoplay ? "1" : "0"); e.putString("sb_on", sbOn ? "1" : "0");
        e.putString("yt_hq", ytHq ? "1" : "0");
        e.putString("cache_owner", cacheOwner);
        e.putString("fav", songsJson(favorites).toString());
        JSONArray pls = new JSONArray();
        for (Playlist p : playlists) pls.put(p.toJson());
        e.putString("pls", pls.toString());
        JSONArray sav = new JSONArray();
        for (SavedItem s : saved) sav.put(s.toJson());
        e.putString("sav", sav.toString());
        e.putString("hist", songsJson(history).toString());
        e.putString("stats", statsJson());
        JSONArray sr = new JSONArray();
        for (String q : searchRecents) sr.put(q);
        e.putString("srec", sr.toString());
        e.putString("qstate", queueState == null ? "" : queueState.toString());
        JSONArray dl = new JSONArray();
        for (Downloaded d : downloaded) dl.put(d.toJson());
        e.putString("downloaded", dl.toString());
        e.apply();
    }

    /** Catat unduhan baru di depan registry (file sama = ganti entri lama). */
    public void addDownloaded(Downloaded d) {
        downloaded.removeIf(x -> x.fileName.equals(d.fileName));
        downloaded.add(0, d);
        save();
    }

    public void removeDownloaded(Downloaded d) {
        downloaded.remove(d);
        save();
    }


    private String statsJson() {
        try {
            JSONObject st = new JSONObject();
            st.put("totalPlays", totalPlays); st.put("totalMinutes", totalMinutes);
            JSONObject counts = new JSONObject();
            for (Map.Entry<String, Integer> en : playCounts.entrySet())
                counts.put(en.getKey(), en.getValue().intValue());
            st.put("counts", counts);
            JSONObject songs = new JSONObject();
            for (Map.Entry<String, Song> en : statSongs.entrySet())
                songs.put(en.getKey(), en.getValue().toJson());
            st.put("songs", songs);
            JSONObject secs = new JSONObject();
            for (Map.Entry<String, Long> en : statSecs.entrySet())
                secs.put(en.getKey(), en.getValue().longValue());
            st.put("secs", secs);
            JSONObject last = new JSONObject();
            for (Map.Entry<String, Long> en : statLast.entrySet())
                last.put(en.getKey(), en.getValue().longValue());
            st.put("last", last);
            return st.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /**
     * Simpan hanya kunci yang berubah. Jalur tap lagu dulu memanggil
     * save() penuh (serialisasi semua library di main thread) dua kali
     * per tap; sekarang recordPlay/persistQueue hanya menulis
     * hist+stats / qstate.
     */
    public void savePartial(String... keys) {
        SharedPreferences.Editor e = prefs.edit();
        for (String k : keys) {
            if ("hist".equals(k)) e.putString("hist", songsJson(history).toString());
            else if ("stats".equals(k)) e.putString("stats", statsJson());
            else if ("qstate".equals(k))
                e.putString("qstate", queueState == null ? "" : queueState.toString());
        }
        e.apply();
    }

    public boolean migrated(String uid) { return "1".equals(get("migrated_" + uid)); }
    public void setMigrated(String uid) {
        prefs.edit().putString("migrated_" + uid, "1").apply();
    }

    /** Ganti akun: bersihkan cache library lokal (privasi). Pengaturan tampilan dipertahankan. */
    public void clearLibraryCache() {
        favorites.clear(); playlists.clear(); saved.clear(); history.clear();
        playCounts.clear(); statSongs.clear(); statSecs.clear(); statLast.clear();
        totalPlays = 0; totalMinutes = 0;
        queueState = null;
        save();
    }

    public boolean hasLocalLibrary() {
        return !favorites.isEmpty() || !playlists.isEmpty() || !saved.isEmpty() || !history.isEmpty();
    }

    // ---------- Mutasi lokal ----------
    public boolean isFavorite(String videoId) {
        for (Song s : favorites) if (s.videoId.equals(videoId)) return true;
        return false;
    }
    public boolean toggleFavorite(Song song) {
        for (int i = 0; i < favorites.size(); i++) {
            if (favorites.get(i).videoId.equals(song.videoId)) {
                favorites.remove(i); save(); pushFavRemove(song.videoId);
                return false;
            }
        }
        favorites.add(0, song); save(); pushFavAdd(song);
        return true;
    }
    public boolean isSaved(String browseId) {
        for (SavedItem s : saved) if (s.browseId.equals(browseId)) return true;
        return false;
    }
    public boolean toggleSaved(SavedItem item) {
        for (int i = 0; i < saved.size(); i++) {
            if (saved.get(i).browseId.equals(item.browseId)) {
                saved.remove(i); save(); pushSavedRemove(item.browseId);
                return false;
            }
        }
        saved.add(0, item); save(); pushSavedAdd(item);
        return true;
    }
    public Playlist findPlaylist(String id) {
        for (Playlist p : playlists) if (p.id.equals(id)) return p;
        return null;
    }
    public void recordPlay(Song song, long durationMs) {
        history.removeIf(s -> s.videoId.equals(song.videoId));
        history.add(0, song);
        while (history.size() > 100) history.remove(history.size() - 1);
        totalPlays++;
        if (durationMs > 0) totalMinutes += durationMs / 60000.0;
        Integer c = playCounts.get(song.videoId);
        playCounts.put(song.videoId, c == null ? 1 : c + 1);
        statSongs.put(song.videoId, song);
        if (durationMs > 0) {
            Long sc = statSecs.get(song.videoId);
            statSecs.put(song.videoId, (sc == null ? 0L : sc) + durationMs / 1000L);
        }
        statLast.put(song.videoId, System.currentTimeMillis());
        savePartial("hist", "stats");
        pushHistory(song);
    }
    public void clearHistory() {
        history.clear();
        playCounts.clear(); statSongs.clear(); statSecs.clear(); statLast.clear();
        totalPlays = 0; totalMinutes = 0;
        save();
        restAsync("DELETE", "history?user_id=eq." + userId(), null, null);
    }
    public boolean playlistHas(Playlist p, String videoId) {
        for (Song s : p.tracks) if (s.videoId.equals(videoId)) return true;
        return false;
    }
    /** Tambah bila belum ada. true bila benar-benar ditambah. */
    public boolean addToPlaylist(Playlist p, Song song) {
        if (playlistHas(p, song.videoId)) return false;
        p.tracks.add(song); save(); pushPlaylistTracks(p);
        return true;
    }
    public void removeFromPlaylist(Playlist p, String videoId) {
        p.tracks.removeIf(s -> s.videoId.equals(videoId));
        save(); pushPlaylistTracks(p);
    }
    public boolean moveInPlaylist(Playlist p, int from, int dir) {
        int to = from + dir;
        if (from < 0 || from >= p.tracks.size() || to < 0 || to >= p.tracks.size()) return false;
        Song item = p.tracks.remove(from);
        p.tracks.add(to, item);
        save(); pushPlaylistTracks(p);
        return true;
    }
    public void removeSearchRecent(String q) {
        searchRecents.remove(q); save();
    }
    public void clearSearchRecents() {
        searchRecents.clear(); save();
    }
    public void addSearchRecent(String q) {
        if (q == null || q.trim().isEmpty()) return;
        searchRecents.remove(q);
        searchRecents.add(0, q);
        while (searchRecents.size() > 8) searchRecents.remove(searchRecents.size() - 1);
        save();
    }

    // ---------- Supabase via Core.rest ----------
    /** Kirim rest di executor tunggal (berurutan). callback boleh null. */
    public void restAsync(final String method, final String path, final Object body,
                          final String prefer, final Core.Callback cb) {
        final String token = accessToken();
        if (token.isEmpty()) { if (cb != null) cb.onError("no session"); return; }
        pushExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    JSONObject payload = new JSONObject();
                    payload.put("accessToken", token);
                    payload.put("method", method);
                    payload.put("path", path);
                    if (body != null) payload.put("body", body);
                    if (prefer != null) payload.put("prefer", prefer);
                    Core.callAsync("rest", payload, new Core.Callback() {
                        @Override public void onOk(JSONObject data) { if (cb != null) cb.onOk(data); }
                        @Override public void onError(String err) { if (cb != null) cb.onError(err); }
                    });
                } catch (Exception e) {
                    if (cb != null) cb.onError(String.valueOf(e.getMessage()));
                }
            }
        });
    }
    public void restAsync(String method, String path, Object body, String prefer) {
        restAsync(method, path, body, prefer, null);
    }

    /** Body respons rest -> JSONArray baris (toleran bentuk). */
    public static JSONArray rowsOf(JSONObject data) {
        if (data == null) return new JSONArray();
        Object body = data.opt("body");
        if (body instanceof JSONArray) return (JSONArray) body;
        if (body instanceof JSONObject) {
            JSONObject obj = (JSONObject) body;
            JSONArray arr = obj.optJSONArray("data");
            if (arr != null) return arr;
            // Body error PostgREST {code,message,...} BUKAN satu baris data.
            // Dulu dibungkus jadi baris -> lagu kosong di rak personal.
            if (obj.has("code") && obj.has("message")) return new JSONArray();
            JSONArray one = new JSONArray(); one.put(body); return one;
        }
        if (body instanceof String && !((String) body).isEmpty()) {
            try { return new JSONArray((String) body); } catch (Exception ignored) {}
            try {
                JSONArray one = new JSONArray(); one.put(new JSONObject((String) body)); return one;
            } catch (Exception ignored) {}
        }
        JSONArray direct = data.optJSONArray("rows");
        return direct != null ? direct : new JSONArray();
    }

    private JSONObject songRow(Song s, boolean withUser) {
        JSONObject o = new JSONObject();
        try {
            if (withUser) o.put("user_id", userId());
            o.put("video_id", s.videoId); o.put("title", s.title); o.put("artist", s.artist);
            o.put("thumbnail", s.thumbnail);
        } catch (Exception ignored) {}
        return o;
    }

    public void pushFavAdd(Song s) {
        JSONArray body = new JSONArray(); body.put(songRow(s, true));
        restAsync("POST", "favorites?on_conflict=user_id,video_id", body,
                "resolution=merge-duplicates,return=minimal");
    }
    public void pushFavRemove(String videoId) {
        restAsync("DELETE", "favorites?user_id=eq." + userId() + "&video_id=eq." + enc(videoId), null, null);
    }
    public void pushSavedAdd(SavedItem it) {
        JSONObject o = new JSONObject();
        try {
            o.put("user_id", userId()); o.put("browse_id", it.browseId); o.put("kind", it.type);
            o.put("title", it.title); o.put("subtitle", it.subtitle);
            o.put("thumbnail", it.thumbnail);
        } catch (Exception ignored) {}
        JSONArray body = new JSONArray(); body.put(o);
        restAsync("POST", "saved_items?on_conflict=user_id,browse_id", body,
                "resolution=merge-duplicates,return=minimal");
    }
    public void pushSavedRemove(String browseId) {
        restAsync("DELETE", "saved_items?user_id=eq." + userId() + "&browse_id=eq." + enc(browseId), null, null);
    }
    public void pushHistory(Song s) {
        JSONArray body = new JSONArray(); body.put(songRow(s, true));
        restAsync("POST", "history", body, "return=minimal");
    }
    public void pushSettings() {
        if (userId().isEmpty()) return;
        JSONObject o = new JSONObject();
        try {
            o.put("user_id", userId()); o.put("theme", theme); o.put("accent", accent);
            o.put("lang", lang);
        } catch (Exception ignored) {}
        JSONArray body = new JSONArray(); body.put(o);
        restAsync("POST", "settings?on_conflict=user_id", body,
                "resolution=merge-duplicates,return=minimal");
    }
    public void pushProfile() {
        if (userId().isEmpty()) return;
        JSONObject o = new JSONObject();
        try {
            o.put("id", userId()); o.put("display_name", displayName());
        } catch (Exception ignored) {}
        JSONArray body = new JSONArray(); body.put(o);
        restAsync("POST", "profiles?on_conflict=id", body,
                "resolution=merge-duplicates,return=minimal");
    }

    /** Buat playlist: lokal dulu (id sementara), server balas uuid -> ganti id. */
    public Playlist createPlaylist(String name, final Runnable onIdReady) {
        final Playlist p = new Playlist();
        p.id = "local-" + System.currentTimeMillis();
        p.name = name;
        playlists.add(0, p);
        save();
        JSONObject o = new JSONObject();
        try { o.put("user_id", userId()); o.put("name", name); } catch (Exception ignored) {}
        JSONArray body = new JSONArray(); body.put(o);
        restAsync("POST", "playlists", body, "return=representation", new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                JSONArray rows = rowsOf(data);
                if (rows.length() > 0) {
                    String id = rows.optJSONObject(0) == null ? "" : rows.optJSONObject(0).optString("id");
                    if (!id.isEmpty()) { p.id = id; save(); pushPlaylistTracks(p); }
                }
                if (onIdReady != null) onIdReady.run();
            }
            @Override public void onError(String err) { if (onIdReady != null) onIdReady.run(); }
        });
        return p;
    }
    public void renamePlaylist(Playlist p, String name) {
        p.name = name; save();
        if (p.id.startsWith("local-")) return;
        JSONObject o = new JSONObject();
        try { o.put("name", name); } catch (Exception ignored) {}
        restAsync("PATCH", "playlists?id=eq." + enc(p.id), o, "return=minimal");
    }
    public void deletePlaylist(Playlist p) {
        playlists.remove(p); save();
        if (p.id.startsWith("local-")) return;
        restAsync("DELETE", "playlists?id=eq." + enc(p.id), null, null);
    }
    /** Sinkron trek playlist: hapus semua lalu insert batch berurutan (position). */
    public void pushPlaylistTracks(final Playlist p) {
        if (p.id.startsWith("local-")) return;
        restAsync("DELETE", "playlist_tracks?playlist_id=eq." + enc(p.id), null, null,
                new Core.Callback() {
                    @Override public void onOk(JSONObject data) { insertTracks(p); }
                    @Override public void onError(String err) { /* diam */ }
                });
    }
    private void insertTracks(Playlist p) {
        if (p.tracks.isEmpty()) return;
        JSONArray body = new JSONArray();
        for (int i = 0; i < p.tracks.size(); i++) {
            Song s = p.tracks.get(i);
            JSONObject o = songRow(s, false);
            try {
                o.put("playlist_id", p.id); o.put("position", i); o.put("user_id", userId());
            } catch (Exception ignored) {}
            body.put(o);
        }
        restAsync("POST", "playlist_tracks", body, "return=minimal");
    }

    /** Unggah seluruh library lokal (migrasi sekali / pulihkan). */
    public void pushAllLibrary() {
        for (Song s : favorites) pushFavAdd(s);
        for (SavedItem it : saved) pushSavedAdd(it);
        for (final Playlist p : playlists) {
            if (p.id.startsWith("local-")) {
                JSONObject o = new JSONObject();
                try { o.put("user_id", userId()); o.put("name", p.name); } catch (Exception ignored) {}
                JSONArray body = new JSONArray(); body.put(o);
                restAsync("POST", "playlists", body, "return=representation", new Core.Callback() {
                    @Override public void onOk(JSONObject data) {
                        JSONArray rows = rowsOf(data);
                        if (rows.length() > 0 && rows.optJSONObject(0) != null) {
                            String id = rows.optJSONObject(0).optString("id");
                            if (!id.isEmpty()) { p.id = id; save(); pushPlaylistTracks(p); }
                        }
                    }
                    @Override public void onError(String err) {}
                });
            } else {
                renamePlaylist(p, p.name);
                pushPlaylistTracks(p);
            }
        }
        pushSettings();
        pushProfile();
    }

    /** Hapus semua data user di 7 tabel (hapus akun). Berurutan, callback di akhir. */
    public void deleteAllUserData(final Runnable done) {
        final String uid = userId();
        final String[] tables = {"playlist_tracks", "playlists", "favorites", "saved_items",
                "history", "settings", "profiles"};
        deleteNext(tables, 0, uid, done);
    }
    private void deleteNext(final String[] tables, final int i, final String uid, final Runnable done) {
        if (i >= tables.length) { if (done != null) done.run(); return; }
        String filter = tables[i].equals("profiles") ? "id=eq." + uid : "user_id=eq." + uid;
        restAsync("DELETE", tables[i] + "?" + filter, null, null, new Core.Callback() {
            @Override public void onOk(JSONObject data) { deleteNext(tables, i + 1, uid, done); }
            @Override public void onError(String err) { deleteNext(tables, i + 1, uid, done); }
        });
    }

    public interface SyncCallback { void onDone(boolean ok); }

    /**
     * Muat library dari Supabase (profiles/favorites/playlists/playlist_tracks/
     * saved_items/history/settings) berurutan. Cache lokal diganti hasil server
     * hanya bila request intinya berhasil; gagal -> callback(false), cache utuh.
     */
    public void syncLoad(final SyncCallback cb) {
        final String uid = userId();
        if (uid.isEmpty()) { cb.onDone(false); return; }
        restGet("profiles?id=eq." + uid + "&select=*", new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                JSONArray rows = rowsOf(data);
                if (rows.length() > 0 && rows.optJSONObject(0) != null && session != null) {
                    String name = first(rows.optJSONObject(0), "display_name", "displayName");
                    JSONObject u = session.optJSONObject("user");
                    if (u != null && !name.isEmpty()) {
                        try { u.put("displayName", name); } catch (Exception ignored) {}
                    }
                }
                loadFavorites(uid, cb);
            }
            @Override public void onError(String err) { loadFavorites(uid, cb); }
        });
    }
    private void restGet(String path, Core.Callback cb) { restAsync("GET", path, null, null, cb); }

    private void loadFavorites(final String uid, final SyncCallback cb) {
        restGet("favorites?user_id=eq." + uid + "&select=*&order=added_at.desc&limit=1000",
                new Core.Callback() {
                    @Override public void onOk(JSONObject data) {
                        List<Song> list = new ArrayList<Song>();
                        JSONArray rows = rowsOf(data);
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject o = rows.optJSONObject(i);
                            if (o == null) continue;
                            Song s = Song.fromRow(o);
                            if (!s.videoId.isEmpty()) list.add(s);
                        }
                        favorites = list;
                        loadPlaylists(uid, cb);
                    }
                    // Satu tabel gagal tidak boleh membatalkan tabel lain;
                    // cache lokal favorit dipertahankan.
                    @Override public void onError(String err) { loadPlaylists(uid, cb); }
                });
    }
    private void loadPlaylists(final String uid, final SyncCallback cb) {
        restGet("playlists?user_id=eq." + uid + "&select=*&order=created_at.desc&limit=1000",
                new Core.Callback() {
                    @Override public void onOk(JSONObject data) {
                        List<Playlist> list = new ArrayList<Playlist>();
                        JSONArray rows = rowsOf(data);
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject o = rows.optJSONObject(i);
                            if (o == null) continue;
                            Playlist p = new Playlist();
                            p.id = o.optString("id"); p.name = o.optString("name");
                            list.add(p);
                        }
                        playlists = list;
                        loadPlaylistTracks(uid, cb);
                    }
                    @Override public void onError(String err) { loadSaved(uid, cb); }
                });
    }
    private void loadPlaylistTracks(final String uid, final SyncCallback cb) {
        if (playlists.isEmpty()) { loadSaved(uid, cb); return; }
        restGet("playlist_tracks?user_id=eq." + uid + "&select=*&order=position.asc&limit=1000",
                new Core.Callback() {
                    @Override public void onOk(JSONObject data) {
                        JSONArray rows = rowsOf(data);
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject o = rows.optJSONObject(i);
                            if (o == null) continue;
                            Playlist p = findPlaylist(o.optString("playlist_id"));
                            Song s = Song.fromRow(o);
                            if (p != null && !s.videoId.isEmpty()) p.tracks.add(s);
                        }
                        loadSaved(uid, cb);
                    }
                    @Override public void onError(String err) { loadSaved(uid, cb); }
                });
    }
    private void loadSaved(final String uid, final SyncCallback cb) {
        restGet("saved_items?user_id=eq." + uid + "&select=*&order=added_at.desc&limit=1000",
                new Core.Callback() {
                    @Override public void onOk(JSONObject data) {
                        List<SavedItem> list = new ArrayList<SavedItem>();
                        JSONArray rows = rowsOf(data);
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject o = rows.optJSONObject(i);
                            if (o == null) continue;
                            SavedItem it = SavedItem.fromJson(o);
                            if (!it.browseId.isEmpty()) list.add(it);
                        }
                        saved = list;
                        loadHistory(uid, cb);
                    }
                    @Override public void onError(String err) { loadHistory(uid, cb); }
                });
    }
    private void loadHistory(final String uid, final SyncCallback cb) {
        restGet("history?user_id=eq." + uid + "&select=*&order=played_at.desc&limit=100",
                new Core.Callback() {
                    @Override public void onOk(JSONObject data) {
                        List<Song> list = new ArrayList<Song>();
                        JSONArray rows = rowsOf(data);
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject o = rows.optJSONObject(i);
                            if (o == null) continue;
                            Song s = Song.fromRow(o);
                            if (s.videoId.isEmpty()) continue;
                            boolean dup = false;
                            for (Song e : list) if (e.videoId.equals(s.videoId)) { dup = true; break; }
                            if (!dup) list.add(s);
                        }
                        if (!list.isEmpty()) history = list;
                        loadSettings(uid, cb);
                    }
                    @Override public void onError(String err) { loadSettings(uid, cb); }
                });
    }
    private void loadSettings(final String uid, final SyncCallback cb) {
        restGet("settings?user_id=eq." + uid + "&select=*", new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                JSONArray rows = rowsOf(data);
                if (rows.length() > 0 && rows.optJSONObject(0) != null) {
                    JSONObject o = rows.optJSONObject(0);
                    if (!o.optString("theme").isEmpty()) theme = o.optString("theme");
                    if (!o.optString("accent").isEmpty()) accent = o.optString("accent");
                    if (!o.optString("lang").isEmpty()) lang = o.optString("lang");
                    if (o.has("volume")) volume = (float) o.optDouble("volume", volume);
                    if (o.has("speed")) speed = (float) o.optDouble("speed", speed);
                    if (o.has("shuffle")) shuffle = o.optBoolean("shuffle", shuffle);
                    if (o.has("repeat")) repeat = o.optInt("repeat", repeat);
                    if (o.has("autoplay")) autoplay = o.optBoolean("autoplay", autoplay);
                    if (o.has("sponsorblock")) sbOn = o.optBoolean("sponsorblock", sbOn);
                }
                save();
                cb.onDone(true);
            }
            @Override public void onError(String err) { save(); cb.onDone(true); }
        });
    }

    static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
}
