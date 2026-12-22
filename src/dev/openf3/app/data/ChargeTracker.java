package dev.openf3.app.data;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Tracks odometer distance & battery used since the last charge (including offline charges),
 * and learns real-world km-per-percent efficiency to replace Segway's optimistic range estimate.
 */
public final class ChargeTracker {
    private static final String NAME = "openf3_charge";

    private static final String K_ANCHOR_ODO_DM  = "anchor_odo_dm";
    private static final String K_ANCHOR_SOC     = "anchor_soc";
    private static final String K_ANCHOR_TS_MS   = "anchor_ts_ms";
    private static final String K_LAST_SOC       = "last_soc";
    private static final String K_WAS_CHARGING   = "was_charging";
    private static final String K_LEARNED_KM     = "learned_km";
    private static final String K_LEARNED_PCT    = "learned_pct";
    private static final String K_SAVED_CYCLE_ID = "saved_cycle_ts";

    private final SharedPreferences sp;

    public static final class Snapshot {
        public final int sinceChargeDm;     // 0.1 km units
        public final int anchorSoc;
        public final int usedPct;
        public final boolean hasLearned;
        public final float kmPerPct;        // 0 if not yet learned
        public final float learnedTotalPct;

        public Snapshot(int sinceChargeDm, int anchorSoc, int usedPct,
                        boolean hasLearned, float kmPerPct, float learnedTotalPct) {
            this.sinceChargeDm = sinceChargeDm;
            this.anchorSoc = anchorSoc;
            this.usedPct = usedPct;
            this.hasLearned = hasLearned;
            this.kmPerPct = kmPerPct;
            this.learnedTotalPct = learnedTotalPct;
        }
    }

    public ChargeTracker(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public synchronized Snapshot update(long odoDm, int socPct, boolean charging) {
        if (odoDm <= 0 || socPct < 0 || socPct > 100) {
            return snapshot(0, -1, 0);
        }
        long now = System.currentTimeMillis();
        long anchorOdo = sp.getLong(K_ANCHOR_ODO_DM, -1L);
        int anchorSoc = sp.getInt(K_ANCHOR_SOC, -1);
        long anchorTs = sp.getLong(K_ANCHOR_TS_MS, 0L);
        int lastSoc = sp.getInt(K_LAST_SOC, -1);
        boolean wasCharging = sp.getBoolean(K_WAS_CHARGING, false);

        SharedPreferences.Editor e = sp.edit();

        if (anchorOdo < 0 || odoDm < anchorOdo) {
            // Very first reading (or scooter odometer reset)
            anchorOdo = odoDm;
            anchorSoc = socPct;
            anchorTs = now;
            e.putLong(K_ANCHOR_ODO_DM, anchorOdo);
            e.putInt(K_ANCHOR_SOC, anchorSoc);
            e.putLong(K_ANCHOR_TS_MS, anchorTs);
        } else if (charging) {
            // Actively charging: commit the previous cycle's valid riding data once, then reset anchor.
            if (!wasCharging && (odoDm - anchorOdo) >= 20 && (anchorSoc - lastSoc) >= 8) {
                commitCycle(e, anchorTs, (odoDm - anchorOdo) / 10.0f, anchorSoc - lastSoc);
            }
            if (!wasCharging || socPct >= anchorSoc || (odoDm - anchorOdo) == 0) {
                anchorOdo = odoDm;
                anchorSoc = socPct;
                anchorTs = now;
                e.putLong(K_ANCHOR_ODO_DM, anchorOdo);
                e.putInt(K_ANCHOR_SOC, anchorSoc);
                e.putLong(K_ANCHOR_TS_MS, anchorTs);
            }
        } else if (lastSoc >= 0 && (socPct - lastSoc) >= 10) {
            // Offline charge detected (SOC jumped up >= 10% while disconnected).
            if ((odoDm - anchorOdo) >= 20 && (anchorSoc - lastSoc) >= 8) {
                commitCycle(e, anchorTs, (odoDm - anchorOdo) / 10.0f, anchorSoc - lastSoc);
            }
            anchorOdo = odoDm;
            anchorSoc = socPct;
            anchorTs = now;
            e.putLong(K_ANCHOR_ODO_DM, anchorOdo);
            e.putInt(K_ANCHOR_SOC, anchorSoc);
            e.putLong(K_ANCHOR_TS_MS, anchorTs);
        } else if (wasCharging && !charging) {
            // Just unplugged: lock in the finished charge anchor.
            anchorOdo = odoDm;
            anchorSoc = socPct;
            anchorTs = now;
            e.putLong(K_ANCHOR_ODO_DM, anchorOdo);
            e.putInt(K_ANCHOR_SOC, anchorSoc);
            e.putLong(K_ANCHOR_TS_MS, anchorTs);
        }

        e.putInt(K_LAST_SOC, socPct);
        e.putBoolean(K_WAS_CHARGING, charging);
        e.apply();

        int distDm = (int) Math.max(0L, odoDm - anchorOdo);
        int usedPct = Math.max(0, anchorSoc - socPct);
        return snapshot(distDm, anchorSoc, usedPct);
    }

    private void commitCycle(SharedPreferences.Editor e, long cycleTs, float km, int usedPct) {
        if (usedPct <= 0 || cycleTs == sp.getLong(K_SAVED_CYCLE_ID, -1L)) return;
        float rate = km / usedPct;
        // Guard against impossible spikes
        if (rate < 0.08f || rate > 0.90f) return;
        float totalKm = sp.getFloat(K_LEARNED_KM, 0f) + km;
        float totalPct = sp.getFloat(K_LEARNED_PCT, 0f) + usedPct;
        // Gentle cap so very old seasonal history gradually yields to recent rides
        if (totalPct > 300f) {
            float scale = 200f / totalPct;
            totalKm *= scale;
            totalPct = 200f;
        }
        e.putFloat(K_LEARNED_KM, totalKm);
        e.putFloat(K_LEARNED_PCT, totalPct);
        e.putLong(K_SAVED_CYCLE_ID, cycleTs);
    }

    private Snapshot snapshot(int distDm, int anchorSoc, int usedPct) {
        float baseKm = sp.getFloat(K_LEARNED_KM, 0f);
        float basePct = sp.getFloat(K_LEARNED_PCT, 0f);
        // Include current in-progress cycle live once >= 2.0 km & >= 8% used
        if (distDm >= 20 && usedPct >= 8) {
            float curKm = distDm / 10.0f;
            float rate = curKm / usedPct;
            if (rate >= 0.08f && rate <= 0.90f) {
                baseKm += curKm;
                basePct += usedPct;
            }
        }
        boolean hasLearned = basePct >= 10f && baseKm > 0f;
        float kmPerPct = hasLearned ? (baseKm / basePct) : 0f;
        return new Snapshot(distDm, anchorSoc, usedPct, hasLearned, kmPerPct, basePct);
    }

    public synchronized void resetCurrentCycle(long currentOdoDm, int currentSoc) {
        sp.edit()
                .putLong(K_ANCHOR_ODO_DM, currentOdoDm)
                .putInt(K_ANCHOR_SOC, currentSoc)
                .putLong(K_ANCHOR_TS_MS, System.currentTimeMillis())
                .putInt(K_LAST_SOC, currentSoc)
                .apply();
    }
}
