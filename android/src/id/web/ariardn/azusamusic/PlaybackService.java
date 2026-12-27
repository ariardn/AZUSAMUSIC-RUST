package id.web.ariardn.azusamusic;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/**
 * Foreground service mediaPlayback: menjaga proses tetap hidup saat layar
 * mati dan menampilkan notifikasi media. startForeground() dipanggil segera
 * di onCreate (batas ±5 detik Android), sebelum kerja lain apa pun.
 *
 * WakeLock + WifiLock hanya dipegang selama benar-benar playing:
 * PlayerEngine memanggil setPlaying() mengikuti state pemutaran, supaya
 * pause lama tidak menguras baterai.
 */
public class PlaybackService extends Service {

    private static final String TAG = "AzusaService";
    /** Pengaman bila setPlaying(false) terlewat: lock lepas sendiri. */
    private static final long WAKE_LOCK_TIMEOUT_MS = 6L * 60 * 60 * 1000;

    private static volatile PlaybackService instance;
    private static volatile boolean running = false;
    private static volatile boolean pendingPlaying = false;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private boolean locksHeld = false;

    /** Naikkan foreground service. Panggil dari aksi user (tekan play). */
    public static void start(Context context) {
        Intent intent = new Intent(context, PlaybackService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception e) {
            // Mis. ForegroundServiceStartNotAllowedException bila dipanggil
            // dari background; pemutaran tetap dicoba tanpa FGS.
            Log.w(TAG, "startForegroundService gagal", e);
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, PlaybackService.class));
        } catch (Exception e) {
            Log.w(TAG, "stopService gagal", e);
        }
    }

    public static boolean isRunning() {
        return running;
    }

    /**
     * Ikuti state playing untuk WakeLock/WifiLock. Aman dipanggil sebelum
     * service naik: state disimpan dan diterapkan di onCreate/onStartCommand.
     */
    public static void setPlaying(Context context, boolean playing) {
        pendingPlaying = playing;
        PlaybackService service = instance;
        if (service != null) {
            service.applyLocks(playing);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        running = true;
        PlayerEngine.ensureNotificationChannel(this);
        Notification notification = PlayerEngine.get(this).buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(PlayerEngine.NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(PlayerEngine.NOTIFICATION_ID, notification);
        }

        PowerManager powerManager =
                (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager != null) {
            wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "AzusaMusic:playback");
            wakeLock.setReferenceCounted(false);
        }
        WifiManager wifiManager = (WifiManager)
                getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifiManager != null) {
            int mode = Build.VERSION.SDK_INT >= 29
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL;
            wifiLock = wifiManager.createWifiLock(mode, "AzusaMusic:wifi");
            wifiLock.setReferenceCounted(false);
        }
        applyLocks(pendingPlaying);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Sudah foreground sejak onCreate; terapkan state lock terakhir.
        applyLocks(pendingPlaying);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        applyLocks(false);
        pendingPlaying = false;
        running = false;
        if (instance == this) {
            instance = null;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private synchronized void applyLocks(boolean playing) {
        if (playing == locksHeld) {
            if (playing && wakeLock != null && !wakeLock.isHeld()) {
                // Timeout pengaman habis di tengah antrean panjang: pegang lagi.
                wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
            }
            return;
        }
        locksHeld = playing;
        try {
            if (playing) {
                if (wakeLock != null && !wakeLock.isHeld()) {
                    wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
                }
                if (wifiLock != null && !wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
            } else {
                if (wakeLock != null && wakeLock.isHeld()) {
                    wakeLock.release();
                }
                if (wifiLock != null && wifiLock.isHeld()) {
                    wifiLock.release();
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "applyLocks(" + playing + ")", e);
        }
    }
}
