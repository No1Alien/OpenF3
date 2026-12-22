package dev.openf3.app.data;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight zero-dependency OpenStreetMap raster tile cache (memory + disk).
 * Respects OSM tile usage policy: identifying User-Agent, max 2 concurrent fetches, 30-day disk cache.
 */
public final class OsmTileCache {
    private static final String USER_AGENT = "OpenF3/0.1.0 (Android personal e-scooter companion; +https://openstreetmap.org)";
    private static final long MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000L;
    private static final long MAX_DISK_BYTES = 40L * 1024 * 1024L;
    private static final int MEM_CACHE_TILES = 72;

    private static volatile OsmTileCache instance;

    public static OsmTileCache get(Context ctx) {
        OsmTileCache inst = instance;
        if (inst == null) {
            synchronized (OsmTileCache.class) {
                inst = instance;
                if (inst == null) {
                    inst = new OsmTileCache(ctx.getApplicationContext());
                    instance = inst;
                }
            }
        }
        return inst;
    }

    private final File cacheDir;
    private final LruCache<String, Bitmap> memCache = new LruCache<>(MEM_CACHE_TILES);
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Long> failedUntil = new ConcurrentHashMap<>();
    private final ExecutorService diskExec = Executors.newSingleThreadExecutor();
    private final ExecutorService netExec = Executors.newFixedThreadPool(2);
    private volatile boolean pruned = false;

    private OsmTileCache(Context appCtx) {
        this.cacheDir = new File(appCtx.getCacheDir(), "osm_tiles");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
    }

    private static String key(int z, int x, int y) {
        return z + "/" + x + "/" + y;
    }

    /** Returns an already-decoded in-memory tile without triggering any I/O. */
    public Bitmap getFromMem(int z, int x, int y) {
        return memCache.get(key(z, x, y));
    }

    /**
     * Returns the tile bitmap immediately if in memory; otherwise loads asynchronously from disk
     * or tile.openstreetmap.org and invokes {@code onLoaded} (from a background thread) when ready.
     */
    public Bitmap getOrFetch(int z, int x, int y, Runnable onLoaded) {
        final String k = key(z, x, y);
        Bitmap bm = memCache.get(k);
        if (bm != null && !bm.isRecycled()) return bm;

        Long retryAfter = failedUntil.get(k);
        if (retryAfter != null && System.currentTimeMillis() < retryAfter) {
            return null;
        }
        if (!inFlight.add(k)) return null;

        final WeakReference<Runnable> cbRef = new WeakReference<>(onLoaded);
        diskExec.execute(() -> {
            File f = tileFile(z, x, y);
            long now = System.currentTimeMillis();
            if (f.isFile() && f.length() > 0 && (now - f.lastModified()) < MAX_AGE_MS) {
                Bitmap decoded = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (decoded != null) {
                    memCache.put(k, decoded);
                    inFlight.remove(k);
                    Runnable cb = cbRef.get();
                    if (cb != null) cb.run();
                    return;
                }
            }
            // Not on disk (or expired): fetch from OSM on bounded 2-thread network pool.
            netExec.execute(() -> fetchNetwork(z, x, y, k, f, cbRef));
        });
        return null;
    }

    private void fetchNetwork(int z, int x, int y, String k, File f, WeakReference<Runnable> cbRef) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://tile.openstreetmap.org/" + z + "/" + x + "/" + y + ".png");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            int code = conn.getResponseCode();
            if (code == 200) {
                byte[] bytes = readAll(conn.getInputStream());
                Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (decoded != null) {
                    memCache.put(k, decoded);
                    failedUntil.remove(k);
                    writeAtomic(f, bytes);
                    maybePruneDisk();
                    Runnable cb = cbRef.get();
                    if (cb != null) cb.run();
                    return;
                }
            }
            failedUntil.put(k, System.currentTimeMillis() + 30_000L);
        } catch (Throwable ignored) {
            // Offline or transient network error: back off briefly so scrolling stays smooth.
            failedUntil.put(k, System.currentTimeMillis() + 20_000L);
        } finally {
            if (conn != null) conn.disconnect();
            inFlight.remove(k);
        }
    }

    private File tileFile(int z, int x, int y) {
        return new File(cacheDir, z + "_" + x + "_" + y + ".png");
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream(16384)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeAtomic(File target, byte[] bytes) {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
            }
        } catch (Throwable ignored) {}
    }

    private void maybePruneDisk() {
        if (pruned) return;
        pruned = true;
        diskExec.execute(() -> {
            try {
                File[] files = cacheDir.listFiles();
                if (files == null || files.length == 0) return;
                long total = 0L;
                for (File f : files) total += f.length();
                if (total <= MAX_DISK_BYTES) return;
                Arrays.sort(files, Comparator.comparingLong(File::lastModified));
                long target = (long) (MAX_DISK_BYTES * 0.75);
                for (File f : files) {
                    if (total <= target) break;
                    long len = f.length();
                    if (f.delete()) total -= len;
                }
            } catch (Throwable ignored) {}
        });
    }
}
