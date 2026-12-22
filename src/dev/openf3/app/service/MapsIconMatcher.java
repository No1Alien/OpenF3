package dev.openf3.app.service;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.util.Log;
import dev.openf3.app.proto.F3Nav;

/**
 * Exact maneuver-icon matcher for Google Maps navigation notifications.
 *
 * Maps draws the turn symbol into the notification's large icon (no "turn left" text). Instead of
 * guessing geometry, this loads Maps' own installed "maneuver_*" drawables at runtime (names are
 * preserved in its resource table), renders them next to the notification bitmap and picks the
 * nearest shape. Nothing from Maps is copied or shipped; the references are read from the
 * user's installed copy, so new Maps icon artwork keeps working automatically.
 */
final class MapsIconMatcher {
    private static final String PKG = "com.google.android.apps.maps";
    private static final int R = 96;      // render size
    private static final int G = 24;      // comparison grid
    private static final float MIN_SCORE = 0.80f;

    /** Maneuver drawable names present in Google Maps (resource table of the installed app). */
    private static final String[] NAMES = {
            "maneuver_depart", "maneuver_destination", "maneuver_destination_left",
            "maneuver_destination_right", "maneuver_destination_straight",
            "maneuver_fork_left", "maneuver_fork_right", "maneuver_keep_left", "maneuver_keep_right",
            "maneuver_merge", "maneuver_merge_left", "maneuver_merge_right", "maneuver_name_change",
            "maneuver_off_ramp_keep_left", "maneuver_off_ramp_keep_right",
            "maneuver_off_ramp_normal_left", "maneuver_off_ramp_normal_right",
            "maneuver_off_ramp_sharp_left", "maneuver_off_ramp_sharp_right",
            "maneuver_off_ramp_slight_left", "maneuver_off_ramp_slight_right",
            "maneuver_off_ramp_u_turn_left", "maneuver_off_ramp_u_turn_right",
            "maneuver_on_ramp_keep_left", "maneuver_on_ramp_keep_right",
            "maneuver_on_ramp_normal_left", "maneuver_on_ramp_normal_right",
            "maneuver_on_ramp_sharp_left", "maneuver_on_ramp_sharp_right",
            "maneuver_on_ramp_slight_left", "maneuver_on_ramp_slight_right",
            "maneuver_on_ramp_u_turn_left", "maneuver_on_ramp_u_turn_right",
            "maneuver_roundabout_enter_and_exit_ccw",
            "maneuver_roundabout_enter_and_exit_ccw_normal_left",
            "maneuver_roundabout_enter_and_exit_ccw_normal_right",
            "maneuver_roundabout_enter_and_exit_ccw_sharp_left",
            "maneuver_roundabout_enter_and_exit_ccw_sharp_right",
            "maneuver_roundabout_enter_and_exit_ccw_slight_left",
            "maneuver_roundabout_enter_and_exit_ccw_slight_right",
            "maneuver_roundabout_enter_and_exit_ccw_straight",
            "maneuver_roundabout_enter_and_exit_ccw_u_turn",
            "maneuver_roundabout_enter_and_exit_cw",
            "maneuver_roundabout_enter_and_exit_cw_normal_left",
            "maneuver_roundabout_enter_and_exit_cw_normal_right",
            "maneuver_roundabout_enter_and_exit_cw_sharp_left",
            "maneuver_roundabout_enter_and_exit_cw_sharp_right",
            "maneuver_roundabout_enter_and_exit_cw_slight_left",
            "maneuver_roundabout_enter_and_exit_cw_slight_right",
            "maneuver_roundabout_enter_and_exit_cw_straight",
            "maneuver_roundabout_enter_and_exit_cw_u_turn",
            "maneuver_roundabout_enter_ccw", "maneuver_roundabout_enter_cw",
            "maneuver_roundabout_exit_ccw", "maneuver_roundabout_exit_cw",
            "maneuver_straight", "maneuver_turn_normal_left", "maneuver_turn_normal_right",
            "maneuver_turn_sharp_left", "maneuver_turn_sharp_right",
            "maneuver_turn_slight_left", "maneuver_turn_slight_right",
            "maneuver_u_turn_left", "maneuver_u_turn_right"
    };

    static final class Match {
        final int icon;
        final String name;
        final float score;
        Match(int icon, String name, float score) { this.icon = icon; this.name = name; this.score = score; }
    }

    private static String[] refNames;
    private static int[] refIcons;
    private static float[][] refMasks;
    private static boolean loaded;
    private static String loadNote = "not loaded";

    private MapsIconMatcher() {}

    /** Maps a Google Maps maneuver drawable name to an F3 Pro D TFT icon id. */
    static int mapName(String n) {
        if (n.startsWith("maneuver_destination")) return F3Nav.ARROW_ARRIVE;
        if (n.startsWith("maneuver_roundabout")) {
            boolean cw = n.contains("_cw");   // clockwise = left-hand traffic (UK)
            boolean straight = n.endsWith("_straight");
            if (cw) return straight ? F3Nav.ARROW_ROUNDABOUT_LHD_STR : F3Nav.ARROW_ROUNDABOUT_LHD;
            return straight ? F3Nav.ARROW_ROUNDABOUT_STRAIGHT : F3Nav.ARROW_ROUNDABOUT;
        }
        boolean left = n.endsWith("_left");
        boolean right = n.endsWith("_right");
        if (n.contains("u_turn")) return right ? F3Nav.ARROW_UTURN_RHD : F3Nav.ARROW_UTURN;
        if (left || right) {
            if (n.contains("sharp")) return left ? F3Nav.ARROW_SHARP_LEFT : F3Nav.ARROW_SHARP_RIGHT;
            if (n.contains("slight") || n.contains("keep") || n.contains("fork") || n.contains("merge")) {
                return left ? F3Nav.ARROW_SLIGHT_LEFT : F3Nav.ARROW_SLIGHT_RIGHT;
            }
            return left ? F3Nav.ARROW_LEFT : F3Nav.ARROW_RIGHT;
        }
        return F3Nav.ARROW_STRAIGHT;
    }

    private static synchronized void ensureLoaded(Context ctx) {
        if (loaded) return;
        loaded = true;
        try {
            PackageManager pm = ctx.getPackageManager();
            Resources res = pm.getResourcesForApplication(PKG);
            String[] names = new String[NAMES.length];
            int[] icons = new int[NAMES.length];
            float[][] masks = new float[NAMES.length][];
            int n = 0;
            for (String name : NAMES) {
                try {
                    int id = res.getIdentifier(name, "drawable", PKG);
                    if (id == 0) continue;
                    Drawable d = res.getDrawable(id, null);
                    if (d == null) continue;
                    d = d.mutate();
                    d.setTint(Color.WHITE);
                    float[] m = maskOf(render(d));
                    if (m == null) continue;
                    names[n] = name;
                    icons[n] = mapName(name);
                    masks[n] = m;
                    n++;
                } catch (Throwable ignored) {
                    // some drawables may depend on theme attributes; skip them
                }
            }
            refNames = java.util.Arrays.copyOf(names, n);
            refIcons = java.util.Arrays.copyOf(icons, n);
            refMasks = java.util.Arrays.copyOf(masks, n);
            loadNote = "refs=" + n + "/" + NAMES.length;
        } catch (Throwable t) {
            refNames = new String[0];
            loadNote = "load failed: " + t.getClass().getSimpleName();
        }
        Log.i("OpenF3Nav", "MapsIconMatcher " + loadNote);
    }

    /** Returns the best matching maneuver, or null if Maps icons are unavailable / no confident match. */
    static Match match(Context ctx, Icon largeIcon) {
        if (largeIcon == null) return null;
        ensureLoaded(ctx);
        if (refMasks == null || refMasks.length == 0) return null;
        try {
            Drawable d = largeIcon.loadDrawable(ctx);
            if (d == null) return null;
            float[] m = maskOf(render(d));
            if (m == null) return null;
            int best = -1;
            float bestScore = -1f;
            for (int i = 0; i < refMasks.length; i++) {
                float s = dot(m, refMasks[i]);
                if (s > bestScore) { bestScore = s; best = i; }
            }
            if (best < 0 || bestScore < MIN_SCORE) {
                return new Match(-1, best >= 0 ? refNames[best] : "none", bestScore);
            }
            return new Match(refIcons[best], refNames[best], bestScore);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap render(Drawable d) {
        Bitmap bmp = Bitmap.createBitmap(R, R, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        d.setBounds(0, 0, R, R);
        d.draw(c);
        return bmp;
    }

    private static float dot(float[] a, float[] b) {
        float s = 0f;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    /**
     * Foreground mask (alpha, or contrast vs. dominant background for opaque icons), cropped to its
     * bounding box, resampled to GxG keeping aspect ratio and L2-normalised.
     */
    private static float[] maskOf(Bitmap bmp) {
        try {
            int[] argb = new int[R * R];
            bmp.getPixels(argb, 0, R, 0, 0, R, R);
            int[] hist = new int[256];
            int min = 255, max = 0, visible = 0, transparent = 0;
            for (int px : argb) {
                int a = px >>> 24;
                if (a < 16) {
                    transparent++;
                } else {
                    int y = (77 * ((px >>> 16) & 255) + 150 * ((px >>> 8) & 255) + 29 * (px & 255)) >>> 8;
                    hist[y]++;
                    if (y < min) min = y;
                    if (y > max) max = y;
                    visible++;
                }
            }
            if (visible == 0) return null;
            float[] fg = new float[R * R];
            if (transparent > argb.length / 20) {
                for (int i = 0; i < argb.length; i++) fg[i] = (argb[i] >>> 24) / 255f;
                if (max - min >= 32) {
                    // transparent icon with dark/light details: keep alpha-weighted contrast
                    int bg = 0;
                    for (int i = 1; i < 256; i++) if (hist[i] > hist[bg]) bg = i;
                    int range = Math.max(1, Math.max(Math.abs(max - bg), Math.abs(min - bg)));
                    for (int i = 0; i < argb.length; i++) {
                        int a = argb[i] >>> 24;
                        int y = (77 * ((argb[i] >>> 16) & 255) + 150 * ((argb[i] >>> 8) & 255) + 29 * (argb[i] & 255)) >>> 8;
                        float c = Math.min(1f, Math.abs(y - bg) / (float) range);
                        fg[i] = c * a / 255f;
                    }
                }
            } else if (max - min >= 32) {
                int bg = 0;
                for (int i = 1; i < 256; i++) if (hist[i] > hist[bg]) bg = i;
                int range = Math.max(1, Math.max(Math.abs(max - bg), Math.abs(min - bg)));
                for (int i = 0; i < argb.length; i++) {
                    int y = (77 * ((argb[i] >>> 16) & 255) + 150 * ((argb[i] >>> 8) & 255) + 29 * (argb[i] & 255)) >>> 8;
                    fg[i] = Math.min(1f, Math.abs(y - bg) / (float) range);
                }
            } else {
                return null;
            }

            int x0 = R, y0 = R, x1 = -1, y1 = -1;
            for (int y = 0; y < R; y++) {
                for (int x = 0; x < R; x++) {
                    if (fg[y * R + x] > 0.25f) {
                        if (x < x0) x0 = x;
                        if (x > x1) x1 = x;
                        if (y < y0) y0 = y;
                        if (y > y1) y1 = y;
                    }
                }
            }
            if (x1 < x0 || y1 < y0) return null;
            int w = x1 - x0 + 1, h = y1 - y0 + 1;
            if (w < 6 || h < 6) return null;
            int side = Math.max(w, h);
            float ox = x0 - (side - w) / 2f;
            float oy = y0 - (side - h) / 2f;
            float cell = side / (float) G;
            float[] out = new float[G * G];
            double norm = 0;
            for (int gy = 0; gy < G; gy++) {
                for (int gx = 0; gx < G; gx++) {
                    float sx0 = ox + gx * cell, sy0 = oy + gy * cell;
                    int ix0 = Math.max(0, (int) Math.floor(sx0)), iy0 = Math.max(0, (int) Math.floor(sy0));
                    int ix1 = Math.min(R - 1, (int) Math.ceil(sx0 + cell) - 1);
                    int iy1 = Math.min(R - 1, (int) Math.ceil(sy0 + cell) - 1);
                    float sum = 0f;
                    int cnt = 0;
                    for (int yy = iy0; yy <= iy1; yy++) {
                        for (int xx = ix0; xx <= ix1; xx++) {
                            sum += fg[yy * R + xx];
                            cnt++;
                        }
                    }
                    float v = cnt > 0 ? sum / cnt : 0f;
                    out[gy * G + gx] = v;
                    norm += v * v;
                }
            }
            if (norm <= 1e-6) return null;
            float inv = (float) (1.0 / Math.sqrt(norm));
            for (int i = 0; i < out.length; i++) out[i] *= inv;
            return out;
        } finally {
            bmp.recycle();
        }
    }
}
