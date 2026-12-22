package dev.openf3.app.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Automatic odometer-based trip logger + per-sample telemetry/passive-GPS recorder.
 * Zero GPS wakeups: only stores GPS coords when supplied opportunistically from PASSIVE_PROVIDER.
 */
public final class TripStore extends SQLiteOpenHelper {
    private static final String DB_NAME = "openf3_trips.db";
    private static final int DB_VER = 3;
    private static final long MERGE_WINDOW_MS = 10 * 60_000L;
    private static final int MAX_PENDING_SAMPLES = 180;

    public static final class Trip {
        public final long id;
        public final long startMs;
        public final long endMs;
        public final long startOdoDm;
        public final long endOdoDm;
        public final int distDm;
        public final int startSoc;
        public final int endSoc;
        public final int sampleCount;
        public final int gpsCount;
        public final boolean hasTemp;
        public final int avgTempC10;
        public final int minTempC10;
        public final int maxTempC10;

        public Trip(long id, long startMs, long endMs, long startOdoDm, long endOdoDm,
                    int distDm, int startSoc, int endSoc, int sampleCount, int gpsCount,
                    boolean hasTemp, int avgTempC10, int minTempC10, int maxTempC10) {
            this.id = id;
            this.startMs = startMs;
            this.endMs = endMs;
            this.startOdoDm = startOdoDm;
            this.endOdoDm = endOdoDm;
            this.distDm = distDm;
            this.startSoc = startSoc;
            this.endSoc = endSoc;
            this.sampleCount = sampleCount;
            this.gpsCount = gpsCount;
            this.hasTemp = hasTemp;
            this.avgTempC10 = avgTempC10;
            this.minTempC10 = minTempC10;
            this.maxTempC10 = maxTempC10;
        }
    }

    public static final class TempBucket {
        public final String label;
        public final int trips;
        public final double km;
        public final int usedPct;

        public TempBucket(String label, int trips, double km, int usedPct) {
            this.label = label;
            this.trips = trips;
            this.km = km;
            this.usedPct = usedPct;
        }

        public double kmPerPct() {
            return usedPct > 0 ? (km / usedPct) : 0.0;
        }
    }

    public static final class Sample {
        public final long tsMs;
        public final int speedRaw;
        public final int powerW;
        public final int voltC100;
        public final int curC100;
        public final int soc;
        public final int tempC10;
        public final boolean hasBmsTemp;
        public final int bmsTempC;
        public final long odoDm;
        public final boolean hasGps;
        public final double lat;
        public final double lon;
        public final double altM;

        public Sample(long tsMs, int speedRaw, int powerW, int voltC100, int curC100,
                      int soc, int tempC10, boolean hasBmsTemp, int bmsTempC, long odoDm,
                      boolean hasGps, double lat, double lon, double altM) {
            this.tsMs = tsMs;
            this.speedRaw = speedRaw;
            this.powerW = powerW;
            this.voltC100 = voltC100;
            this.curC100 = curC100;
            this.soc = soc;
            this.tempC10 = tempC10;
            this.hasBmsTemp = hasBmsTemp;
            this.bmsTempC = bmsTempC;
            this.odoDm = odoDm;
            this.hasGps = hasGps;
            this.lat = lat;
            this.lon = lon;
            this.altM = altM;
        }
    }

    private long sessionStartMs = 0L;
    private long sessionStartOdoDm = -1L;
    private int sessionStartSoc = -1;
    private long lastOdoDm = -1L;
    private long activeRowId = -1L;
    private long lastMoveMs = 0L;
    private long lastSampleTsMs = 0L;
    private long lastStationarySavedMs = 0L;
    private final List<Sample> pendingSamples = new ArrayList<>();

    public TripStore(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VER);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE trips ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "start_ms INTEGER NOT NULL,"
                + "end_ms INTEGER NOT NULL,"
                + "start_odo_dm INTEGER NOT NULL,"
                + "end_odo_dm INTEGER NOT NULL,"
                + "dist_dm INTEGER NOT NULL,"
                + "start_soc INTEGER NOT NULL,"
                + "end_soc INTEGER NOT NULL)");
        createSamplesTable(db);
    }

    private static void createSamplesTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS trip_samples ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "trip_id INTEGER NOT NULL,"
                + "ts_ms INTEGER NOT NULL,"
                + "speed_raw INTEGER NOT NULL,"
                + "power_w INTEGER NOT NULL,"
                + "volt_c100 INTEGER NOT NULL,"
                + "cur_c100 INTEGER NOT NULL,"
                + "soc INTEGER NOT NULL,"
                + "temp_c10 INTEGER NOT NULL,"
                + "bms_temp_c INTEGER,"
                + "odo_dm INTEGER NOT NULL,"
                + "lat REAL,"
                + "lon REAL,"
                + "alt_m REAL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_samples_trip ON trip_samples(trip_id)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            createSamplesTable(db);
        }
        if (oldVersion < 3) {
            try {
                db.execSQL("ALTER TABLE trip_samples ADD COLUMN bms_temp_c INTEGER");
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Feeds a fresh odometer + SOC reading. Returns current session trip delta in 0.1 km units.
     */
    public synchronized int onOdometerUpdate(long odoDm, int socPct) {
        if (odoDm <= 0) return 0;
        long now = System.currentTimeMillis();

        // Start a fresh trip if uninitialized, odometer decreased, or idle > MERGE_WINDOW_MS
        // (tracked by lastMoveMs, NOT last poll time, so staying connected while parked or
        // reconnecting hours later after moving offline both split rides cleanly).
        boolean idleTooLong = lastMoveMs > 0L && (now - lastMoveMs) > MERGE_WINDOW_MS;
        if (sessionStartOdoDm < 0 || odoDm < lastOdoDm || idleTooLong) {
            sessionStartMs = now;
            sessionStartOdoDm = odoDm;
            sessionStartSoc = socPct;
            lastOdoDm = odoDm;
            activeRowId = -1L;
            lastMoveMs = 0L;
            lastStationarySavedMs = 0L;
            pendingSamples.clear();
        }
        // Keep start time & SOC fresh until movement begins.
        if (odoDm == sessionStartOdoDm) {
            sessionStartMs = now;
            sessionStartSoc = socPct;
        }
        if (lastOdoDm >= 0 && odoDm > lastOdoDm) {
            lastMoveMs = now;
        }
        lastOdoDm = odoDm;

        int delta = (int) Math.max(0L, odoDm - sessionStartOdoDm);
        // Debounce: only persist once the scooter has actually moved >= 0.1 km (1 unit).
        if (delta >= 1) {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("start_ms", sessionStartMs);
            cv.put("end_ms", lastMoveMs > 0L ? lastMoveMs : now);
            cv.put("start_odo_dm", sessionStartOdoDm);
            cv.put("end_odo_dm", odoDm);
            cv.put("dist_dm", delta);
            cv.put("start_soc", sessionStartSoc);
            cv.put("end_soc", socPct);
            if (activeRowId < 0) {
                activeRowId = db.insert("trips", null, cv);
                flushPending(db, activeRowId);
            } else {
                db.update("trips", cv, "id=?", new String[]{String.valueOf(activeRowId)});
            }
        }
        return delta;
    }

    /**
     * Records a telemetry sample (+ optional opportunistic GPS fix) for the current ride.
     * Buffers until distance reaches 0.1 km so parked sessions never pollute SQLite.
     */
    public synchronized void recordSample(int speedRaw, int powerW, int voltC100, int curC100,
                                          int soc, int tempC10, boolean hasBmsTemp, int bmsTempC, long odoDm,
                                          boolean hasGps, double lat, double lon, double altM) {
        if (odoDm <= 0) return;
        long now = System.currentTimeMillis();
        if (now - lastSampleTsMs < 700L) return;

        // Throttle stationary rows (speed == 0) to at most once every 10s to keep DB lean.
        if (speedRaw == 0 && !hasGps) {
            if (now - lastStationarySavedMs < 10_000L) return;
            lastStationarySavedMs = now;
        }
        lastSampleTsMs = now;

        Sample s = new Sample(now, speedRaw, powerW, voltC100, curC100, soc, tempC10,
                hasBmsTemp, bmsTempC, odoDm, hasGps, lat, lon, altM);
        if (activeRowId >= 0) {
            insertSample(getWritableDatabase(), activeRowId, s);
        } else {
            // Only buffer samples if moving or within an active candidate ride
            if (speedRaw > 0 || hasGps || !pendingSamples.isEmpty()) {
                pendingSamples.add(s);
                while (pendingSamples.size() > MAX_PENDING_SAMPLES) {
                    pendingSamples.remove(0);
                }
            }
        }
    }

    private void flushPending(SQLiteDatabase db, long tripId) {
        if (pendingSamples.isEmpty()) return;
        db.beginTransaction();
        try {
            for (Sample s : pendingSamples) {
                insertSample(db, tripId, s);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            pendingSamples.clear();
        }
    }

    private static void insertSample(SQLiteDatabase db, long tripId, Sample s) {
        ContentValues cv = new ContentValues();
        cv.put("trip_id", tripId);
        cv.put("ts_ms", s.tsMs);
        cv.put("speed_raw", s.speedRaw);
        cv.put("power_w", s.powerW);
        cv.put("volt_c100", s.voltC100);
        cv.put("cur_c100", s.curC100);
        cv.put("soc", s.soc);
        cv.put("temp_c10", s.tempC10);
        if (s.hasBmsTemp) {
            cv.put("bms_temp_c", s.bmsTempC);
        } else {
            cv.putNull("bms_temp_c");
        }
        cv.put("odo_dm", s.odoDm);
        if (s.hasGps) {
            cv.put("lat", s.lat);
            cv.put("lon", s.lon);
            cv.put("alt_m", s.altM);
        } else {
            cv.putNull("lat");
            cv.putNull("lon");
            cv.putNull("alt_m");
        }
        db.insert("trip_samples", null, cv);
    }

    public synchronized void onSessionEnded() {
        if (lastMoveMs > 0L && System.currentTimeMillis() - lastMoveMs > MERGE_WINDOW_MS) {
            sessionStartOdoDm = -1L;
            activeRowId = -1L;
            lastMoveMs = 0L;
            pendingSamples.clear();
        }
    }

    /** Manually closes the active trip segment (saved rides stay in SQLite) and starts fresh at odoDm. */
    public synchronized void resetCurrentTrip(long odoDm, int socPct) {
        long now = System.currentTimeMillis();
        if (odoDm > 0) {
            sessionStartMs = now;
            sessionStartOdoDm = odoDm;
            sessionStartSoc = socPct;
            lastOdoDm = odoDm;
        } else {
            sessionStartOdoDm = -1L;
            lastOdoDm = -1L;
        }
        activeRowId = -1L;
        lastMoveMs = 0L;
        lastStationarySavedMs = 0L;
        pendingSamples.clear();
    }

    public synchronized List<Trip> getRecent(int limit) {
        List<Trip> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String sql = "SELECT t.id,t.start_ms,t.end_ms,t.start_odo_dm,t.end_odo_dm,t.dist_dm,t.start_soc,t.end_soc,"
                + "(SELECT COUNT(*) FROM trip_samples s WHERE s.trip_id=t.id) AS sc,"
                + "(SELECT COUNT(*) FROM trip_samples s WHERE s.trip_id=t.id AND s.lat IS NOT NULL) AS gc,"
                + "(SELECT AVG(s.temp_c10) FROM trip_samples s WHERE s.trip_id=t.id) AS tavg,"
                + "(SELECT MIN(s.temp_c10) FROM trip_samples s WHERE s.trip_id=t.id) AS tmin,"
                + "(SELECT MAX(s.temp_c10) FROM trip_samples s WHERE s.trip_id=t.id) AS tmax "
                + "FROM trips t ORDER BY t.end_ms DESC LIMIT ?";
        try (Cursor c = db.rawQuery(sql, new String[]{String.valueOf(limit)})) {
            while (c.moveToNext()) {
                boolean hasTemp = !c.isNull(10);
                out.add(new Trip(c.getLong(0), c.getLong(1), c.getLong(2),
                        c.getLong(3), c.getLong(4), c.getInt(5), c.getInt(6), c.getInt(7),
                        c.getInt(8), c.getInt(9), hasTemp,
                        hasTemp ? (int) Math.round(c.getDouble(10)) : 0,
                        hasTemp ? c.getInt(11) : 0,
                        hasTemp ? c.getInt(12) : 0));
            }
        }
        return out;
    }

    public synchronized Trip getTrip(long tripId) {
        SQLiteDatabase db = getReadableDatabase();
        String sql = "SELECT t.id,t.start_ms,t.end_ms,t.start_odo_dm,t.end_odo_dm,t.dist_dm,t.start_soc,t.end_soc,"
                + "(SELECT COUNT(*) FROM trip_samples s WHERE s.trip_id=t.id),"
                + "(SELECT COUNT(*) FROM trip_samples s WHERE s.trip_id=t.id AND s.lat IS NOT NULL),"
                + "(SELECT AVG(s.temp_c10) FROM trip_samples s WHERE s.trip_id=t.id),"
                + "(SELECT MIN(s.temp_c10) FROM trip_samples s WHERE s.trip_id=t.id),"
                + "(SELECT MAX(s.temp_c10) FROM trip_samples s WHERE s.trip_id=t.id) "
                + "FROM trips t WHERE t.id=?";
        try (Cursor c = db.rawQuery(sql, new String[]{String.valueOf(tripId)})) {
            if (c.moveToFirst()) {
                boolean hasTemp = !c.isNull(10);
                return new Trip(c.getLong(0), c.getLong(1), c.getLong(2),
                        c.getLong(3), c.getLong(4), c.getInt(5), c.getInt(6), c.getInt(7),
                        c.getInt(8), c.getInt(9), hasTemp,
                        hasTemp ? (int) Math.round(c.getDouble(10)) : 0,
                        hasTemp ? c.getInt(11) : 0,
                        hasTemp ? c.getInt(12) : 0);
            }
        }
        return null;
    }

    /** Computes observed km/% efficiency grouped by average BMS (or body fallback) temp across logged rides. */
    public synchronized List<TempBucket> getTempEfficiencyBuckets() {
        String[] labels = {"< 5°C", "5–12°C", "12–20°C", "≥ 20°C"};
        int[] trips = new int[4];
        double[] km = new double[4];
        int[] pct = new int[4];
        SQLiteDatabase db = getReadableDatabase();
        String sql = "SELECT t.dist_dm, t.start_soc - t.end_soc AS used_pct, "
                + "COALESCE(AVG(s.bms_temp_c), AVG(s.temp_c10) / 10.0) AS avg_c "
                + "FROM trips t JOIN trip_samples s ON s.trip_id = t.id "
                + "WHERE t.dist_dm >= 5 AND (t.start_soc - t.end_soc) >= 2 "
                + "GROUP BY t.id";
        try (Cursor c = db.rawQuery(sql, null)) {
            while (c.moveToNext()) {
                double dKm = c.getInt(0) / 10.0;
                int used = c.getInt(1);
                double rate = dKm / used;
                if (rate < 0.08 || rate > 0.90) continue;
                double avgC = c.getDouble(2);
                int idx = avgC < 5.0 ? 0 : (avgC < 12.0 ? 1 : (avgC < 20.0 ? 2 : 3));
                trips[idx]++;
                km[idx] += dKm;
                pct[idx] += used;
            }
        }
        List<TempBucket> out = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            if (trips[i] > 0) {
                out.add(new TempBucket(labels[i], trips[i], km[i], pct[i]));
            }
        }
        return out;
    }

    public synchronized List<Sample> getSamples(long tripId) {
        List<Sample> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT ts_ms,speed_raw,power_w,volt_c100,cur_c100,soc,temp_c10,bms_temp_c,odo_dm,lat,lon,alt_m "
                        + "FROM trip_samples WHERE trip_id=? ORDER BY ts_ms ASC",
                new String[]{String.valueOf(tripId)})) {
            while (c.moveToNext()) {
                boolean hasBms = !c.isNull(7);
                boolean hasGps = !c.isNull(9) && !c.isNull(10);
                out.add(new Sample(c.getLong(0), c.getInt(1), c.getInt(2),
                        c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6),
                        hasBms, hasBms ? c.getInt(7) : 0,
                        c.getLong(8),
                        hasGps, hasGps ? c.getDouble(9) : 0.0,
                        hasGps ? c.getDouble(10) : 0.0,
                        c.isNull(11) ? 0.0 : c.getDouble(11)));
            }
        }
        return out;
    }

    public synchronized String buildCsv(long tripId) {
        List<Sample> samples = getSamples(tripId);
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        StringBuilder sb = new StringBuilder();
        sb.append("timestamp,speed_kmh,power_w,voltage_v,current_a,soc_pct,body_temp_c,bms_temp_c,odo_km,lat,lon,alt_m\n");
        for (Sample s : samples) {
            sb.append(iso.format(new Date(s.tsMs))).append(',')
                    .append(String.format(Locale.US, "%.1f", s.speedRaw / 10.0)).append(',')
                    .append(s.powerW).append(',')
                    .append(String.format(Locale.US, "%.2f", s.voltC100 / 100.0)).append(',')
                    .append(String.format(Locale.US, "%.2f", s.curC100 / 100.0)).append(',')
                    .append(s.soc).append(',')
                    .append(String.format(Locale.US, "%.1f", s.tempC10 / 10.0)).append(',')
                    .append(s.hasBmsTemp ? String.valueOf(s.bmsTempC) : "").append(',')
                    .append(String.format(Locale.US, "%.1f", s.odoDm / 10.0)).append(',');
            if (s.hasGps) {
                sb.append(String.format(Locale.US, "%.6f,%.6f,%.1f", s.lat, s.lon, s.altM));
            } else {
                sb.append(",,");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    public synchronized String buildGpx(Trip trip, List<Sample> samples) {
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<gpx version=\"1.1\" creator=\"OpenF3\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
                .append("  <trk><name>F3 Pro D ")
                .append(iso.format(new Date(trip.startMs)))
                .append("</name><trkseg>\n");
        for (Sample s : samples) {
            if (!s.hasGps) continue;
            sb.append(String.format(Locale.US,
                    "    <trkpt lat=\"%.6f\" lon=\"%.6f\"><ele>%.1f</ele><time>%s</time>"
                            + "<desc>%.1f km/h, %d W, %d%%</desc></trkpt>\n",
                    s.lat, s.lon, s.altM, iso.format(new Date(s.tsMs)),
                    s.speedRaw / 10.0, s.powerW, s.soc));
        }
        sb.append("  </trkseg></trk>\n</gpx>\n");
        return sb.toString();
    }

    public synchronized void deleteTrip(long tripId) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("trip_samples", "trip_id=?", new String[]{String.valueOf(tripId)});
        db.delete("trips", "id=?", new String[]{String.valueOf(tripId)});
        if (activeRowId == tripId) {
            activeRowId = -1L;
            sessionStartOdoDm = -1L;
            lastMoveMs = 0L;
        }
    }

    public synchronized void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("trip_samples", null, null);
        db.delete("trips", null, null);
        activeRowId = -1L;
        sessionStartOdoDm = -1L;
        lastMoveMs = 0L;
        pendingSamples.clear();
    }
}
