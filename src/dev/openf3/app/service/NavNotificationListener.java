package dev.openf3.app.service;

import android.app.Notification;
import android.app.Person;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import dev.openf3.app.data.Prefs;
import dev.openf3.app.proto.F3Nav;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Privacy-filtered local NotificationListenerService that reads ONLY:
 * - Google Maps / OsmAnd turn-by-turn navigation notifications
 * - Incoming call notifications (CATEGORY_CALL) for caller ID on the TFT
 * Local-only listener, zero access to other notifications, zero caller-ID logging.
 */
public final class NavNotificationListener extends NotificationListenerService {
    private static final String PKG_GMAPS       = "com.google.android.apps.maps";
    private static final String PKG_OSMAND      = "net.osmand";
    private static final String PKG_OSMAND_PLUS = "net.osmand.plus";

    private static final Pattern PAT_DIST = Pattern.compile(
            "(\\d+(?:[.,]\\d+)?)\\s*(km|m)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_DUR_HM = Pattern.compile(
            "(\\d+)\\s*(?:h|hr|hrs|std\\.?)\\s*(\\d+)?\\s*(?:min\\.?)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_DUR_M = Pattern.compile(
            "(\\d+)\\s*min\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_ETA = Pattern.compile(
            "(?:arrive|arrival|ankunft|eta)[^\\d]{0,10}(\\d{1,2}):(\\d{2})(?:\\s*(am|pm))?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PAT_ROAD = Pattern.compile(
            "(?:\\bonto\\b|\\btowards?\\b|\\bin\\s+richtung\\b|\\brichtung\\b|\\bauf\\b)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE);

    private String activeCallKey = null;
    private String lastCallName = "";
    private String activeNavKey = null;

    private static boolean isNavPkg(String pkg) {
        return PKG_GMAPS.equals(pkg) || PKG_OSMAND.equals(pkg) || PKG_OSMAND_PLUS.equals(pkg);
    }

    private static boolean isCallNotification(Notification n) {
        return n != null && Notification.CATEGORY_CALL.equals(n.category);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i("OpenF3Nav", "Listener connected");
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn != null && (isNavPkg(sbn.getPackageName()) || isCallNotification(sbn.getNotification()))) {
                        onNotificationPosted(sbn);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w("OpenF3Nav", "active scan err: " + t.getMessage());
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        Notification n = sbn.getNotification();
        if (n == null) return;

        if (isCallNotification(n)) {
            handleCallNotification(sbn, n);
            return;
        }
        if (!isNavPkg(sbn.getPackageName())) return;
        Prefs prefs = new Prefs(this);
        if (!prefs.isNavMirrorEnabled() && !prefs.isNavHudEnabled()) {
            Log.i("OpenF3Nav", "Ignored Maps notif: mirror & HUD switches are OFF");
            return;
        }

        if (n.extras == null) return;
        // Skip non-ongoing summary/review notifications from Maps.
        if ((n.flags & Notification.FLAG_ONGOING_EVENT) == 0) return;

        ParsedNav parsed = parseExtras(n.extras);
        if (parsed == null) {
            Log.i("OpenF3Nav", "Could not parse Maps notif: title=" + n.extras.getCharSequence(Notification.EXTRA_TITLE)
                    + " text=" + n.extras.getCharSequence(Notification.EXTRA_TEXT)
                    + " sub=" + n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
            // Even before Maps acquires a GPS fix / first maneuver (e.g. indoors), ongoing
            // CATEGORY_NAVIGATION proves navigation is active so the Floating HUD can appear.
            if (Notification.CATEGORY_NAVIGATION.equals(n.category)) {
                activeNavKey = sbn.getKey();
                startServiceSafe(new Intent(this, ScooterService.class).setAction(ScooterService.ACTION_NAV_HUD_ACTIVE));
            }
            return;
        }
        activeNavKey = sbn.getKey();
        int finalIcon = parsed.icon > 0 ? parsed.icon : F3Nav.ARROW_STRAIGHT;
        String src = parsed.icon > 0 ? (parsed.icon == F3Nav.ARROW_STRAIGHT ? "textStraight" : "text") : "fallback";
        String iconDbg = "skip";
        // 1) Exact match against Google Maps' own installed maneuver drawables (slight turns, roundabouts, ...).
        MapsIconMatcher.Match mm = MapsIconMatcher.match(this, n.getLargeIcon());
        if (mm != null) {
            iconDbg = String.format(Locale.US, "match=%s %.2f", mm.name, mm.score);
            if (mm.icon > 0) {
                finalIcon = mm.icon;
                src = "mapsIcon";
            }
        }
        // 2) Geometric fallback if the exact matcher is unavailable or unsure.
        if (!"mapsIcon".equals(src) && (parsed.icon < 0 || parsed.icon == F3Nav.ARROW_STRAIGHT)) {
            IconResult ir = classifyLargeIcon(n.getLargeIcon());
            iconDbg += " | " + ir.dbg;
            if (ir.icon > 0 && (parsed.icon < 0 || ir.icon != F3Nav.ARROW_STRAIGHT)) {
                finalIcon = ir.icon;
                src = "icon";
            }
        }
        Log.i("OpenF3Nav", "Parsed icon=" + finalIcon + " src=" + src + " step=" + parsed.stepM + "m rem="
                + parsed.remainingM + "m " + parsed.remainingS + "s road=" + parsed.road
                + " | title=" + n.extras.getCharSequence(Notification.EXTRA_TITLE)
                + " text=" + n.extras.getCharSequence(Notification.EXTRA_TEXT)
                + " | " + iconDbg);

        Intent i = new Intent(this, ScooterService.class)
                .setAction(ScooterService.ACTION_NAV_UPDATE)
                .putExtra(ScooterService.EXTRA_NAV_ICON, finalIcon)
                .putExtra(ScooterService.EXTRA_NAV_STEP_M, parsed.stepM)
                .putExtra(ScooterService.EXTRA_NAV_REM_M, parsed.remainingM)
                .putExtra(ScooterService.EXTRA_NAV_REM_S, parsed.remainingS)
                .putExtra(ScooterService.EXTRA_NAV_ROAD, parsed.road);
        startServiceSafe(i);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        String key = sbn.getKey();
        if (activeCallKey != null && activeCallKey.equals(key)) {
            clearActiveCall(true);
            return;
        }
        if (!isNavPkg(sbn.getPackageName())) return;
        // Ignore transient/non-navigation notifications removed by Maps while real navigation stays active.
        if (activeNavKey != null && !activeNavKey.equals(key)) return;
        Notification rn = sbn.getNotification();
        if (activeNavKey == null && rn != null && (rn.flags & Notification.FLAG_ONGOING_EVENT) == 0) return;
        activeNavKey = null;
        Prefs prefs = new Prefs(this);
        if (!prefs.isNavMirrorEnabled() && !prefs.isNavHudEnabled()) return;
        startServiceSafe(new Intent(this, ScooterService.class).setAction(ScooterService.ACTION_NAV_STOP));
    }

    private void handleCallNotification(StatusBarNotification sbn, Notification n) {
        String key = sbn.getKey();
        Prefs prefs = new Prefs(this);
        if (!prefs.isNavMirrorEnabled()) return;
        Bundle ex = n.extras;
        if (ex == null) return;

        // If a ringing notification drops FLAG_ONGOING_EVENT (e.g. turned into missed call), count as missed.
        if ((n.flags & Notification.FLAG_ONGOING_EVENT) == 0) {
            if (key != null && key.equals(activeCallKey)) clearActiveCall(true);
            return;
        }

        if (Build.VERSION.SDK_INT >= 31) {
            int callType = ex.getInt(Notification.EXTRA_CALL_TYPE, -1);
            if (callType == Notification.CallStyle.CALL_TYPE_ONGOING
                    || callType == Notification.CallStyle.CALL_TYPE_SCREENING) {
                if (key != null && key.equals(activeCallKey)) clearActiveCall(false);
                return;
            }
            if (callType < 0 && looksNonRinging(ex)) {
                if (key != null && key.equals(activeCallKey)) clearActiveCall(false);
                return;
            }
        } else if (looksNonRinging(ex)) {
            if (key != null && key.equals(activeCallKey)) clearActiveCall(false);
            return;
        }

        String caller = extractCallerName(ex);
        if (key != null && key.equals(activeCallKey) && caller.equals(lastCallName)) {
            return;
        }
        activeCallKey = key;
        lastCallName = caller;
        Log.i("OpenF3Nav", "Incoming call start");
        startServiceSafe(new Intent(this, ScooterService.class)
                .setAction(ScooterService.ACTION_CALL_START)
                .putExtra(ScooterService.EXTRA_CALL_NAME, caller));
    }

    private void clearActiveCall(boolean missed) {
        activeCallKey = null;
        lastCallName = "";
        Log.i("OpenF3Nav", "Incoming call end missed=" + missed);
        startServiceSafe(new Intent(this, ScooterService.class)
                .setAction(ScooterService.ACTION_CALL_END)
                .putExtra(ScooterService.EXTRA_CALL_MISSED, missed));
    }

    private static boolean looksNonRinging(Bundle ex) {
        CharSequence t = ex.getCharSequence(Notification.EXTRA_TEXT);
        if (t == null) return false;
        String low = t.toString().toLowerCase(Locale.ROOT);
        return low.contains("ongoing") || low.contains("active call")
                || low.contains("aktiver anruf") || low.contains("laufender anruf")
                || low.contains("dialing") || low.contains("calling") || low.contains("wählt")
                || low.contains("missed") || low.contains("verpasst");
    }

    @SuppressWarnings("deprecation")
    private static String extractCallerName(Bundle ex) {
        String name = null;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                Person p = ex.getParcelable(Notification.EXTRA_CALL_PERSON);
                if (p != null && p.getName() != null) {
                    name = p.getName().toString();
                }
            } catch (Throwable ignored) {}
        }
        if (name == null || name.trim().isEmpty()) {
            CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE);
            if (title != null) name = title.toString();
        }
        String clean = sanitizeCaller(name);
        return clean.isEmpty() ? "Call" : clean;
    }

    /**
     * Strip invisible bidi/format/control chars (e.g. U+202A/U+202C from Google Dialer) and emojis
     * that render as tofu on the scooter TFT, while keeping normal spacing (e.g. country code).
     */
    private static String sanitizeCaller(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r' || cp == '\n' || cp == '\t' || Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') sb.append(' ');
                continue;
            }
            int type = Character.getType(cp);
            if (type == Character.FORMAT || type == Character.CONTROL || type == Character.SURROGATE
                    || type == Character.PRIVATE_USE || type == Character.OTHER_SYMBOL) {
                continue;
            }
            // Keep printable ASCII + Latin-1 letters (e.g. German umlauts).
            if ((cp >= 0x20 && cp <= 0x7E) || (cp >= 0xC0 && cp <= 0xFF)) {
                sb.append((char) cp);
            }
        }
        return sb.toString().trim();
    }

    private void startServiceSafe(Intent i) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Throwable ignored) {}
    }

    public static final class ParsedNav {
        public final int icon;
        public final int stepM;
        public final int remainingM;
        public final int remainingS;
        public final String road;

        public ParsedNav(int icon, int stepM, int remainingM, int remainingS, String road) {
            this.icon = icon;
            this.stepM = stepM;
            this.remainingM = remainingM;
            this.remainingS = remainingS;
            this.road = road;
        }
    }

    private static ParsedNav parseExtras(Bundle ex) {
        List<String> lines = new ArrayList<>();
        addNonEmpty(lines, ex.getCharSequence(Notification.EXTRA_TITLE));
        addNonEmpty(lines, ex.getCharSequence(Notification.EXTRA_TITLE_BIG));
        addNonEmpty(lines, ex.getCharSequence(Notification.EXTRA_TEXT));
        addNonEmpty(lines, ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
        addNonEmpty(lines, ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
        CharSequence[] textLines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (textLines != null) {
            for (CharSequence cs : textLines) addNonEmpty(lines, cs);
        }
        return parseLines(lines, System.currentTimeMillis());
    }

    private static void addNonEmpty(List<String> out, CharSequence cs) {
        if (cs == null) return;
        String s = cs.toString().replace('\u00A0', ' ').trim();
        if (!s.isEmpty()) out.add(s);
    }

    /** Pure Java parser (also easy to unit test directly on JVM). */
    public static ParsedNav parseLines(List<String> lines, long nowMs) {
        if (lines.isEmpty()) return null;

        int icon = -1;
        int stepM = -1;
        int remM = -1;
        int remS = -1;
        String road = "";

        for (String raw : lines) {
            String[] parts = raw.split("\\s*[·•|\\n]\\s*");
            for (String part : parts) {
                String p = part.trim();
                if (p.isEmpty()) continue;
                String low = p.toLowerCase(Locale.ROOT);

                // Duration / ETA
                if (remS < 0) {
                    int dur = parseDurationSec(low);
                    if (dur >= 0) {
                        remS = dur;
                        // Distance in the same summary segment (e.g. "12 min (2.4 km)") is remaining distance.
                        int d = parseDistanceM(p);
                        if (d >= 0) remM = d;
                        continue;
                    }
                    int eta = parseEtaSec(low, nowMs);
                    if (eta >= 0) {
                        remS = eta;
                        continue;
                    }
                }

                // Step maneuver icon: never let generic STRAIGHT ("richtung"/"head"/"weiter") block a real turn.
                int candIcon = detectArrow(low);
                if (candIcon > 0) {
                    if (icon < 0 || (icon == F3Nav.ARROW_STRAIGHT && candIcon != F3Nav.ARROW_STRAIGHT)) {
                        icon = candIcon;
                    }
                }

                int d = parseDistanceM(p);
                if (d >= 0) {
                    if (stepM < 0) stepM = d;
                    else if (remM < 0) remM = d;
                }

                if (road.isEmpty()) {
                    Matcher mr = PAT_ROAD.matcher(p);
                    if (mr.find()) {
                        road = mr.group(1).trim();
                    }
                }
            }
        }

        // Require at least a recognized maneuver or distance so non-navi alerts are ignored.
        // Leave icon == -1 if no text cue matched so onNotificationPosted can classify n.getLargeIcon().
        if (icon < 0 && stepM < 0) return null;
        if (stepM < 0) stepM = 0;
        if (remM < 0) remM = stepM;
        if (remS < 0) remS = 0;
        if (road.isEmpty()) {
            // Fallback: use first line that isn't purely a distance/duration/ETA
            for (String l : lines) {
                String low = l.toLowerCase(Locale.ROOT);
                if (!low.startsWith("arrive") && !low.startsWith("ankunft") && parseDurationSec(low) < 0) {
                    String cleaned = l.replaceAll("^\\d+(?:[.,]\\d+)?\\s*(?:km|m)\\s*[·•-]?\\s*", "").trim();
                    if (!cleaned.isEmpty()) {
                        road = cleaned;
                        break;
                    }
                }
            }
        }
        return new ParsedNav(icon, stepM, remM, remS, road);
    }

    private static int parseDistanceM(String s) {
        Matcher m = PAT_DIST.matcher(s);
        if (!m.find()) return -1;
        String num = m.group(1).replace(',', '.');
        try {
            double val = Double.parseDouble(num);
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            return (int) Math.round("km".equals(unit) ? val * 1000.0 : val);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int parseDurationSec(String low) {
        Matcher hm = PAT_DUR_HM.matcher(low);
        if (hm.find()) {
            int h = Integer.parseInt(hm.group(1));
            int m = hm.group(2) != null ? Integer.parseInt(hm.group(2)) : 0;
            return h * 3600 + m * 60;
        }
        Matcher mm = PAT_DUR_M.matcher(low);
        if (mm.find()) {
            return Integer.parseInt(mm.group(1)) * 60;
        }
        return -1;
    }

    private static int parseEtaSec(String low, long nowMs) {
        Matcher m = PAT_ETA.matcher(low);
        if (!m.find()) return -1;
        int hh = Integer.parseInt(m.group(1));
        int mm = Integer.parseInt(m.group(2));
        String ap = m.group(3);
        if (ap != null) {
            if ("pm".equals(ap) && hh < 12) hh += 12;
            if ("am".equals(ap) && hh == 12) hh = 0;
        }
        if (hh > 23 || mm > 59) return -1;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        int curMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        int etaMin = hh * 60 + mm;
        int diffMin = etaMin - curMin;
        if (diffMin < -10) diffMin += 24 * 60; // crossed midnight
        if (diffMin < 0) diffMin = 0;
        if (diffMin > 12 * 60) return -1; // stale ETA
        return diffMin * 60;
    }

    private static int detectArrow(String low) {
        if (low.contains("u-turn") || low.contains("uturn") || low.contains("wenden")) {
            return F3Nav.ARROW_UTURN;
        }
        if (low.contains("roundabout") || low.contains("kreisverkehr") || low.contains("ausfahrt")) {
            if (low.contains("straight") || low.contains("geradeaus")) {
                return F3Nav.ARROW_ROUNDABOUT_STRAIGHT;
            }
            return F3Nav.ARROW_ROUNDABOUT;
        }
        if (low.contains("tunnel")) {
            return F3Nav.ARROW_TUNNEL;
        }
        if (low.contains("sharp left") || low.contains("scharf links")) {
            return F3Nav.ARROW_SHARP_LEFT;
        }
        if (low.contains("sharp right") || low.contains("scharf rechts")) {
            return F3Nav.ARROW_SHARP_RIGHT;
        }
        if (low.contains("slight left") || low.contains("keep left")
                || low.contains("links halten") || low.contains("halb links") || low.contains("halblinks")) {
            return F3Nav.ARROW_SLIGHT_LEFT;
        }
        if (low.contains("slight right") || low.contains("keep right")
                || low.contains("rechts halten") || low.contains("halb rechts") || low.contains("halbrechts")) {
            return F3Nav.ARROW_SLIGHT_RIGHT;
        }
        if (low.contains("turn left") || low.contains("links abbiegen") || low.contains("linksabbiegen")
                || low.matches(".*\\bleft\\b.*") || low.matches(".*\\blinks\\b.*")) {
            return F3Nav.ARROW_LEFT;
        }
        if (low.contains("turn right") || low.contains("rechts abbiegen") || low.contains("rechtsabbiegen")
                || low.matches(".*\\bright\\b.*") || low.matches(".*\\brechts\\b.*")) {
            return F3Nav.ARROW_RIGHT;
        }
        if (low.contains("you have arrived") || low.contains("ziel erreicht")
                || low.contains("angekommen") || low.contains("destination is")) {
            return F3Nav.ARROW_ARRIVE;
        }
        if (low.contains("continue") || low.contains("straight") || low.contains("head ")
                || low.contains("geradeaus") || low.contains("weiter") || low.contains("richtung")) {
            return F3Nav.ARROW_STRAIGHT;
        }
        return -1;
    }

    private static final class IconResult {
        final int icon;
        final String dbg;
        IconResult(int icon, String dbg) { this.icon = icon; this.dbg = dbg; }
    }

    /**
     * Pure-Java geometric classifier for Google Maps 48x48 monochrome maneuver bitmaps
     * (zero ML/TFLite dependencies). Returns -1 if icon is missing or blank.
     */
    private IconResult classifyLargeIcon(Icon largeIcon) {
        if (largeIcon == null) return new IconResult(-1, "icon=null");
        final int N = 48;
        Bitmap bmp = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888);
        try {
            Drawable d = largeIcon.loadDrawable(this);
            if (d == null) return new IconResult(-1, "icon=nodrawable");
            Canvas cv = new Canvas(bmp);
            cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
            d.setBounds(0, 0, N, N);
            d.draw(cv);
            int[] argb = new int[N * N];
            bmp.getPixels(argb, 0, N, 0, 0, N, N);

            // Normalize to foreground intensity 0..255 (handles light/dark & transparent icons).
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
            if (visible == 0) return new IconResult(-1, "icon=empty");
            int[] gray = new int[N * N];
            if (max - min >= 32) {
                int bg = 0;
                for (int i = 1; i < 256; i++) if (hist[i] > hist[bg]) bg = i;
                int range = Math.max(1, Math.max(Math.abs(max - bg), Math.abs(min - bg)));
                for (int i = 0; i < argb.length; i++) {
                    int a = argb[i] >>> 24;
                    int y = (77 * ((argb[i] >>> 16) & 255) + 150 * ((argb[i] >>> 8) & 255) + 29 * (argb[i] & 255)) >>> 8;
                    gray[i] = Math.min(255, Math.abs(y - bg) * 255 / range) * a / 255;
                }
            } else if (transparent > argb.length / 20) {
                for (int i = 0; i < argb.length; i++) gray[i] = argb[i] >>> 24;
            } else {
                return new IconResult(-1, "icon=flat");
            }

            int fgCount = 0;
            double topX = 0, topN = 0, botX = 0, botN = 0;
            for (int y = 0; y < N; y++) {
                for (int x = 0; x < N; x++) {
                    if (gray[y * N + x] > 48) {
                        fgCount++;
                        if (y < 22) { topX += x; topN++; }
                        if (y >= 32) { botX += x; botN++; }
                    }
                }
            }
            if (fgCount < 25 || fgCount > (N * N * 9) / 10 || topN < 8 || botN < 5) {
                return new IconResult(-1, "icon=badfg(" + fgCount + ")");
            }
            double topCx = topX / topN;
            double botCx = botX / botN;
            double dx = topCx - botCx;

            // Detect U-turn: two distinct separated vertical legs across mid rows.
            int twoLegRows = 0;
            for (int y = 20; y <= 30; y++) {
                int runs = 0;
                boolean inRun = false;
                int gap = 0;
                for (int x = 0; x < N; x++) {
                    boolean on = gray[y * N + x] > 48;
                    if (on) {
                        if (!inRun) {
                            if (runs == 0 || gap >= 4) runs++;
                            inRun = true;
                        }
                        gap = 0;
                    } else {
                        inRun = false;
                        gap++;
                    }
                }
                if (runs >= 2) twoLegRows++;
            }

            int upperLeft = 0, upperRight = 0;
            for (int y = 0; y < 28; y++) {
                for (int x = 0; x < N; x++) {
                    if (gray[y * N + x] > 48) {
                        if (x < botCx - 1) upperLeft++;
                        else if (x > botCx + 1) upperRight++;
                    }
                }
            }
            double skew = (upperRight - upperLeft) / (double) Math.max(1, upperRight + upperLeft);

            int guess;
            // Live-verified on Google Maps 63x63 icons: left/right turns have dx=+-20.8, skew=+-0.97
            // (and their lower arrowhead wing triggers leg=9), whereas straight has dx=0, skew=0, leg=2.
            if (dx <= -10.0 || skew <= -0.55) {
                guess = F3Nav.ARROW_LEFT;
            } else if (dx >= 10.0 || skew >= 0.55) {
                guess = F3Nav.ARROW_RIGHT;
            } else if (twoLegRows >= 6) {
                guess = F3Nav.ARROW_UTURN;
            } else if (dx <= -2.5 || skew <= -0.22) {
                guess = F3Nav.ARROW_SLIGHT_LEFT;
            } else if (dx >= 2.5 || skew >= 0.22) {
                guess = F3Nav.ARROW_SLIGHT_RIGHT;
            } else {
                guess = F3Nav.ARROW_STRAIGHT;
            }
            String dbg = String.format(Locale.US, "icon=%d(fg=%d dx=%.1f skew=%.2f leg=%d)",
                    guess, fgCount, dx, skew, twoLegRows);
            return new IconResult(guess, dbg);
        } catch (Throwable t) {
            return new IconResult(-1, "icon=err(" + t.getClass().getSimpleName() + ")");
        } finally {
            bmp.recycle();
        }
    }
}
