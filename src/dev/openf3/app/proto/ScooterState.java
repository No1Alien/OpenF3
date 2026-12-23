package dev.openf3.app.proto;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Immutable telemetry snapshot for the dashboard UI and persistent notification.
 */
public final class ScooterState {
    /** Conservative usable-range reserve floor (% SOC) before power limiting kicks in. */
    public static final int RESERVE_PCT = 20;

    public enum LinkState {
        IDLE,
        SCANNING,
        CONNECTING,
        PAIRING_WAIT_BUTTON,
        AUTHENTICATING,
        CONNECTED,
        PAUSED,
        ERROR
    }

    public final LinkState linkState;
    public final String statusText;
    public final int rssi;
    public final long updatedMs;

    public final boolean hasTelemetry;
    public final int batteryPct;
    public final boolean charging;
    public final boolean awake; // openAcc/on vs closeAcc/off-or-locked
    public final boolean airLockEnabled;
    public final boolean frontLampOn;
    public final boolean autoLightOn;
    public final boolean rangeDisplayOn;
    public final boolean tcsOn;
    public final int gearMode;
    public final int kersMode;
    public final int tailLightMode;
    public final int autoOffMin;
    public final int alarmLevel;
    public final int chargeLimitPct;
    public final int timeFullMin;
    public final long chargeFinishMs; // wall-clock finish timestamp frozen at last live charging poll
    public final int speedRaw;
    public final long odoDm;       // 0.1 km units (10675 = 1067.5 km)
    public final int rangeKm100;   // 0.01 km units (4140 = 41.40 km)
    public final int bodyTempC10;  // 0.1 C units
    public final int bmsTemp1C;
    public final int bmsTemp2C;
    public final int voltC100;     // 0.01 V units
    public final int curC100;      // signed 0.01 A units
    public final int cycles;
    public final int designCap10mAh;
    public final int remainCap10mAh;
    public final int errorCode;
    public final int warnCode;
    public final int[] cellMv;
    public final String fwVcu;
    public final String fwMcu;
    public final String fwBms;
    public final String fwBle;
    public final int currentTripDm; // active session odometer delta in 0.1 km
    public final int tripMaxSpeedRaw;
    public final int tripPeakPowerW;
    public final int tripRideSec;
    public final int sinceChargeDm; // odometer delta since last charge in 0.1 km
    public final int chargeAnchorSoc;
    public final int chargeUsedPct;
    public final boolean hasLearnedRange;
    public final float learnedKmPerPct;
    public final long pausedUntilMs;

    public ScooterState(Builder b) {
        this.linkState = b.linkState;
        this.statusText = b.statusText;
        this.rssi = b.rssi;
        this.updatedMs = b.updatedMs;
        this.hasTelemetry = b.hasTelemetry;
        this.batteryPct = b.batteryPct;
        this.charging = b.charging;
        this.awake = b.awake;
        this.airLockEnabled = b.airLockEnabled;
        this.frontLampOn = b.frontLampOn;
        this.autoLightOn = b.autoLightOn;
        this.rangeDisplayOn = b.rangeDisplayOn;
        this.tcsOn = b.tcsOn;
        this.gearMode = b.gearMode;
        this.kersMode = b.kersMode;
        this.tailLightMode = b.tailLightMode;
        this.autoOffMin = b.autoOffMin;
        this.alarmLevel = b.alarmLevel;
        this.chargeLimitPct = b.chargeLimitPct;
        this.timeFullMin = b.timeFullMin;
        this.chargeFinishMs = b.chargeFinishMs;
        this.speedRaw = b.speedRaw;
        this.odoDm = b.odoDm;
        this.rangeKm100 = b.rangeKm100;
        this.bodyTempC10 = b.bodyTempC10;
        this.bmsTemp1C = b.bmsTemp1C;
        this.bmsTemp2C = b.bmsTemp2C;
        this.voltC100 = b.voltC100;
        this.curC100 = b.curC100;
        this.cycles = b.cycles;
        this.designCap10mAh = b.designCap10mAh;
        this.remainCap10mAh = b.remainCap10mAh;
        this.errorCode = b.errorCode;
        this.warnCode = b.warnCode;
        this.cellMv = b.cellMv == null ? new int[0] : b.cellMv.clone();
        this.fwVcu = b.fwVcu;
        this.fwMcu = b.fwMcu;
        this.fwBms = b.fwBms;
        this.fwBle = b.fwBle;
        this.currentTripDm = b.currentTripDm;
        this.tripMaxSpeedRaw = b.tripMaxSpeedRaw;
        this.tripPeakPowerW = b.tripPeakPowerW;
        this.tripRideSec = b.tripRideSec;
        this.sinceChargeDm = b.sinceChargeDm;
        this.chargeAnchorSoc = b.chargeAnchorSoc;
        this.chargeUsedPct = b.chargeUsedPct;
        this.hasLearnedRange = b.hasLearnedRange;
        this.learnedKmPerPct = b.learnedKmPerPct;
        this.pausedUntilMs = b.pausedUntilMs;
    }

    /** Formats minutes as h:mm (e.g. 383 -> "6:23"). */
    public static String formatHm(int mins) {
        int m = Math.max(0, mins);
        return String.format(Locale.US, "%d:%02d", m / 60, m % 60);
    }

    /** Formats a wall-clock timestamp (epoch ms) as HH:mm. */
    public static String formatClock(long epochMs) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(epochMs));
    }

    /**
     * Remaining charging minutes as of {@code nowMs}: uses live {@link #timeFullMin} when connected,
     * or counts down toward the frozen {@link #chargeFinishMs} when disconnected.
     */
    public int chargeRemainingMin(long nowMs) {
        if (!charging || chargeFinishMs <= 0L) return 0;
        if (linkState == LinkState.CONNECTED) return Math.max(0, timeFullMin);
        return Math.max(0, (int) Math.round((chargeFinishMs - nowMs) / 60_000.0));
    }

    /** Estimated remaining km down to {@code floorPct} SOC (clamped at 0 when below reserve). */
    public double realRangeKm(int floorPct) {
        int usablePct = Math.max(0, batteryPct - floorPct);
        if (hasLearnedRange) {
            return usablePct * learnedKmPerPct;
        }
        double halfSegway = (rangeKm100 / 100.0) * 0.5;
        if (batteryPct <= 0) return 0.0;
        return halfSegway * ((double) usablePct / batteryPct);
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.linkState = linkState;
        b.statusText = statusText;
        b.rssi = rssi;
        b.updatedMs = updatedMs;
        b.hasTelemetry = hasTelemetry;
        b.batteryPct = batteryPct;
        b.charging = charging;
        b.awake = awake;
        b.airLockEnabled = airLockEnabled;
        b.frontLampOn = frontLampOn;
        b.autoLightOn = autoLightOn;
        b.rangeDisplayOn = rangeDisplayOn;
        b.tcsOn = tcsOn;
        b.gearMode = gearMode;
        b.kersMode = kersMode;
        b.tailLightMode = tailLightMode;
        b.autoOffMin = autoOffMin;
        b.alarmLevel = alarmLevel;
        b.chargeLimitPct = chargeLimitPct;
        b.timeFullMin = timeFullMin;
        b.chargeFinishMs = chargeFinishMs;
        b.speedRaw = speedRaw;
        b.odoDm = odoDm;
        b.rangeKm100 = rangeKm100;
        b.bodyTempC10 = bodyTempC10;
        b.bmsTemp1C = bmsTemp1C;
        b.bmsTemp2C = bmsTemp2C;
        b.voltC100 = voltC100;
        b.curC100 = curC100;
        b.cycles = cycles;
        b.designCap10mAh = designCap10mAh;
        b.remainCap10mAh = remainCap10mAh;
        b.errorCode = errorCode;
        b.warnCode = warnCode;
        b.cellMv = cellMv.clone();
        b.fwVcu = fwVcu;
        b.fwMcu = fwMcu;
        b.fwBms = fwBms;
        b.fwBle = fwBle;
        b.currentTripDm = currentTripDm;
        b.tripMaxSpeedRaw = tripMaxSpeedRaw;
        b.tripPeakPowerW = tripPeakPowerW;
        b.tripRideSec = tripRideSec;
        b.sinceChargeDm = sinceChargeDm;
        b.chargeAnchorSoc = chargeAnchorSoc;
        b.chargeUsedPct = chargeUsedPct;
        b.hasLearnedRange = hasLearnedRange;
        b.learnedKmPerPct = learnedKmPerPct;
        b.pausedUntilMs = pausedUntilMs;
        return b;
    }

    public static final class Builder {
        public LinkState linkState = LinkState.IDLE;
        public String statusText = "Idle";
        public int rssi = 0;
        public long updatedMs = 0;
        public boolean hasTelemetry = false;
        public int batteryPct;
        public boolean charging;
        public boolean awake;
        public boolean airLockEnabled;
        public boolean frontLampOn;
        public boolean autoLightOn;
        public boolean rangeDisplayOn;
        public boolean tcsOn;
        public int gearMode;
        public int kersMode;
        public int tailLightMode;
        public int autoOffMin;
        public int alarmLevel;
        public int chargeLimitPct = 100;
        public int timeFullMin;
        public long chargeFinishMs;
        public int speedRaw;
        public long odoDm;
        public int rangeKm100;
        public int bodyTempC10;
        public int bmsTemp1C;
        public int bmsTemp2C;
        public int voltC100;
        public int curC100;
        public int cycles;
        public int designCap10mAh;
        public int remainCap10mAh;
        public int errorCode;
        public int warnCode;
        public int[] cellMv = new int[0];
        public String fwVcu = "-";
        public String fwMcu = "-";
        public String fwBms = "-";
        public String fwBle = "-";
        public int currentTripDm;
        public int tripMaxSpeedRaw;
        public int tripPeakPowerW;
        public int tripRideSec;
        public int sinceChargeDm;
        public int chargeAnchorSoc = -1;
        public int chargeUsedPct;
        public boolean hasLearnedRange;
        public float learnedKmPerPct;
        public long pausedUntilMs;

        public ScooterState build() {
            return new ScooterState(this);
        }
    }
}
