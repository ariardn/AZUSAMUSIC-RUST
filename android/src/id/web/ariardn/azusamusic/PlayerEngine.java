package id.web.ariardn.azusamusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Mesin pemutaran Azusa: MediaPlayer + MediaSession framework + notifikasi
 * media + audio focus + SponsorBlock skip.
 *
 * Antrean (next/prev/repeat/shuffle/sleep timer) milik UI: engine hanya
 * memberi tahu lewat Listener.onNextRequested()/onPrevRequested()/
 * onTrackEnded(). Semua method publik aman dipanggil dari thread mana pun;
 * mutasi state selalu dijalankan di main thread.
 *
 * Urutan penting Android 14/15 (lihat RESEARCH.md §3): saat play() ditekan
 * user, PlaybackService (foreground service mediaPlayback) dinaikkan SEBELUM
 * resolve stream, baru audio focus diminta, baru MediaPlayer start.
 */
public final class PlayerEngine {

    private static final String TAG = "AzusaPlayer";
    public static final String ACTION_MEDIA =
            "id.web.ariardn.azusamusic.MEDIA_ACTION";
    public static final String EXTRA_CMD = "cmd";
    public static final String CHANNEL_ID = "azusa_playback";
    public static final int NOTIFICATION_ID = 1001;

    public interface Listener {
        void onStateChanged();

        void onTrackEnded();

        void onError(String message);

        void onNextRequested();

        void onPrevRequested();
    }

    private static PlayerEngine instance;

    public static synchronized PlayerEngine get(Context context) {
        if (instance == null) {
            instance = new PlayerEngine(context.getApplicationContext());
        }
        return instance;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audioManager;
    private final MediaSession session;
    private final ExecutorService coverExecutor = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> coverCache =
            new LruCache<String, Bitmap>(8 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount() / 1024;
                }
            };

    private Listener listener;
    private MediaPlayer player;
    private int generation = 0;
    private boolean prepared = false;
    private boolean completed = false;
    private boolean wantPlaying = false;
    private boolean resumeOnFocusGain = false;
    private Object audioFocusRequest; // AudioFocusRequest, API 26+ saja

    private String currentVideoId;
    private String currentTitle;
    private String currentArtist;
    private String currentCoverUrl;
    private String currentLocalUri;
    private String queueInfo;
    private Bitmap coverBitmap;

    private float speed = 1.0f;
    private float volume = 1.0f;
    private boolean sponsorBlockEnabled = false;
    private boolean highQuality = false;
    private long pendingSeekMs = -1;
    // Timing ketuk -> bunyi (log AzusaPlayer "timing ...") + retry force.
    private long playTapMs = 0;
    private long resolveDoneMs = 0;
    private boolean retriedForce = false;
    private final java.util.Set<String> prefetching =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    // Prefetch ditahan sampai lagu sekarang prepared: resolve lagu
    // berikutnya tidak boleh berebut jaringan dengan lagu yang sedang
    // ditunggu bunyinya.
    private String pendingPrefetchVideoId;
    // Token resolve berjalan: tap lagu lain membatalkannya di core
    // (streamCancel) supaya balapan client lama berhenti, bukan
    // berebut jaringan dengan lagu baru.
    private String resolveToken;
    private boolean warmed = false;
    private final List<double[]> sponsorSegments = new ArrayList<double[]>();
    private boolean sponsorSegmentsLoaded = false;

    private int tickerCount = 0;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (player == null) {
                return;
            }
            tickerCount++;
            checkSponsorBlockSkip();
            if (tickerCount % 2 == 0) {
                // Update PlaybackState (posisi) tiap ±1 detik saat ada lagu.
                updatePlaybackState();
            }
            main.postDelayed(this, 500);
        }
    };

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int focusChange) {
                    if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                        resumeOnFocusGain = false;
                        pauseInternal();
                    } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                            || focusChange
                            == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                        // Duck tidak dipakai: pause, lanjut lagi saat focus balik.
                        if (isPlaying()) {
                            resumeOnFocusGain = true;
                            pauseInternal();
                        }
                    } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
                        if (resumeOnFocusGain) {
                            resumeOnFocusGain = false;
                            resume();
                        }
                    }
                }
            };

    private PlayerEngine(Context appContext) {
        this.ctx = appContext;
        this.audioManager =
                (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        this.session = new MediaSession(ctx, "AzusaMusic");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                resume();
            }

            @Override
            public void onPause() {
                pause();
            }

            @Override
            public void onSkipToNext() {
                requestNext();
            }

            @Override
            public void onSkipToPrevious() {
                requestPrev();
            }

            @Override
            public void onSeekTo(long pos) {
                seekTo(pos);
            }

            @Override
            public void onFastForward() {
                seekTo(positionMs() + 10000);
            }

            @Override
            public void onRewind() {
                seekTo(positionMs() - 10000);
            }

            @Override
            public void onStop() {
                stop();
            }
        }, main);
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setActive(true);
        updateMetadata();
        updatePlaybackState();
    }

    // ------------------------------------------------------------------ API

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /**
     * Putar lagu. Foreground service dinaikkan dulu (dari aksi user),
     * lalu stream di-resolve lewat Core di background, lalu MediaPlayer
     * prepareAsync dan start saat prepared.
     */
    public void play(final String videoId, final String title,
                     final String artist, final String coverUrl) {
        playInternal(videoId, title, artist, coverUrl, false, null);
    }

    /** Putar file hasil unduhan dari perangkat (tanpa resolve stream). */
    public void playLocal(final String localUri, final String videoId,
                          final String title, final String artist,
                          final String coverUrl) {
        playInternal(videoId, title, artist, coverUrl, false, localUri);
    }

    /** Sedang resolve/buffering lagu yang diminta bunyi. */
    public boolean isLoading() {
        return player != null && !prepared && wantPlaying;
    }

    /**
     * Panaskan visitorData + signatureTimestamp di core (background,
     * sekali per proses) saat aplikasi dibuka, dan persistensikan
     * snapshot-nya supaya restart berikutnya tap pertama tidak
     * membayar request visitorData lagi. Java hanya menyimpan string
     * snapshot; TTL/logika di core Rust.
     */
    public void warmStream() {
        // Panaskan BotGuard PO token di background (WebView
        // tersembunyi) supaya tap pertama tidak membayar init-nya.
        PoTokenManager.get(ctx).warm();
        if (warmed) return;
        warmed = true;
        JSONObject payload = new JSONObject();
        try {
            JSONObject vis = visitorSeed();
            if (vis != null) payload.put("visitor", vis);
        } catch (Exception ignored) {
        }
        Core.callAsync("streamWarm", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                persistVisitor(data);
                Log.i(TAG, "streamWarm ok");
            }
            @Override public void onError(String message) {
                warmed = false;
            }
        });
    }

    private JSONObject visitorSeed() {
        try {
            String raw = ctx.getSharedPreferences("azusa", Context.MODE_PRIVATE)
                    .getString("visitor", "");
            return raw == null || raw.isEmpty() ? null : new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    private void persistVisitor(JSONObject snapshot) {
        if (snapshot == null || snapshot.length() == 0) return;
        SharedPreferences.Editor e =
                ctx.getSharedPreferences("azusa", Context.MODE_PRIVATE).edit();
        e.putString("visitor", snapshot.toString());
        e.apply();
    }

    private void putVisitorSeed(JSONObject payload) {
        try {
            JSONObject vis = visitorSeed();
            if (vis != null) payload.put("visitor", vis);
        } catch (Exception ignored) {
        }
        // Token sesi untuk fallback proxy server Azusa (core hanya
        // memakainya bila resolve langsung kena LOGIN_REQUIRED;
        // proxy mewajibkan JWT Supabase user yang login).
        try {
            String raw = ctx.getSharedPreferences("azusa", Context.MODE_PRIVATE)
                    .getString("session", "");
            if (raw != null && !raw.isEmpty()) {
                String token = new JSONObject(raw).optString("accessToken", "");
                if (!token.isEmpty()) payload.put("accessToken", token);
            }
        } catch (Exception ignored) {
        }
    }

    /** Tanam hasil PO token (atau error tahapnya) ke payload stream. */
    private void putPo(JSONObject payload, JSONObject pot, String error) {
        try {
            if (pot != null) {
                payload.put("poTokenPlayer", pot.optString("player"));
                payload.put("poTokenStream", pot.optString("stream"));
                payload.put("poVisitorData", pot.optString("visitorData"));
            } else if (error != null && !error.isEmpty()) {
                payload.put("poError", error);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Panaskan cache URL stream core untuk lagu berikutnya (resolve di
     * background, hasil dibuang — core menyimpan URL-nya). Saat lagu itu
     * benar-benar diputar, resolve tinggal membaca cache (~0 ms).
     */
    public void prefetch(final String videoId) {
        if (videoId == null || videoId.isEmpty() || videoId.equals(currentVideoId)) {
            return;
        }
        if (player != null && !prepared && wantPlaying) {
            pendingPrefetchVideoId = videoId;
            return;
        }
        prefetchNow(videoId);
    }

    private void prefetchNow(final String videoId) {
        if (!prefetching.add(videoId)) return;
        JSONObject payload = new JSONObject();
        try {
            payload.put("videoId", videoId);
            payload.put("hq", highQuality);
        } catch (Exception ignored) {
        }
        putVisitorSeed(payload);
        PoTokenManager.get(ctx).request(videoId, new PoTokenManager.Callback() {
            @Override public void onResult(JSONObject pot, String error) {
                putPo(payload, pot, error);
                Core.callAsync("stream", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                prefetching.remove(videoId);
                persistVisitor(data.optJSONObject("_visitor"));
                Log.i(TAG, "prefetch ok " + videoId
                        + " cached=" + data.optBoolean("cached"));
            }
            @Override public void onError(String message) {
                prefetching.remove(videoId);
            }
                });
            }
        });
    }

    /** Buang URL stream lagu ini dari cache core (URL ditolak player). */
    private void forgetCachedStream(final String videoId) {
        if (videoId == null) return;
        JSONObject payload = new JSONObject();
        try { payload.put("videoId", videoId); } catch (Exception ignored) {}
        Core.callAsync("streamForget", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {}
            @Override public void onError(String message) {}
        });
    }

    private void playInternal(final String videoId, final String title,
                              final String artist, final String coverUrl,
                              final boolean force, final String localUri) {
        if (!onMainThread()) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    playInternal(videoId, title, artist, coverUrl, force, localUri);
                }
            });
            return;
        }
        // Dedupe: tap lagu yang sama saat masih loading tidak memulai
        // resolve baru (dulu tiap tap = resolve paralel baru yang
        // berebut jaringan, makin dipencet makin lama).
        if (!force && videoId != null && videoId.equals(currentVideoId)
                && isLoading()) {
            notifyStateChanged();
            return;
        }
        // Batalkan resolve lagu sebelumnya di core.
        if (resolveToken != null && isLoading()) {
            JSONObject cancel = new JSONObject();
            try { cancel.put("cancelToken", resolveToken); } catch (Exception ignored) {}
            Core.callAsync("streamCancel", cancel, new Core.Callback() {
                @Override public void onOk(JSONObject data) {}
                @Override public void onError(String message) {}
            });
        }
        if (!force) {
            playTapMs = SystemClock.uptimeMillis();
            retriedForce = false;
        }
        final int gen = ++generation;
        resolveToken = "g" + gen + "-" + SystemClock.uptimeMillis();
        currentVideoId = videoId;
        currentLocalUri = localUri;
        currentTitle = title;
        currentArtist = artist;
        currentCoverUrl = coverUrl;
        prepared = false;
        completed = false;
        wantPlaying = true;
        resumeOnFocusGain = false;
        sponsorSegments.clear();
        sponsorSegmentsLoaded = false;
        coverBitmap = coverUrl != null ? coverCache.get(coverUrl) : null;

        releasePlayer();
        player = new MediaPlayer();
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        player.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
        player.setVolume(volume, volume);
        player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                if (gen != generation || mp != player) {
                    return;
                }
                prepared = true;
                if (pendingPrefetchVideoId != null) {
                    String pending = pendingPrefetchVideoId;
                    pendingPrefetchVideoId = null;
                    prefetchNow(pending);
                }
                if (pendingSeekMs > 0) {
                    try { mp.seekTo((int) pendingSeekMs); } catch (Exception ignored) {}
                    pendingSeekMs = -1;
                }
                if (!wantPlaying) {
                    // User menekan pause saat masih resolve/buffering.
                    PlaybackService.setPlaying(ctx, false);
                    updateMetadata();
                    updatePlaybackState();
                    refreshNotification();
                    notifyStateChanged();
                    return;
                }
                Log.i(TAG, "timing preparedMs="
                        + (SystemClock.uptimeMillis() - playTapMs)
                        + " prepareMs=" + (resolveDoneMs > 0
                                ? SystemClock.uptimeMillis() - resolveDoneMs : -1)
                        + " force=" + force);
                applySpeed();
                requestAudioFocus();
                try {
                    mp.start();
                } catch (IllegalStateException e) {
                    fail(gen, "Gagal memulai pemutaran. Coba lagi ya.");
                    return;
                }
                PlaybackService.setPlaying(ctx, true);
                updateMetadata();
                updatePlaybackState();
                refreshNotification();
                notifyStateChanged();
                // SponsorBlock menyusul sesudah bunyi, tidak berebut
                // jaringan dengan resolve/prepare.
                if (sponsorBlockEnabled && currentLocalUri == null) {
                    fetchSponsorSegments(gen, videoId);
                }
            }
        });
        player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                if (gen != generation || mp != player) {
                    return;
                }
                completed = true;
                wantPlaying = false;
                PlaybackService.setPlaying(ctx, false);
                updatePlaybackState();
                refreshNotification();
                notifyStateChanged();
                if (listener != null) {
                    try {
                        listener.onTrackEnded();
                    } catch (Exception e) {
                        Log.w(TAG, "listener onTrackEnded", e);
                    }
                }
            }
        });
        player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                if (gen == generation && mp == player) {
                    Log.w(TAG, "MediaPlayer error what=" + what + " extra=" + extra);
                    // Player menolak URL: buang dari cache core supaya
                    // tidak disajikan lagi, lalu retry sekali dengan
                    // force (resolve baru, client lain dulu, probe penuh).
                    if (currentLocalUri != null) {
                        fail(gen, "File unduhan tidak bisa diputar (mungkin rusak atau terhapus).");
                        return true;
                    }
                    forgetCachedStream(currentVideoId);
                    if (!prepared && !retriedForce && wantPlaying) {
                        retriedForce = true;
                        Log.i(TAG, "timing retry force sesudah player error");
                        playInternal(currentVideoId, currentTitle,
                                currentArtist, currentCoverUrl, true, null);
                        return true;
                    }
                    fail(gen, "Lagu gagal diputar. Periksa koneksi lalu coba lagi.");
                }
                return true;
            }
        });

        // 1) FGS naik SEBELUM resolve/network (aturan Android 14/15).
        PlaybackService.start(ctx);
        updateMetadata();
        updatePlaybackState();
        refreshNotification();
        notifyStateChanged();
        startTicker();
        downloadCover(coverUrl);

        // 2a) File lokal: langsung setDataSource, tanpa jaringan.
        if (localUri != null) {
            try {
                player.setDataSource(ctx, Uri.parse(localUri));
                player.prepareAsync();
            } catch (Exception e) {
                Log.w(TAG, "setDataSource lokal", e);
                fail(gen, "File unduhan tidak bisa dibuka (mungkin terhapus).");
            }
            return;
        }

        // 2) Resolve stream di background lewat core Rust.
        JSONObject payload = new JSONObject();
        try {
            payload.put("videoId", videoId);
            payload.put("video_id", videoId);
            payload.put("hq", highQuality);
            if (force) payload.put("force", true);
            payload.put("cancelToken", resolveToken);
        } catch (Exception ignored) {
        }
        putVisitorSeed(payload);
        // PO token dulu (warm di background; timeout -> lanjut tanpa
        // token, proxy tetap fallback di core).
        PoTokenManager.get(ctx).request(videoId, new PoTokenManager.Callback() {
            @Override public void onResult(JSONObject pot, String error) {
                if (gen != generation) return;
                putPo(payload, pot, error);
                Core.callAsync("stream", payload, new Core.Callback() {
            @Override
            public void onOk(JSONObject data) {
                if (gen != generation || player == null) {
                    return; // lagu sudah diganti user
                }
                resolveDoneMs = SystemClock.uptimeMillis();
                persistVisitor(data.optJSONObject("_visitor"));
                JSONObject timing = data.optJSONObject("_timing");
                Log.i(TAG, "timing tapToUrlMs=" + (resolveDoneMs - playTapMs)
                        + " resolveMs=" + (timing == null ? -1
                                : timing.optLong("resolveMs", -1))
                        + " probeMs=" + (timing == null ? -1
                                : timing.optLong("probeMs", -1))
                        + " cached=" + data.optBoolean("cached")
                        + " client=" + data.optString("client"));
                String url = firstNonEmpty(data, "url", "streamUrl", "stream_url");
                if (url == null) {
                    fail(gen, "Stream lagu tidak ditemukan. Coba lagu lain ya.");
                    return;
                }
                Map<String, String> headers = new HashMap<String, String>();
                JSONObject headerObj = data.optJSONObject("headers");
                if (headerObj != null) {
                    Iterator<String> keys = headerObj.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        String value = headerObj.optString(key, "");
                        if (value.length() > 0) {
                            headers.put(key, value);
                        }
                    }
                }
                String userAgent = firstNonEmpty(data,
                        "userAgent", "user_agent", "ua");
                if (userAgent != null && !headers.containsKey("User-Agent")) {
                    headers.put("User-Agent", userAgent);
                }
                try {
                    player.setDataSource(ctx, Uri.parse(url), headers);
                    player.prepareAsync();
                } catch (Exception e) {
                    Log.w(TAG, "setDataSource/prepareAsync", e);
                    forgetCachedStream(videoId);
                    if (!retriedForce && wantPlaying) {
                        retriedForce = true;
                        playInternal(videoId, title, artist, coverUrl, true, null);
                    } else {
                        fail(gen, "Lagu gagal diputar. Periksa koneksi lalu coba lagi.");
                    }
                }
            }

            @Override
            public void onError(String message) {
                if (gen != generation) {
                    return;
                }
                // Resolve gagal (mis. probe semua client ditolak):
                // retry sekali dengan force + visitorData segar
                // sebelum menyerah ke user.
                if (!retriedForce && wantPlaying) {
                    retriedForce = true;
                    Log.i(TAG, "timing retry force sesudah resolve error: "
                            + message);
                    ctx.getSharedPreferences("azusa", Context.MODE_PRIVATE)
                            .edit().remove("visitor").apply();
                    playInternal(videoId, title, artist, coverUrl, true, null);
                    return;
                }
                fail(gen, friendlyError(message));
            }
                });
            }
        });

    }

    /** Putar ulang dari posisi tertentu (mis. ganti kualitas stream). */
    public void playAt(final String videoId, final String title,
                       final String artist, final String coverUrl,
                       final long startMs, final boolean autoPlay) {
        if (!onMainThread()) {
            main.post(new Runnable() {
                @Override public void run() {
                    playAt(videoId, title, artist, coverUrl, startMs, autoPlay);
                }
            });
            return;
        }
        pendingSeekMs = startMs > 0 ? startMs : -1;
        play(videoId, title, artist, coverUrl);
        if (!autoPlay) wantPlaying = false;
    }

    public void pause() {
        if (!onMainThread()) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    pause();
                }
            });
            return;
        }
        resumeOnFocusGain = false;
        pauseInternal();
    }

    private void pauseInternal() {
        wantPlaying = false;
        if (player != null && prepared) {
            try {
                if (player.isPlaying()) {
                    player.pause();
                }
            } catch (IllegalStateException ignored) {
            }
        }
        PlaybackService.setPlaying(ctx, false);
        updatePlaybackState();
        refreshNotification();
        notifyStateChanged();
    }

    public void resume() {
        if (!onMainThread()) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    resume();
                }
            });
            return;
        }
        if (player == null) {
            // Setelah stop/error: resolve ulang lagu terakhir.
            if (currentLocalUri != null) {
                playLocal(currentLocalUri, currentVideoId, currentTitle,
                        currentArtist, currentCoverUrl);
            } else if (currentVideoId != null) {
                play(currentVideoId, currentTitle, currentArtist, currentCoverUrl);
            }
            return;
        }
        wantPlaying = true;
        if (!prepared) {
            return; // masih resolve/buffering; akan start saat prepared
        }
        PlaybackService.start(ctx);
        requestAudioFocus();
        try {
            if (completed) {
                player.seekTo(0);
                completed = false;
            }
            applySpeed();
            player.start();
        } catch (IllegalStateException e) {
            fail(generation, "Gagal melanjutkan pemutaran. Coba lagi ya.");
            return;
        }
        PlaybackService.setPlaying(ctx, true);
        startTicker();
        updatePlaybackState();
        refreshNotification();
        notifyStateChanged();
    }

    public void toggle() {
        if (isPlaying() || (player != null && !prepared && wantPlaying)) {
            pause();
        } else {
            resume();
        }
    }

    public void stop() {
        if (!onMainThread()) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    stop();
                }
            });
            return;
        }
        generation++;
        resumeOnFocusGain = false;
        wantPlaying = false;
        prepared = false;
        completed = false;
        wantPlaying = false;
        releasePlayer();
        abandonAudioFocus();
        PlaybackService.setPlaying(ctx, false);
        PlaybackService.stop(ctx);
        updatePlaybackState();
        notifyStateChanged();
    }

    public void seekTo(final long ms) {
        if (!onMainThread()) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    seekTo(ms);
                }
            });
            return;
        }
        if (player == null || !prepared) {
            return;
        }
        long target = Math.max(0, ms);
        long duration = durationMs();
        if (duration > 0) {
            target = Math.min(target, duration);
        }
        try {
            player.seekTo((int) target);
            if (completed && target < duration) {
                completed = false;
            }
        } catch (IllegalStateException ignored) {
        }
        updatePlaybackState();
        notifyStateChanged();
    }

    public long positionMs() {
        if (player == null || !prepared) {
            return 0;
        }
        try {
            return Math.max(0, player.getCurrentPosition());
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    public long durationMs() {
        if (player == null || !prepared) {
            return 0;
        }
        try {
            return Math.max(0, player.getDuration());
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    public boolean isPlaying() {
        if (player == null) {
            return false;
        }
        try {
            return player.isPlaying();
        } catch (IllegalStateException e) {
            return false;
        }
    }

    public boolean isPrepared() {
        return prepared && player != null;
    }

    public void setSpeed(float speed) {
        if (speed <= 0) {
            return;
        }
        this.speed = speed;
        // Terapkan langsung hanya saat playing; saat paused diterapkan di
        // resume() (setPlaybackParams saat paused bisa membangunkan player
        // di sebagian perangkat).
        if (isPlaying()) {
            applySpeed();
            updatePlaybackState();
        }
    }

    public float speed() {
        return speed;
    }

    public void setVolume(float volume) {
        this.volume = Math.max(0f, Math.min(1f, volume));
        if (player != null) {
            try {
                player.setVolume(this.volume, this.volume);
            } catch (IllegalStateException ignored) {
            }
        }
    }

    public void setSponsorBlockEnabled(final boolean enabled) {
        if (!onMainThread()) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    setSponsorBlockEnabled(enabled);
                }
            });
            return;
        }
        sponsorBlockEnabled = enabled;
        if (enabled && !sponsorSegmentsLoaded && currentVideoId != null
                && player != null) {
            fetchSponsorSegments(generation, currentVideoId);
        }
    }

    /** Kualitas stream: true = Maks (audio/mp4 bitrate tertinggi), false = YouTube Music. */
    public void setHighQuality(boolean highQuality) {
        this.highQuality = highQuality;
    }

    public boolean highQuality() {
        return highQuality;
    }

    public String currentVideoId() {
        return currentVideoId;
    }

    public String currentTitle() {
        return currentTitle;
    }

    public String currentArtist() {
        return currentArtist;
    }

    public String currentCoverUrl() {
        return currentCoverUrl;
    }

    /** Label konteks antrean (mis. nama playlist) untuk subtext notifikasi. */
    public void setQueueInfo(String contextLabel) {
        queueInfo = contextLabel;
        updateMetadata();
        refreshNotification();
    }

    // ------------------------------------------------------------ Notifikasi

    public static void ensureNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Pemutaran Azusa", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Kontrol pemutaran Azusa Music");
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    /** Notifikasi media; dipakai PlaybackService untuk startForeground. */
    public Notification buildNotification() {
        ensureNotificationChannel(ctx);
        boolean playing = isPlaying();
        String title = currentTitle != null && currentTitle.length() > 0
                ? currentTitle : "Azusa Music";
        String artist = currentArtist != null ? currentArtist : "";

        Intent openIntent = new Intent(ctx, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                ctx, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
        builder.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(artist)
                .setContentIntent(contentIntent)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_LOW);
        if (queueInfo != null && queueInfo.length() > 0) {
            builder.setSubText(queueInfo);
        }
        if (coverBitmap != null) {
            builder.setLargeIcon(coverBitmap);
        }
        builder.addAction(new Notification.Action.Builder(
                Icon.createWithResource(ctx, android.R.drawable.ic_media_previous),
                "Sebelumnya",
                mediaActionIntent("prev", 1)).build());
        builder.addAction(new Notification.Action.Builder(
                Icon.createWithResource(ctx, playing
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play),
                playing ? "Jeda" : "Putar",
                mediaActionIntent("play_pause", 2)).build());
        builder.addAction(new Notification.Action.Builder(
                Icon.createWithResource(ctx, android.R.drawable.ic_media_next),
                "Berikutnya",
                mediaActionIntent("next", 3)).build());
        builder.setStyle(new Notification.MediaStyle()
                .setMediaSession(session.getSessionToken())
                .setShowActionsInCompactView(0, 1, 2));
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(
                    Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    /** Perbarui notifikasi bila foreground service sedang jalan. */
    public void refreshNotification() {
        if (!PlaybackService.isRunning()) {
            return;
        }
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIFICATION_ID, buildNotification());
            } catch (Exception e) {
                Log.w(TAG, "notify", e);
            }
        }
    }

    private PendingIntent mediaActionIntent(String cmd, int requestCode) {
        Intent intent = new Intent(ACTION_MEDIA);
        intent.setPackage(ctx.getPackageName());
        intent.putExtra(EXTRA_CMD, cmd);
        return PendingIntent.getBroadcast(ctx, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Penerima aksi tombol notifikasi (dideklarasikan di manifest). */
    public static class MediaActionReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_MEDIA.equals(intent.getAction())) {
                return;
            }
            String cmd = intent.getStringExtra(EXTRA_CMD);
            if (cmd == null) {
                return;
            }
            PlayerEngine engine = PlayerEngine.get(context);
            if ("play_pause".equals(cmd)) {
                engine.toggle();
            } else if ("play".equals(cmd)) {
                engine.resume();
            } else if ("pause".equals(cmd)) {
                engine.pause();
            } else if ("next".equals(cmd)) {
                engine.requestNext();
            } else if ("prev".equals(cmd)) {
                engine.requestPrev();
            } else if ("stop".equals(cmd)) {
                engine.stop();
            }
        }
    }

    // --------------------------------------------------------------- Internal

    private void requestNext() {
        if (listener != null) {
            try {
                listener.onNextRequested();
            } catch (Exception e) {
                Log.w(TAG, "listener onNextRequested", e);
            }
        }
    }

    private void requestPrev() {
        if (listener != null) {
            try {
                listener.onPrevRequested();
            } catch (Exception e) {
                Log.w(TAG, "listener onPrevRequested", e);
            }
        }
    }

    private void fail(int gen, String message) {
        if (gen != generation) {
            return;
        }
        prepared = false;
        completed = false;
        releasePlayer();
        abandonAudioFocus();
        PlaybackService.setPlaying(ctx, false);
        updatePlaybackState();
        refreshNotification();
        notifyStateChanged();
        if (listener != null) {
            try {
                listener.onError(message);
            } catch (Exception e) {
                Log.w(TAG, "listener onError", e);
            }
        }
    }

    private String friendlyError(String message) {
        if (message == null || message.length() == 0) {
            return "Lagu gagal diputar. Periksa koneksi lalu coba lagi.";
        }
        return "Lagu gagal diputar: " + message;
    }

    private void releasePlayer() {
        main.removeCallbacks(ticker);
        if (player != null) {
            try {
                player.setOnPreparedListener(null);
                player.setOnCompletionListener(null);
                player.setOnErrorListener(null);
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private void startTicker() {
        main.removeCallbacks(ticker);
        tickerCount = 0;
        main.postDelayed(ticker, 500);
    }

    private void applySpeed() {
        if (player == null || !prepared) {
            return;
        }
        try {
            player.setPlaybackParams(
                    new PlaybackParams().setSpeed(speed).setPitch(1.0f));
        } catch (Exception e) {
            Log.w(TAG, "setPlaybackParams", e);
        }
    }

    private void requestAudioFocus() {
        if (audioManager == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                AudioFocusRequest request = new AudioFocusRequest.Builder(
                        AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setOnAudioFocusChangeListener(focusListener, main)
                        .build();
                audioFocusRequest = request;
                audioManager.requestAudioFocus(request);
            } else {
                audioManager.requestAudioFocus(focusListener,
                        AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
        } catch (Exception e) {
            Log.w(TAG, "requestAudioFocus", e);
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26 && audioFocusRequest != null) {
                audioManager.abandonAudioFocusRequest(
                        (AudioFocusRequest) audioFocusRequest);
                audioFocusRequest = null;
            } else if (Build.VERSION.SDK_INT < 26) {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Exception e) {
            Log.w(TAG, "abandonAudioFocus", e);
        }
    }

    private void updateMetadata() {
        MediaMetadata.Builder builder = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,
                        currentTitle != null ? currentTitle : "Azusa Music")
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE,
                        currentTitle != null ? currentTitle : "Azusa Music")
                .putString(MediaMetadata.METADATA_KEY_ARTIST,
                        currentArtist != null ? currentArtist : "")
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
                        currentArtist != null ? currentArtist : "")
                .putString(MediaMetadata.METADATA_KEY_ALBUM,
                        queueInfo != null && queueInfo.length() > 0
                                ? queueInfo : "Azusa Music");
        long duration = durationMs();
        if (duration > 0) {
            builder.putLong(MediaMetadata.METADATA_KEY_DURATION, duration);
        }
        if (coverBitmap != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, coverBitmap);
            builder.putBitmap(MediaMetadata.METADATA_KEY_ART, coverBitmap);
            builder.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, coverBitmap);
        }
        try {
            session.setMetadata(builder.build());
        } catch (Exception e) {
            Log.w(TAG, "setMetadata", e);
        }
    }

    private void updatePlaybackState() {
        boolean playing = isPlaying();
        int state;
        if (playing) {
            state = PlaybackState.STATE_PLAYING;
        } else if (prepared) {
            state = PlaybackState.STATE_PAUSED;
        } else if (player != null && currentVideoId != null) {
            state = PlaybackState.STATE_BUFFERING;
        } else {
            state = PlaybackState.STATE_STOPPED;
        }
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO
                | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_FAST_FORWARD
                | PlaybackState.ACTION_REWIND;
        try {
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, positionMs(), playing ? speed : 0f,
                            SystemClock.elapsedRealtime())
                    .build());
        } catch (Exception e) {
            Log.w(TAG, "setPlaybackState", e);
        }
    }

    private void notifyStateChanged() {
        if (listener != null) {
            try {
                listener.onStateChanged();
            } catch (Exception e) {
                Log.w(TAG, "listener onStateChanged", e);
            }
        }
    }

    private boolean onMainThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    private static String firstNonEmpty(JSONObject obj, String... keys) {
        for (String key : keys) {
            String value = obj.optString(key, "");
            if (value.length() > 0) {
                return value;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ SponsorBlock

    private void fetchSponsorSegments(final int gen, String videoId) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("videoId", videoId);
            payload.put("video_id", videoId);
        } catch (Exception ignored) {
        }
        Core.callAsync("sponsorblock", payload, new Core.Callback() {
            @Override
            public void onOk(JSONObject data) {
                if (gen != generation) {
                    return;
                }
                sponsorSegments.clear();
                JSONArray segments = data.optJSONArray("segments");
                if (segments == null) {
                    segments = data.optJSONArray("items");
                }
                if (segments != null) {
                    for (int i = 0; i < segments.length(); i++) {
                        double[] segment = parseSegment(segments.opt(i));
                        if (segment != null) {
                            sponsorSegments.add(segment);
                        }
                    }
                }
                sponsorSegmentsLoaded = true;
            }

            @Override
            public void onError(String message) {
                // 404/tidak ada segmen itu normal; abaikan.
                if (gen == generation) {
                    sponsorSegmentsLoaded = true;
                }
            }
        });
    }

    /** Terima bentuk {segment:[start,end]}, {start,end}, {startTime,endTime},
     * {start_time,end_time}, atau [start,end]. Satuan detik. */
    private static double[] parseSegment(Object raw) {
        double start = -1;
        double end = -1;
        if (raw instanceof JSONObject) {
            JSONObject obj = (JSONObject) raw;
            JSONArray pair = obj.optJSONArray("segment");
            if (pair != null && pair.length() >= 2) {
                start = pair.optDouble(0, -1);
                end = pair.optDouble(1, -1);
            } else {
                start = firstDouble(obj, "start", "startTime", "start_time");
                end = firstDouble(obj, "end", "endTime", "end_time");
            }
        } else if (raw instanceof JSONArray) {
            JSONArray pair = (JSONArray) raw;
            if (pair.length() >= 2) {
                start = pair.optDouble(0, -1);
                end = pair.optDouble(1, -1);
            }
        }
        if (start < 0 || end <= start) {
            return null;
        }
        return new double[]{start, end};
    }

    private static double firstDouble(JSONObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key)) {
                return obj.optDouble(key, -1);
            }
        }
        return -1;
    }

    private void checkSponsorBlockSkip() {
        if (!sponsorBlockEnabled || !prepared || !isPlaying()
                || sponsorSegments.isEmpty()) {
            return;
        }
        long pos = positionMs();
        for (double[] segment : sponsorSegments) {
            long startMs = (long) (segment[0] * 1000);
            long endMs = (long) (segment[1] * 1000);
            if (pos >= startMs && pos < endMs - 250) {
                Log.d(TAG, "SponsorBlock skip " + startMs + " -> " + endMs);
                seekTo(endMs + 50);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ Cover

    private void downloadCover(final String coverUrl) {
        if (coverUrl == null || coverUrl.length() == 0
                || coverCache.get(coverUrl) != null) {
            return;
        }
        coverExecutor.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bitmap = null;
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection)
                            new URL(coverUrl).openConnection();
                    connection.setConnectTimeout(10000);
                    connection.setReadTimeout(10000);
                    connection.setRequestProperty("User-Agent", "AzusaMusic/1.0");
                    InputStream in = connection.getInputStream();
                    try {
                        bitmap = BitmapFactory.decodeStream(in);
                    } finally {
                        in.close();
                    }
                } catch (Exception e) {
                    Log.w(TAG, "downloadCover", e);
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
                if (bitmap == null) {
                    return;
                }
                final Bitmap scaled = scaleDown(bitmap, 512);
                coverCache.put(coverUrl, scaled);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (coverUrl.equals(currentCoverUrl)) {
                            coverBitmap = scaled;
                            updateMetadata();
                            refreshNotification();
                            notifyStateChanged();
                        }
                    }
                });
            }
        });
    }

    private static Bitmap scaleDown(Bitmap bitmap, int maxSize) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width <= maxSize && height <= maxSize) {
            return bitmap;
        }
        float ratio = Math.min((float) maxSize / width, (float) maxSize / height);
        return Bitmap.createScaledBitmap(bitmap,
                Math.max(1, Math.round(width * ratio)),
                Math.max(1, Math.round(height * ratio)), true);
    }
}
