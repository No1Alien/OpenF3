package dev.openf3.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Insets;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import dev.openf3.app.data.ExportProvider;
import dev.openf3.app.data.OsmTileCache;
import dev.openf3.app.data.TripStore;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Zero-library ride viewer with summary stats, native Canvas Speed/Power/Battery/Voltage curves,
 * opportunistic color-coded GPS route plot, and CSV/GPX Share export.
 */
public final class RideDetailActivity extends Activity {
    public static final String EXTRA_TRIP_ID = "trip_id";

    private static final int BG       = 0xFF0D1117;
    private static final int CARD     = 0xFF161B22;
    private static final int BORDER   = 0xFF2B313A;
    private static final int TEXT     = 0xFFF0F6FC;
    private static final int MUTED    = 0xFF8B949E;
    private static final int GREEN    = 0xFF3FB950;
    private static final int BLUE     = 0xFF58A6FF;
    private static final int AMBER    = 0xFFD29922;
    private static final int RED      = 0xFFDA3633;
    private static final int CHIP_OFF = 0xFF21262D;
    private static final int DARK_TXT = 0xFF0D1117;

    private TripStore tripStore;
    private TripStore.Trip trip;
    private List<TripStore.Sample> samples = new ArrayList<>();
    private RouteMapView routeView;
    private ColorLegendView legendView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        tripStore = new TripStore(this);
        long tripId = getIntent().getLongExtra(EXTRA_TRIP_ID, -1L);
        trip = tripStore.getTrip(tripId);
        if (trip == null) {
            finish();
            return;
        }
        samples = tripStore.getSamples(tripId);
        setContentView(buildUi());
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundRect(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private TextView txt(String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        return tv;
    }

    private Button pillBtn(String label, int bg, int fg, int stroke, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(bg, stroke, 10));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(onClick);
        return b;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundRect(CARD, BORDER, 16));
        c.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private View buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setClipToPadding(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int baseH = dp(16), baseT = dp(14), baseB = dp(24);
        root.setPadding(baseH, baseT, baseH, baseB);
        sv.addView(root);

        if (Build.VERSION.SDK_INT >= 30) {
            sv.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets ins = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                root.setPadding(baseH + ins.left, baseT + ins.top, baseH + ins.right, baseB + ins.bottom);
                return insets;
            });
        }

        // Header
        SimpleDateFormat fmt = new SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.US);
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(12);
        hdr.setLayoutParams(hlp);
        Button btnBack = pillBtn("← Back", CHIP_OFF, TEXT, BORDER, v -> finish());
        btnBack.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        hdr.addView(btnBack);
        TextView title = txt("  Ride " + fmt.format(new Date(trip.startMs)), 16, TEXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(title);
        root.addView(hdr);

        // Compute stats from samples
        int maxSpdRaw = 0, maxPwrW = 0, maxRegenW = 0, minTempC10 = Integer.MAX_VALUE, maxTempC10 = Integer.MIN_VALUE;
        int minBmsC = Integer.MAX_VALUE, maxBmsC = Integer.MIN_VALUE;
        boolean anyBmsTemp = false;
        long sumSpd = 0, sumPwr = 0;
        int spdCnt = 0, pwrCnt = 0, gpsCnt = 0;
        for (TripStore.Sample s : samples) {
            if (s.speedRaw > maxSpdRaw) maxSpdRaw = s.speedRaw;
            if (s.speedRaw > 0) { sumSpd += s.speedRaw; spdCnt++; }
            if (s.powerW > maxPwrW) maxPwrW = s.powerW;
            if (s.powerW < -maxRegenW) maxRegenW = -s.powerW;
            if (s.powerW > 5) { sumPwr += s.powerW; pwrCnt++; }
            if (s.tempC10 < minTempC10) minTempC10 = s.tempC10;
            if (s.tempC10 > maxTempC10) maxTempC10 = s.tempC10;
            if (s.hasBmsTemp) {
                anyBmsTemp = true;
                if (s.bmsTempC < minBmsC) minBmsC = s.bmsTempC;
                if (s.bmsTempC > maxBmsC) maxBmsC = s.bmsTempC;
            }
            if (s.hasGps) gpsCnt++;
        }
        long mins = Math.max(1, (trip.endMs - trip.startMs) / 60_000L);
        double avgSpd = spdCnt > 0 ? (sumSpd / (double) spdCnt) / 10.0 : ((trip.distDm / 10.0) / (mins / 60.0));
        double avgPwr = pwrCnt > 0 ? (sumPwr / (double) pwrCnt) : 0.0;

        // Summary card
        LinearLayout sum = card();
        sum.addView(txt(String.format(Locale.US, "%.1f km", trip.distDm / 10.0), 34, TEXT, true));
        sum.addView(txt(String.format(Locale.US, "%d min · %d%% → %d%% (used %d%%) · %d samples%s",
                mins, trip.startSoc, trip.endSoc, Math.max(0, trip.startSoc - trip.endSoc),
                samples.size(), gpsCnt >= 2 ? " · " + gpsCnt + " GPS pts" : ""),
                12, MUTED, false));
        LinearLayout sr = new LinearLayout(this);
        sr.setOrientation(LinearLayout.HORIZONTAL);
        sr.setPadding(0, dp(10), 0, 0);
        addMini(sr, "AVG / MAX SPD", String.format(Locale.US, "%.1f / %.1f", avgSpd, maxSpdRaw / 10.0), false);
        addMini(sr, "AVG / PEAK W", maxRegenW > 5
                ? String.format(Locale.US, "%.0f / %d / -%d W", avgPwr, maxPwrW, maxRegenW)
                : String.format(Locale.US, "%.0f / %d W", avgPwr, maxPwrW), false);
        String tStr = samples.isEmpty() ? "—"
                : (anyBmsTemp
                        ? String.format(Locale.US, "%.0f–%.0f° / %d–%d°", minTempC10 / 10.0, maxTempC10 / 10.0, minBmsC, maxBmsC)
                        : String.format(Locale.US, "%.0f–%.0f°C", minTempC10 / 10.0, maxTempC10 / 10.0));
        addMini(sr, anyBmsTemp ? "BODY / BMS" : "TEMP", tStr, true);
        sum.addView(sr);
        root.addView(sum);

        // Route Map Card (if GPS points exist)
        if (gpsCnt >= 2) {
            LinearLayout mapCard = card();
            LinearLayout mHdr = new LinearLayout(this);
            mHdr.setOrientation(LinearLayout.HORIZONTAL);
            mHdr.setGravity(Gravity.CENTER_VERTICAL);
            TextView ml = txt("GPS ROUTE", 11, MUTED, true);
            ml.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button btnFit = pillBtn("Fit", CHIP_OFF, TEXT, BORDER, v -> {
                if (routeView != null) routeView.resetView();
            });
            btnFit.setTextSize(11);
            LinearLayout.LayoutParams fitLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
            fitLp.rightMargin = dp(6);
            btnFit.setLayoutParams(fitLp);

            Button btnTheme = pillBtn("Dark", CHIP_OFF, TEXT, BORDER, v -> {
                if (routeView == null) return;
                boolean dark = !routeView.darkMap;
                routeView.setDarkMap(dark);
                ((Button) v).setText(dark ? "Dark" : "Light");
            });
            btnTheme.setTextSize(11);
            LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
            thLp.rightMargin = dp(6);
            btnTheme.setLayoutParams(thLp);

            Button btnColor = pillBtn("Speed", CHIP_OFF, TEXT, BORDER, v -> {
                if (routeView == null) return;
                boolean byPower = !routeView.colorByPower;
                routeView.setColorByPower(byPower);
                if (legendView != null) legendView.setByPower(byPower);
                ((Button) v).setText(byPower ? "Power" : "Speed");
            });
            btnColor.setTextSize(11);
            btnColor.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));

            mHdr.addView(ml);
            mHdr.addView(btnFit);
            mHdr.addView(btnTheme);
            mHdr.addView(btnColor);
            mapCard.addView(mHdr);

            routeView = new RouteMapView(this, samples);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
            mlp.topMargin = dp(10);
            mlp.bottomMargin = dp(8);
            routeView.setLayoutParams(mlp);
            mapCard.addView(routeView);

            legendView = new ColorLegendView(this);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
            llp.bottomMargin = dp(4);
            legendView.setLayoutParams(llp);
            mapCard.addView(legendView);

            mapCard.addView(txt("Pinch/drag to zoom · Green dot = start · Amber dot = end", 11, MUTED, false));
            root.addView(mapCard);
        }

        // Charts
        if (samples.size() >= 2) {
            float[] spdArr = new float[samples.size()];
            float[] pwrArr = new float[samples.size()];
            float[] socArr = new float[samples.size()];
            float[] vltArr = new float[samples.size()];
            float[] tmpArr = new float[samples.size()];
            float[] bmsTmpArr = anyBmsTemp ? new float[samples.size()] : null;
            for (int i = 0; i < samples.size(); i++) {
                TripStore.Sample s = samples.get(i);
                spdArr[i] = s.speedRaw / 10f;
                pwrArr[i] = s.powerW;
                socArr[i] = s.soc;
                vltArr[i] = s.voltC100 / 100f;
                tmpArr[i] = s.tempC10 / 10f;
                if (bmsTmpArr != null) {
                    bmsTmpArr[i] = s.hasBmsTemp ? s.bmsTempC : Float.NaN;
                }
            }
            addChartCard(root, "SPEED CURVE (km/h)", spdArr, BLUE, null, 0, null, null, 22f, "km/h");
            addChartCard(root, "POWER CURVE (W)", pwrArr, AMBER, null, 0, null, null, 1200f, "W");
            addChartCard(root, "BATTERY (%)", socArr, GREEN, null, 0, null, null, 100f, "%");
            addChartCard(root, "PACK VOLTAGE (V)", vltArr, 0xFFBC8CFF, null, 0, null, null, 55f, "V");
            addChartCard(root, "TEMPERATURE (°C)", tmpArr, 0xFFF78166,
                    bmsTmpArr, 0xFF56D4DD, "Body", anyBmsTemp ? "BMS" : null, 35f, "°C");
        } else {
            LinearLayout empty = card();
            empty.addView(txt("Not enough telemetry samples recorded yet for curves.", 13, MUTED, false));
            root.addView(empty);
        }

        // Actions: Export CSV / Export GPX / Delete
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCsv = pillBtn("Export CSV", BLUE, DARK_TXT, 0, v -> shareExport("csv"));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        cLp.rightMargin = dp(8);
        btnCsv.setLayoutParams(cLp);
        Button btnGpx = pillBtn("Export GPX", gpsCnt >= 2 ? GREEN : CHIP_OFF,
                gpsCnt >= 2 ? DARK_TXT : MUTED, gpsCnt >= 2 ? 0 : BORDER, v -> shareExport("gpx"));
        btnGpx.setEnabled(gpsCnt >= 2);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        gLp.rightMargin = dp(8);
        btnGpx.setLayoutParams(gLp);
        Button btnDel = pillBtn("Delete", CHIP_OFF, 0xFFFF7B72, RED, v -> confirmDelete());
        btnDel.setLayoutParams(new LinearLayout.LayoutParams(dp(82), dp(44)));
        actions.addView(btnCsv);
        actions.addView(btnGpx);
        actions.addView(btnDel);
        root.addView(actions);

        return sv;
    }

    private void addMini(LinearLayout row, String lbl, String val, boolean last) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(0xFF1C2128, 0, 10));
        box.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!last) lp.rightMargin = dp(6);
        box.setLayoutParams(lp);
        box.addView(txt(lbl, 9, MUTED, true));
        box.addView(txt(val, 13, TEXT, true));
        row.addView(box);
    }

    private void addChartCard(LinearLayout root, String title, float[] data, int color,
                              float[] data2, int color2, String lbl1, String lbl2, float minCeil, String unit) {
        LinearLayout c = card();
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = txt(title, 11, MUTED, true);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(tvTitle);
        if (lbl1 != null) {
            hdr.addView(txt("━ " + lbl1, 10.5f, color, true));
        }
        if (lbl2 != null && data2 != null) {
            TextView tv2 = txt("   ━ " + lbl2, 10.5f, color2, true);
            hdr.addView(tv2);
        }
        c.addView(hdr);
        LineChartView chart = new LineChartView(this, data, color, data2, color2, minCeil, unit);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(130));
        lp.topMargin = dp(8);
        chart.setLayoutParams(lp);
        c.addView(chart);
        root.addView(c);
    }

    private void shareExport(String ext) {
        try {
            SimpleDateFormat fnFmt = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US);
            String name = "openf3_" + fnFmt.format(new Date(trip.startMs)) + "." + ext;
            File out = new File(ExportProvider.getExportDir(this), name);
            String content = "gpx".equals(ext)
                    ? tripStore.buildGpx(trip, samples)
                    : tripStore.buildCsv(trip.id);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
            }
            Uri uri = ExportProvider.uriFor(name);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("gpx".equals(ext) ? "application/gpx+xml" : "text/csv");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "Export " + ext.toUpperCase(Locale.US)));
        } catch (Throwable t) {
            Toast.makeText(this, "Export failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Delete ride?")
                .setMessage("Remove this ride and its recorded samples?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    tripStore.deleteTrip(trip.id);
                    finish();
                })
                .show();
    }

    private static final class LineChartView extends View {
        private final float[] data;
        private final float[] data2;
        private final float minCeil;
        private final String unit;
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line2P = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);

        LineChartView(Context ctx, float[] data, int color, float[] data2, int color2, float minCeil, String unit) {
            super(ctx);
            this.data = data;
            this.data2 = data2;
            this.minCeil = minCeil;
            this.unit = unit;
            lineP.setColor(color);
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setStrokeWidth(4f);
            line2P.setColor(color2);
            line2P.setStyle(Paint.Style.STROKE);
            line2P.setStrokeWidth(4.2f);
            fillP.setColor((color & 0x00FFFFFF) | 0x2E000000);
            fillP.setStyle(Paint.Style.FILL);
            gridP.setColor(0xFF2B313A);
            gridP.setStrokeWidth(1.5f);
            textP.setColor(MUTED);
            textP.setTextSize(26f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (data.length < 2) return;
            float w = getWidth(), h = getHeight();
            float padL = 78f, padR = 16f, padT = 16f, padB = 18f;
            float pw = w - padL - padR, ph = h - padT - padB;
            if (pw <= 10 || ph <= 10) return;

            float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
            for (float v : data) {
                if (!Float.isNaN(v)) {
                    if (v < min) min = v;
                    if (v > max) max = v;
                }
            }
            if (data2 != null) {
                for (float v : data2) {
                    if (!Float.isNaN(v)) {
                        if (v < min) min = v;
                        if (v > max) max = v;
                    }
                }
            }
            if (min > max) return;
            boolean signed = "W".equals(unit) && min < -1f;
            float lo;
            if ("°C".equals(unit)) {
                lo = min - (max - min) * 0.15f - 1.0f;
            } else if ("V".equals(unit) || "%".equals(unit)) {
                lo = Math.max(0f, min - (max - min) * 0.15f - 0.5f);
            } else {
                lo = signed ? min * 1.15f : 0f;
            }
            float hi = Math.max(lo + 1f, Math.max(max * 1.05f, lo <= 0f ? Math.min(minCeil, Math.max(0f, max) * 1.25f + 1f) : max + 0.5f));
            if (max <= minCeil && !signed && lo == 0f) hi = Math.max(max, minCeil * 0.2f);
            if (signed && hi < minCeil * 0.2f) hi = minCeil * 0.2f;
            if (max > hi) hi = max * 1.05f;

            for (int i = 0; i <= 2; i++) {
                float frac = i / 2f;
                float y = padT + ph * (1f - frac);
                canvas.drawLine(padL, y, w - padR, y, gridP);
                float val = lo + (hi - lo) * frac;
                canvas.drawText(String.format(Locale.US, "%.0f", val), 6f, y + 9f, textP);
            }
            float baseY = padT + ph * (1f - Math.max(0f, Math.min(1f, (0f - lo) / (hi - lo))));
            if (signed) {
                Paint zeroP = new Paint(gridP);
                zeroP.setColor(0xFF484F58);
                zeroP.setStrokeWidth(2.5f);
                canvas.drawLine(padL, baseY, w - padR, baseY, zeroP);
                canvas.drawText("0", 6f, baseY + 9f, textP);
            }

            Path line = new Path();
            Path fill = new Path();
            for (int i = 0; i < data.length; i++) {
                float x = padL + pw * (i / (float) (data.length - 1));
                float y = padT + ph * (1f - Math.max(0f, Math.min(1f, (data[i] - lo) / (hi - lo))));
                if (i == 0) {
                    line.moveTo(x, y);
                    fill.moveTo(x, signed ? baseY : (padT + ph));
                    fill.lineTo(x, y);
                } else {
                    line.lineTo(x, y);
                    fill.lineTo(x, y);
                }
            }
            fill.lineTo(padL + pw, signed ? baseY : (padT + ph));
            fill.close();
            canvas.drawPath(fill, fillP);
            canvas.drawPath(line, lineP);

            if (data2 != null && data2.length >= 2) {
                Path line2 = new Path();
                boolean started = false;
                for (int i = 0; i < data2.length; i++) {
                    if (Float.isNaN(data2[i])) {
                        started = false;
                        continue;
                    }
                    float x = padL + pw * (i / (float) (data2.length - 1));
                    float y = padT + ph * (1f - Math.max(0f, Math.min(1f, (data2[i] - lo) / (hi - lo))));
                    if (!started) {
                        line2.moveTo(x, y);
                        started = true;
                    } else {
                        line2.lineTo(x, y);
                    }
                }
                canvas.drawPath(line2, line2P);
            }
        }
    }

    private static final class RouteMapView extends View {
        // Hue-preserving dark-mode filter: invert(100%) + hue-rotate(180deg) + soft slate lift.
        // Keeps OSM water dark navy, parks dark green, land dark charcoal, and labels light gray.
        private static final ColorMatrixColorFilter DARK_OSM_FILTER = new ColorMatrixColorFilter(new float[]{
                 0.505f, -1.258f, -0.127f, 0f, 236f,
                -0.375f, -0.378f, -0.127f, 0f, 236f,
                -0.375f, -1.258f,  0.753f, 0f, 236f,
                 0f,      0f,      0f,     1f,   0f
        });

        private static final double MIN_ZOOM = 3.0;
        private static final double MAX_ZOOM = 18.5;

        private final List<TripStore.Sample> pts = new ArrayList<>();
        private final double[] normX;
        private final double[] normY;
        private final OsmTileCache tileCache;
        private final Runnable redrawCb = this::postInvalidate;

        boolean colorByPower = false;
        boolean darkMap = true;

        private boolean viewportInitialized = false;
        private double centerX = 0.5; // normalized Web Mercator [0..1]
        private double centerY = 0.5;
        private double zoom = 14.0;
        private float lastTouchX = 0f, lastTouchY = 0f;
        private boolean dragging = false;

        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector gestureDetector;

        private final Paint tileP = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint haloP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint segP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotRingP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint attrBgP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint attrTxtP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF dstRect = new RectF();
        private final android.graphics.Rect srcRect = new android.graphics.Rect();

        RouteMapView(Context ctx, List<TripStore.Sample> all) {
            super(ctx);
            this.tileCache = OsmTileCache.get(ctx);
            for (TripStore.Sample s : all) if (s.hasGps) pts.add(s);
            normX = new double[pts.size()];
            normY = new double[pts.size()];
            for (int i = 0; i < pts.size(); i++) {
                TripStore.Sample s = pts.get(i);
                normX[i] = lonToNormX(s.lon);
                normY[i] = latToNormY(s.lat);
            }

            haloP.setStyle(Paint.Style.STROKE);
            haloP.setStrokeWidth(12f);
            haloP.setStrokeCap(Paint.Cap.ROUND);
            haloP.setStrokeJoin(Paint.Join.ROUND);

            segP.setStyle(Paint.Style.STROKE);
            segP.setStrokeWidth(7f);
            segP.setStrokeCap(Paint.Cap.ROUND);
            segP.setStrokeJoin(Paint.Join.ROUND);

            dotRingP.setStyle(Paint.Style.STROKE);
            dotRingP.setStrokeWidth(3f);

            gridP.setColor(0xFF21262D);
            gridP.setStrokeWidth(1.5f);

            attrBgP.setColor(0xA60D1117);
            attrTxtP.setColor(0xFFD0D7DE);
            attrTxtP.setTextSize(22f);

            setClipToOutline(true);
            applyThemePaints();

            scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector d) {
                    float factor = d.getScaleFactor();
                    if (factor <= 0f || Float.isNaN(factor)) return false;
                    double oldZoom = zoom;
                    double newZoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, oldZoom + Math.log(factor) / Math.log(2.0)));
                    if (Math.abs(newZoom - oldZoom) < 1e-4) return true;
                    // Keep the pinch focus point anchored under the fingers.
                    float fx = d.getFocusX();
                    float fy = d.getFocusY();
                    double worldOld = 256.0 * Math.pow(2.0, oldZoom);
                    double worldNew = 256.0 * Math.pow(2.0, newZoom);
                    double focusNormX = centerX + (fx - getWidth() * 0.5) / worldOld;
                    double focusNormY = centerY + (fy - getHeight() * 0.5) / worldOld;
                    zoom = newZoom;
                    centerX = clamp01(focusNormX - (fx - getWidth() * 0.5) / worldNew);
                    centerY = clamp01(focusNormY - (fy - getHeight() * 0.5) / worldNew);
                    invalidate();
                    return true;
                }
            });

            gestureDetector = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    double oldZoom = zoom;
                    double newZoom = Math.min(MAX_ZOOM, oldZoom + 1.2);
                    double worldOld = 256.0 * Math.pow(2.0, oldZoom);
                    double worldNew = 256.0 * Math.pow(2.0, newZoom);
                    double fx = e.getX(), fy = e.getY();
                    double focusNormX = centerX + (fx - getWidth() * 0.5) / worldOld;
                    double focusNormY = centerY + (fy - getHeight() * 0.5) / worldOld;
                    zoom = newZoom;
                    centerX = clamp01(focusNormX - (fx - getWidth() * 0.5) / worldNew);
                    centerY = clamp01(focusNormY - (fy - getHeight() * 0.5) / worldNew);
                    invalidate();
                    return true;
                }
            });
        }

        private void applyThemePaints() {
            tileP.setColorFilter(darkMap ? DARK_OSM_FILTER : null);
            haloP.setColor(darkMap ? 0xC80D1117 : 0xD0FFFFFF);
            dotRingP.setColor(darkMap ? 0xFF0D1117 : 0xFFFFFFFF);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(darkMap ? 0xFF141920 : 0xFFE8E6E1);
            bg.setCornerRadius(10f * getResources().getDisplayMetrics().density);
            setBackground(bg);
        }

        void setColorByPower(boolean byPower) {
            this.colorByPower = byPower;
            invalidate();
        }

        void setDarkMap(boolean dark) {
            this.darkMap = dark;
            applyThemePaints();
            invalidate();
        }

        void resetView() {
            fitToRoute();
            invalidate();
        }

        private static double lonToNormX(double lon) {
            return (lon + 180.0) / 360.0;
        }

        private static double latToNormY(double lat) {
            double clamped = Math.max(-85.05112878, Math.min(85.05112878, lat));
            double rad = Math.toRadians(clamped);
            return (1.0 - Math.log(Math.tan(rad) + 1.0 / Math.cos(rad)) / Math.PI) * 0.5;
        }

        private static double clamp01(double v) {
            return Math.max(0.0, Math.min(1.0, v));
        }

        private void fitToRoute() {
            if (pts.isEmpty() || getWidth() <= 0 || getHeight() <= 0) return;
            double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE;
            double minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
            for (int i = 0; i < pts.size(); i++) {
                if (normX[i] < minX) minX = normX[i];
                if (normX[i] > maxX) maxX = normX[i];
                if (normY[i] < minY) minY = normY[i];
                if (normY[i] > maxY) maxY = normY[i];
            }
            centerX = (minX + maxX) * 0.5;
            centerY = (minY + maxY) * 0.5;
            double spanX = Math.max(1e-6, maxX - minX);
            double spanY = Math.max(1e-6, maxY - minY);
            double pad = 42.0 * getResources().getDisplayMetrics().density;
            double availW = Math.max(64.0, getWidth() - pad * 2.0);
            double availH = Math.max(64.0, getHeight() - pad * 2.0);
            double zx = Math.log(availW / (256.0 * spanX)) / Math.log(2.0);
            double zy = Math.log(availH / (256.0 * spanY)) / Math.log(2.0);
            zoom = Math.max(MIN_ZOOM, Math.min(17.5, Math.min(zx, zy)));
            viewportInitialized = true;
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (!viewportInitialized && w > 0 && h > 0) {
                fitToRoute();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            scaleDetector.onTouchEvent(ev);
            gestureDetector.onTouchEvent(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastTouchX = ev.getX();
                    lastTouchY = ev.getY();
                    dragging = true;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (dragging && !scaleDetector.isInProgress() && ev.getPointerCount() == 1) {
                        float dx = ev.getX() - lastTouchX;
                        float dy = ev.getY() - lastTouchY;
                        lastTouchX = ev.getX();
                        lastTouchY = ev.getY();
                        double worldPx = 256.0 * Math.pow(2.0, zoom);
                        centerX = clamp01(centerX - dx / worldPx);
                        centerY = clamp01(centerY - dy / worldPx);
                        invalidate();
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    break;
            }
            return true;
        }

        private static final int PWR_HIGH = 0xFFF85149;

        private static int lerpColor(int c0, int c1, float t) {
            t = Math.max(0f, Math.min(1f, t));
            int r = Math.round(((c0 >> 16) & 0xFF) + t * (((c1 >> 16) & 0xFF) - ((c0 >> 16) & 0xFF)));
            int g = Math.round(((c0 >> 8) & 0xFF) + t * (((c1 >> 8) & 0xFF) - ((c0 >> 8) & 0xFF)));
            int b = Math.round((c0 & 0xFF) + t * ((c1 & 0xFF) - (c0 & 0xFF)));
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }

        private static int speedColor(float kmh) {
            float t = Math.max(0f, Math.min(1f, kmh / 22f));
            return t < 0.5f ? lerpColor(BLUE, GREEN, t * 2f) : lerpColor(GREEN, AMBER, (t - 0.5f) * 2f);
        }

        private static int powerColor(int watts) {
            if (watts < -5) return GREEN; // regen braking
            float t = Math.max(0f, Math.min(1f, watts / 1200f));
            return t < 0.5f ? lerpColor(BLUE, AMBER, t * 2f) : lerpColor(AMBER, PWR_HIGH, (t - 0.5f) * 2f);
        }

        private void drawDistanceScale(Canvas canvas, float w, float h) {
            double latRad = Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * centerY)));
            double mPerPx = 156543.03392 * Math.cos(latRad) / Math.pow(2.0, zoom);
            if (mPerPx <= 0.0 || Double.isNaN(mPerPx)) return;
            float density = getResources().getDisplayMetrics().density;
            float targetPx = 72f * density;
            double targetM = mPerPx * targetPx;
            int[] steps = {10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000};
            int chosen = steps[steps.length - 1];
            for (int st : steps) {
                if (st >= targetM * 0.65) {
                    chosen = st;
                    break;
                }
            }
            float barPx = (float) (chosen / mPerPx);
            if (barPx < 24f || barPx > w * 0.45f) return;
            String lbl = chosen >= 1000 ? ((chosen / 1000) + " km") : (chosen + " m");
            float padX = 10f, lx = 10f, ry = h - 10f;
            float boxW = Math.max(barPx, attrTxtP.measureText(lbl)) + padX * 2f;
            canvas.drawRoundRect(lx, ry - 32f, lx + boxW, ry, 8f, 8f, attrBgP);
            canvas.drawText(lbl, lx + padX, ry - 13f, attrTxtP);
            Paint barP = new Paint(attrTxtP);
            barP.setStrokeWidth(3f);
            float bx = lx + padX, by = ry - 6f;
            canvas.drawLine(bx, by, bx + barPx, by, barP);
            canvas.drawLine(bx, by - 5f, bx, by + 1f, barP);
            canvas.drawLine(bx + barPx, by - 5f, bx + barPx, by + 1f, barP);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (pts.size() < 2) return;
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (!viewportInitialized) fitToRoute();

            // Subtle fallback grid visible only while tiles load or when offline.
            for (int i = 1; i < 4; i++) {
                canvas.drawLine(0, h * i / 4f, w, h * i / 4f, gridP);
                canvas.drawLine(w * i / 4f, 0, w * i / 4f, h, gridP);
            }

            // Draw OSM slippy tiles covering the current viewport.
            double worldPx = 256.0 * Math.pow(2.0, zoom);
            int tz = Math.max(1, Math.min(19, (int) Math.floor(zoom + 0.35)));
            int nTiles = 1 << tz;
            double tileScreenPx = worldPx / nTiles;

            double leftNorm = centerX - (w * 0.5) / worldPx;
            double rightNorm = centerX + (w * 0.5) / worldPx;
            double topNorm = centerY - (h * 0.5) / worldPx;
            double botNorm = centerY + (h * 0.5) / worldPx;

            int txMin = (int) Math.floor(leftNorm * nTiles);
            int txMax = (int) Math.floor(rightNorm * nTiles);
            int tyMin = Math.max(0, (int) Math.floor(topNorm * nTiles));
            int tyMax = Math.min(nTiles - 1, (int) Math.floor(botNorm * nTiles));

            for (int ty = tyMin; ty <= tyMax; ty++) {
                float top = (float) ((ty / (double) nTiles - centerY) * worldPx + h * 0.5);
                float bot = (float) (top + tileScreenPx);
                for (int tx = txMin; tx <= txMax; tx++) {
                    int wrapX = ((tx % nTiles) + nTiles) % nTiles;
                    float left = (float) ((tx / (double) nTiles - centerX) * worldPx + w * 0.5);
                    float right = (float) (left + tileScreenPx);
                    dstRect.set(left, top, right + 0.5f, bot + 0.5f);

                    Bitmap bm = tileCache.getOrFetch(tz, wrapX, ty, redrawCb);
                    if (bm != null && !bm.isRecycled()) {
                        canvas.drawBitmap(bm, null, dstRect, tileP);
                    } else if (tz > 1) {
                        // Draw cached parent quadrant while higher-zoom tile loads so zoom stays smooth.
                        Bitmap parent = tileCache.getFromMem(tz - 1, wrapX >> 1, ty >> 1);
                        if (parent != null && !parent.isRecycled()) {
                            int pw = parent.getWidth() / 2;
                            int ph = parent.getHeight() / 2;
                            int sx = (wrapX & 1) * pw;
                            int sy = (ty & 1) * ph;
                            srcRect.set(sx, sy, sx + pw, sy + ph);
                            canvas.drawBitmap(parent, srcRect, dstRect, tileP);
                        }
                    }
                }
            }

            // First pass: dark/light halo so the route reads cleanly on any street background.
            Path haloPath = new Path();
            for (int i = 0; i < pts.size(); i++) {
                float sx = (float) ((normX[i] - centerX) * worldPx + w * 0.5);
                float sy = (float) ((normY[i] - centerY) * worldPx + h * 0.5);
                if (i == 0) haloPath.moveTo(sx, sy);
                else haloPath.lineTo(sx, sy);
            }
            canvas.drawPath(haloPath, haloP);

            // Second pass: color-coded speed / power / regen segments.
            for (int i = 1; i < pts.size(); i++) {
                TripStore.Sample b = pts.get(i);
                float ax = (float) ((normX[i - 1] - centerX) * worldPx + w * 0.5);
                float ay = (float) ((normY[i - 1] - centerY) * worldPx + h * 0.5);
                float bx = (float) ((normX[i] - centerX) * worldPx + w * 0.5);
                float by = (float) ((normY[i] - centerY) * worldPx + h * 0.5);
                segP.setColor(colorByPower ? powerColor(b.powerW) : speedColor(b.speedRaw / 10f));
                canvas.drawLine(ax, ay, bx, by, segP);
            }

            // Start (green) and end (amber) markers.
            float stX = (float) ((normX[0] - centerX) * worldPx + w * 0.5);
            float stY = (float) ((normY[0] - centerY) * worldPx + h * 0.5);
            float enX = (float) ((normX[pts.size() - 1] - centerX) * worldPx + w * 0.5);
            float enY = (float) ((normY[pts.size() - 1] - centerY) * worldPx + h * 0.5);
            dotP.setColor(GREEN);
            canvas.drawCircle(stX, stY, 10f, dotP);
            canvas.drawCircle(stX, stY, 10f, dotRingP);
            dotP.setColor(AMBER);
            canvas.drawCircle(enX, enY, 10f, dotP);
            canvas.drawCircle(enX, enY, 10f, dotRingP);

            // Bottom-left distance scale bar + bottom-right OSM attribution pill.
            drawDistanceScale(canvas, w, h);
            String attr = "© OpenStreetMap";
            float tw = attrTxtP.measureText(attr);
            float padX = 12f, padY = 6f;
            float rx = w - 10f, ry = h - 10f;
            canvas.drawRoundRect(rx - tw - padX * 2f, ry - 24f - padY, rx, ry, 8f, 8f, attrBgP);
            canvas.drawText(attr, rx - tw - padX, ry - 7f, attrTxtP);
        }
    }

    /** Compact gradient legend bar showing Speed (km/h) or Power (Regen + W) color scale. */
    private static final class ColorLegendView extends View {
        private static final int PWR_HIGH = 0xFFF85149;
        private boolean byPower = false;
        private final Paint barP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint swatchP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();

        ColorLegendView(Context ctx) {
            super(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            txtP.setColor(MUTED);
            txtP.setTextSize(10.5f * d);
            swatchP.setColor(GREEN);
        }

        void setByPower(boolean byPower) {
            this.byPower = byPower;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (w <= 40 || h <= 10) return;
            float d = getResources().getDisplayMetrics().density;
            float barH = 7f * d;
            float barTop = 2f * d;
            float textY = barTop + barH + 13f * d;

            float gradStartX = 0f;
            if (byPower) {
                // Separate green Regen pill on the left so regen is visually distinct from 0..1200 W draw.
                float regenW = 46f * d;
                barRect.set(0f, barTop, regenW, barTop + barH);
                canvas.drawRoundRect(barRect, barH * 0.5f, barH * 0.5f, swatchP);
                txtP.setTextAlign(Paint.Align.LEFT);
                canvas.drawText("Regen", 0f, textY, txtP);
                gradStartX = regenW + 10f * d;
            }

            int[] colors = byPower
                    ? new int[]{BLUE, AMBER, PWR_HIGH}
                    : new int[]{BLUE, GREEN, AMBER};
            barP.setShader(new LinearGradient(gradStartX, 0f, w, 0f, colors, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            barRect.set(gradStartX, barTop, w, barTop + barH);
            canvas.drawRoundRect(barRect, barH * 0.5f, barH * 0.5f, barP);

            txtP.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(byPower ? "0 W" : "0 km/h", gradStartX, textY, txtP);
            txtP.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(byPower ? "600 W" : "11", (gradStartX + w) * 0.5f, textY, txtP);
            txtP.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(byPower ? "1200+ W" : "22 km/h", w, textY, txtP);
        }
    }
}
