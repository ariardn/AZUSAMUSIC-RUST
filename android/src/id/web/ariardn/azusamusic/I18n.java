package id.web.ariardn.azusamusic;

import java.util.HashMap;
import java.util.Map;

/** Kamus ID/EN untuk label utama. Bahasa default Indonesia. */
public final class I18n {
    public static String lang = "id";
    private static final Map<String, String[]> M = new HashMap<String, String[]>();

    private static void p(String k, String id, String en) { M.put(k, new String[]{id, en}); }

    static {
        p("home", "Beranda", "Home");
        p("search", "Cari", "Search");
        p("charts", "Tangga Lagu", "Charts");
        p("library", "Library Kamu", "Your Library");
        p("settings", "Pengaturan", "Settings");
        p("loading", "Memuat…", "Loading…");
        p("retry", "Coba lagi", "Try again");
        p("error", "Terjadi kesalahan. Coba lagi.", "Something went wrong. Try again.");
        p("search_hint", "Mau putar apa?", "What do you want to play?");
        p("explore_all", "Jelajahi semua", "Explore all");
        p("recent_searches", "Pencarian terakhir", "Recent searches");
        p("all", "Semua", "All");
        p("songs", "Lagu", "Songs");
        p("videos", "Video", "Videos");
        p("albums", "Album", "Albums");
        p("artists", "Artis", "Artists");
        p("playlists", "Playlist", "Playlists");
        p("top_result", "Hasil teratas", "Top result");
        p("play", "Putar", "Play");
        p("shuffle", "Acak", "Shuffle");
        p("save", "Simpan", "Save");
        p("saved", "Tersimpan", "Saved");
        p("liked_songs", "Lagu Disukai", "Liked Songs");
        p("your_playlists", "Playlist kamu", "Your playlists");
        p("recently_played", "Baru diputar", "Recently played");
        p("mix_for_you", "Mix buat kamu", "Mix for you");
        p("play_again", "Putar lagi", "Play again");
        p("because_you_listen", "Karena kamu dengar ", "Because you listen to ");
        p("favorites", "Favorit", "Favorites");
        p("history", "Riwayat", "History");
        p("stats", "Statistik", "Stats");
        p("new_playlist", "Playlist baru", "New playlist");
        p("import_link", "Impor dari link", "Import from link");
        p("backup", "Cadangkan", "Back up");
        p("restore", "Pulihkan", "Restore");
        p("play_all", "Putar semua", "Play all");
        p("now_playing", "Sedang Diputar", "Now Playing");
        p("song_tab", "Lagu", "Song");
        p("lyrics", "Lirik", "Lyrics");
        p("queue", "Antrean", "Queue");
        p("related", "Terkait", "Related");
        p("sleep_timer", "Timer tidur", "Sleep timer");
        p("cancel", "Batal", "Cancel");
        p("favorite", "Favorit", "Favorite");
        p("more", "Lainnya", "More");
        p("download", "Unduh", "Download");
        p("share", "Bagikan", "Share");
        p("speed", "Kecepatan", "Speed");
        p("autoplay", "Autoplay", "Autoplay");
        p("quality", "Kualitas", "Quality");
        p("play_next", "Putar berikutnya", "Play next");
        p("add_to_queue", "Tambah ke antrean", "Add to queue");
        p("add_to_playlist", "Tambah ke playlist", "Add to playlist");
        p("go_to_artist", "Ke halaman artis", "Go to artist");
        p("already_in_queue", "Sudah ada di antrean", "Already in queue");
        p("added_to_queue", "Ditambahkan ke antrean", "Added to queue");
        p("will_play_next", "Akan diputar berikutnya", "Will play next");
        p("account", "Akun", "Account");
        p("appearance", "Tampilan", "Appearance");
        p("theme", "Tema", "Theme");
        p("dark", "Gelap", "Dark");
        p("light", "Terang", "Light");
        p("theme_color", "Warna tema", "Theme color");
        p("language", "Bahasa", "Language");
        p("data", "Data", "Data");
        p("playback", "Pemutaran", "Playback");
        p("about", "Tentang", "About");
        p("logout", "Keluar", "Log out");
        p("delete_account", "Hapus akun", "Delete account");
        p("change_name", "Ubah nama", "Change name");
        p("save_name", "Simpan nama", "Save name");
        p("clear_history", "Hapus riwayat putar", "Clear play history");
        p("version", "Versi 1.0.0", "Version 1.0.0");
        p("login_title", "Masuk ke Azusa", "Log in to Azusa");
        p("login_sub", "Playlist, lagu favorit, dan rekomendasi personalmu tersimpan di akun Azusa.",
                "Your playlists, favorite songs, and personal recommendations are saved in your Azusa account.");
        p("continue_google", "Lanjut dengan Google", "Continue with Google");
        p("or", "atau", "or");
        p("email", "Email", "Email");
        p("password", "Password", "Password");
        p("display_name", "Nama tampilan", "Display name");
        p("login", "Masuk", "Log in");
        p("register", "Daftar", "Sign up");
        p("forgot_password", "Lupa password?", "Forgot password?");
        p("no_account", "Belum punya akun? Daftar", "Don't have an account? Sign up");
        p("have_account", "Sudah punya akun? Masuk", "Already have an account? Log in");
        p("check_email", "Cek email kamu untuk konfirmasi akun, lalu masuk.",
                "Check your email to confirm your account, then log in.");
        p("reset_sent", "Link reset password dikirim ke email kamu.",
                "A password reset link was sent to your email.");
        p("rename", "Ganti nama", "Rename");
        p("delete", "Hapus", "Delete");
        p("create", "Buat", "Create");
        p("playlist_name", "Nama playlist", "Playlist name");
        p("total_plays", "Total putaran", "Total plays");
        p("minutes_listened", "Menit didengar", "Minutes listened");
        p("unique_songs", "Lagu unik", "Unique songs");
        p("top_artists", "Artis teratas", "Top artists");
        p("most_played", "Paling sering diputar", "Most played");
        p("empty_here", "Belum ada apa-apa di sini.", "Nothing here yet.");
        p("no_lyrics", "Lirik belum tersedia untuk lagu ini.", "Lyrics aren't available for this song yet.");
        p("your_queue", "Antrean kamu", "Your queue");
        p("up_next_radio", "Berikutnya dari radio", "Up next from radio");
        p("clear_queue", "Bersihkan antrean", "Clear queue");
        p("confirm_again", "Klik sekali lagi untuk konfirmasi", "Tap once more to confirm");
        p("saved_toast", "Tersimpan", "Saved");
        p("removed_toast", "Dihapus", "Removed");
        p("downloading", "Mengunduh…", "Downloading…");
        p("download_done", "Unduhan selesai, cek folder Downloads.", "Download finished, check your Downloads folder.");
        p("importing", "Mencocokkan lagu…", "Matching songs…");
        p("import_hint", "Tempel link Spotify / YouTube Music", "Paste a Spotify / YouTube Music link");
        p("import_action", "Impor", "Import");
        p("battery_guide", "Panduan baterai (Infinix/XOS)", "Battery guide (Infinix/XOS)");
        p("open_app_settings", "Buka pengaturan aplikasi", "Open app settings");
        p("request_battery", "Minta pengecualian baterai", "Request battery exemption");
        p("good_morning", "Selamat pagi", "Good morning");
        p("good_afternoon", "Selamat siang", "Good afternoon");
        p("good_evening", "Selamat malam", "Good evening");
        p("show_all", "Tampilkan semua", "Show all");
        p("songs_count_suffix", " lagu", " songs");
    }

    private I18n() {}

    public static String t(String key) {
        String[] v = M.get(key);
        if (v == null) return key;
        return "en".equals(lang) ? v[1] : v[0];
    }
}
