package id.web.ariardn.azusamusic;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Jembatan satu pintu ke core Rust (libazusa_core.so).
 *
 * Protokol: nativeCall(method, payloadJson) mengembalikan JSON string
 * {"ok":true,"data":{...}} atau {"ok":false,"error":"pesan"}.
 * Semua panggilan native bersifat blocking (network di sisi Rust),
 * jadi call() hanya boleh dari thread background; UI memakai callAsync().
 */
public final class Core {

    static {
        System.loadLibrary("azusa_core");
    }

    public static native String nativeCall(String method, String payloadJson);

    public interface Callback {
        void onOk(JSONObject data);

        void onError(String message);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final ExecutorService EXECUTOR =
            Executors.newCachedThreadPool(new ThreadFactory() {
                private int counter = 0;

                @Override
                public synchronized Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "azusa-core-" + (++counter));
                    t.setDaemon(true);
                    return t;
                }
            });

    private Core() {
    }

    /**
     * Panggilan sinkron. WAJIB dari thread background (blocking network).
     *
     * @return isi field "data" sebagai JSONObject. Bila data berupa array,
     * dibungkus {"items":[...]}; bila primitif, {"value":...}; bila
     * null/tidak ada, JSONObject kosong.
     * @throws Exception dengan pesan error dari core bila ok=false,
     *                   atau bila respons tidak valid.
     */
    public static JSONObject call(String method, JSONObject payload) throws Exception {
        String payloadJson = payload == null ? "{}" : payload.toString();
        String raw = nativeCall(method, payloadJson);
        if (raw == null || raw.length() == 0) {
            throw new Exception("Core tidak memberi respons untuk '" + method + "'");
        }
        JSONObject envelope;
        try {
            envelope = new JSONObject(raw);
        } catch (Exception e) {
            throw new Exception("Respons core tidak valid untuk '" + method + "'");
        }
        if (!envelope.optBoolean("ok", false)) {
            String error = envelope.optString("error", "");
            if (error.length() == 0) {
                error = "Permintaan '" + method + "' gagal";
            }
            throw new Exception(error);
        }
        Object data = envelope.opt("data");
        if (data == null || data == JSONObject.NULL) {
            return new JSONObject();
        }
        if (data instanceof JSONObject) {
            return (JSONObject) data;
        }
        JSONObject wrapped = new JSONObject();
        if (data instanceof JSONArray) {
            wrapped.put("items", data);
        } else {
            wrapped.put("value", data);
        }
        return wrapped;
    }

    /**
     * Panggilan asinkron: jalan di executor background, callback selalu
     * dipanggil di main thread.
     */
    public static void callAsync(final String method, final JSONObject payload,
                                 final Callback callback) {
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject data = call(method, payload);
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (callback != null) {
                                callback.onOk(data);
                            }
                        }
                    });
                } catch (final Exception e) {
                    final String message = e.getMessage() != null
                            ? e.getMessage() : "Terjadi kesalahan";
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (callback != null) {
                                callback.onError(message);
                            }
                        }
                    });
                }
            }
        });
    }
}
