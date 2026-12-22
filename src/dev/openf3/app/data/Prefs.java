package dev.openf3.app.data;

import android.content.Context;
import android.content.SharedPreferences;
import dev.openf3.app.BuildDefaults;

/**
 * Local SharedPreferences store for scooter identity, pairing key, and anti-flap settings.
 */
public final class Prefs {
    private static final String NAME = "openf3_prefs";

    private static final String K_MAC = "mac";
    private static final String K_BT_NAME = "bt_name";
    private static final String K_SERIAL = "serial";
    private static final String K_KEY_HEX = "pairing_key_hex";
    private static final String K_AUTO_CONNECT = "auto_connect";
    private static final String K_RSSI_MIN = "rssi_min";
    private static final String K_REQUIRE_UNLOCK = "require_unlock_actions";
    private static final String K_AUTO_RECORD = "auto_record_trips";
    private static final String K_PASSIVE_GPS = "passive_gps";
    private static final String K_NAV_MIRROR = "nav_mirror_enabled";
    private static final String K_NAV_HUD = "nav_hud_enabled";
    private static final String K_HUD_RIGHT = "hud_right_side";
    private static final String K_HUD_Y_FRAC = "hud_y_frac";
    private static final String K_PAUSED_UNTIL = "paused_until_ms";
    private static final String K_SEEDED = "seeded_defaults";
    private static final String K_ONBOARDING_DONE = "onboarding_done";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean(K_SEEDED, false)) {
            SharedPreferences.Editor e = sp.edit();
            if (!BuildDefaults.MAC.isEmpty()) e.putString(K_MAC, BuildDefaults.MAC);
            if (!BuildDefaults.BT_NAME.isEmpty()) e.putString(K_BT_NAME, BuildDefaults.BT_NAME);
            if (!BuildDefaults.SERIAL.isEmpty()) e.putString(K_SERIAL, BuildDefaults.SERIAL);
            if (!BuildDefaults.PAIRING_KEY_HEX.isEmpty()) e.putString(K_KEY_HEX, BuildDefaults.PAIRING_KEY_HEX);
            e.putBoolean(K_SEEDED, true);
            e.apply();
        }
    }

    public String getMac() { return sp.getString(K_MAC, ""); }
    public String getBtName() { return sp.getString(K_BT_NAME, ""); }
    public String getSerial() { return sp.getString(K_SERIAL, ""); }
    public String getPairingKeyHex() { return sp.getString(K_KEY_HEX, ""); }
    public boolean isAutoConnect() { return sp.getBoolean(K_AUTO_CONNECT, true); }
    public int getRssiMin() { return sp.getInt(K_RSSI_MIN, -80); }
    public boolean isRequireUnlockForActions() { return sp.getBoolean(K_REQUIRE_UNLOCK, false); }
    public boolean isAutoRecord() { return sp.getBoolean(K_AUTO_RECORD, true); }
    public boolean isPassiveGps() { return sp.getBoolean(K_PASSIVE_GPS, false); }
    public boolean isNavMirrorEnabled() { return sp.getBoolean(K_NAV_MIRROR, false); }
    public boolean isNavHudEnabled() { return sp.getBoolean(K_NAV_HUD, true); }
    public boolean isHudRightSide() { return sp.getBoolean(K_HUD_RIGHT, false); }
    public float getHudYFrac() { return sp.getFloat(K_HUD_Y_FRAC, 0.46f); }
    public long getPausedUntilMs() { return sp.getLong(K_PAUSED_UNTIL, 0L); }
    public boolean isOnboardingDone() { return sp.getBoolean(K_ONBOARDING_DONE, false); }

    public boolean isPausedNow() {
        return getPausedUntilMs() > System.currentTimeMillis();
    }

    public void setDevice(String mac, String btName, String serial) {
        sp.edit()
                .putString(K_MAC, mac == null ? "" : mac.trim().toUpperCase())
                .putString(K_BT_NAME, btName == null ? "" : btName.trim())
                .putString(K_SERIAL, serial == null ? "" : serial.trim())
                .apply();
    }

    public void setPairingKeyHex(String hex) {
        sp.edit().putString(K_KEY_HEX, hex == null ? "" : hex.trim().toLowerCase()).apply();
    }

    public void setAutoConnect(boolean enabled) {
        sp.edit().putBoolean(K_AUTO_CONNECT, enabled).apply();
    }

    public void setRssiMin(int rssi) {
        sp.edit().putInt(K_RSSI_MIN, rssi).apply();
    }

    public void setRequireUnlockForActions(boolean req) {
        sp.edit().putBoolean(K_REQUIRE_UNLOCK, req).apply();
    }

    public void setAutoRecord(boolean enabled) {
        sp.edit().putBoolean(K_AUTO_RECORD, enabled).apply();
    }

    public void setPassiveGps(boolean enabled) {
        sp.edit().putBoolean(K_PASSIVE_GPS, enabled).apply();
    }

    public void setNavMirrorEnabled(boolean enabled) {
        sp.edit().putBoolean(K_NAV_MIRROR, enabled).apply();
    }

    public void setNavHudEnabled(boolean enabled) {
        sp.edit().putBoolean(K_NAV_HUD, enabled).apply();
    }

    public void setHudPosition(boolean rightSide, float yFrac) {
        float clamped = Math.max(0.10f, Math.min(0.80f, yFrac));
        sp.edit().putBoolean(K_HUD_RIGHT, rightSide).putFloat(K_HUD_Y_FRAC, clamped).apply();
    }

    public void setPausedUntilMs(long ts) {
        sp.edit().putLong(K_PAUSED_UNTIL, ts).apply();
    }

    public void pauseForMinutes(int minutes) {
        setPausedUntilMs(System.currentTimeMillis() + minutes * 60_000L);
    }

    public void clearPause() {
        setPausedUntilMs(0L);
    }

    public void setOnboardingDone(boolean done) {
        sp.edit().putBoolean(K_ONBOARDING_DONE, done).apply();
    }
}
