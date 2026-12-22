package dev.openf3.app.service;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import dev.openf3.app.data.Prefs;
import dev.openf3.app.proto.ScooterState;
import java.util.Locale;

/**
 * Lightweight, translucent vertical HUD overlay drawn over Google Maps / OsmAnd navigation.
 * Designed to blend cleanly with Maps' floating pills, dock neatly to the left/right screen edge,
 * and stay completely out of the way (auto-hides whenever scooter powers off, disconnects, or nav ends).
 */
public final class NavHudOverlay {
    private static final int HUD_BG    = 0xD60D1117; // ~84% translucent dark charcoal
    private static final int HUD_BDR   = 0x668B949E; // crisp subtle frosted outline
    private static final int TRACK_BG  = 0x9921262D;
    private static final int TEXT      = 0xFFF0F6FC;
    private static final int MUTED     = 0xFF9BA5B0;
    private static final int GREEN_TXT = 0xFF3FB950;
    private static final int AMBER     = 0xFFD29922;
    private static final int BLUE      = 0xFF58A6FF;
    private static final int RED       = 0xFFF85149;

    public interface DismissListener {
        void onUserDismissed();
    }

    private final Context ctx;
    private final Prefs prefs;
    private final WindowManager wm;
    private final DismissListener dismissListener;

    private View rootView;
    private WindowManager.LayoutParams wmParams;
    private TextView tvSpeed, tvPower, tvBat, tvRange, tvTrip;
    private HudPowerBarView powerBar;
    private boolean showing = false;

    public NavHudOverlay(Context ctx, Prefs prefs, DismissListener dismissListener) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
        this.wm = (WindowManager) this.ctx.getSystemService(Context.WINDOW_SERVICE);
        this.dismissListener = dismissListener;
    }

    public boolean isShowing() {
        return showing;
    }

    public void show(ScooterState state) {
        if (wm == null) return;
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(ctx)) return;
        if (!showing) {
            ensureViews();
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            int hudW = dp(118);
            int hudH = dp(268);
            int edgeMargin = dp(8);
            boolean right = prefs.isHudRightSide();
            int x = right ? Math.max(edgeMargin, dm.widthPixels - hudW - edgeMargin) : edgeMargin;
            int maxY = Math.max(dp(40), dm.heightPixels - hudH - dp(60));
            int y = Math.max(dp(40), Math.min(maxY, Math.round(dm.heightPixels * prefs.getHudYFrac() - hudH * 0.5f)));

            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            wmParams = new WindowManager.LayoutParams(
                    hudW, hudH, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            wmParams.gravity = Gravity.TOP | Gravity.START;
            wmParams.x = x;
            wmParams.y = y;
            try {
                wm.addView(rootView, wmParams);
                showing = true;
            } catch (Throwable t) {
                ScooterStateBus.log("HUD overlay error: " + t.getMessage());
                showing = false;
                return;
            }
        }
        update(state);
    }

    public void hide() {
        if (!showing || wm == null || rootView == null) return;
        try {
            wm.removeViewImmediate(rootView);
        } catch (Throwable ignored) {}
        showing = false;
    }

    public void update(ScooterState s) {
        if (!showing || s == null || tvSpeed == null) return;
        if (!s.hasTelemetry) {
            tvSpeed.setText("0.0");
            tvSpeed.setTextColor(TEXT);
            tvPower.setText("0W");
            tvPower.setTextColor(BLUE);
            powerBar.setPower(0.0, false);
            tvBat.setText("—");
            tvBat.setTextColor(MUTED);
            tvRange.setText("—");
            tvTrip.setText("—");
            return;
        }
        double spd = s.speedRaw / 10.0;
        double v = s.voltC100 / 100.0;
        double a = s.curC100 / 100.0;
        double w = v * a;
        double absW = Math.abs(w);
        boolean isRegen = !s.charging && w < -1.0;
        boolean isFlowIn = s.charging || isRegen;

        tvSpeed.setText(String.format(Locale.US, "%.1f", spd));
        tvSpeed.setTextColor(spd >= 19.5 ? AMBER : TEXT);
        tvPower.setText(isRegen
                ? String.format(Locale.US, "-%.0fW", absW)
                : String.format(Locale.US, "%.0fW", absW));
        tvPower.setTextColor(isFlowIn ? GREEN_TXT : (absW > 950 ? RED : (absW > 600 ? AMBER : BLUE)));
        powerBar.setPower(w, s.charging);

        tvBat.setText(s.batteryPct + "%");
        tvBat.setTextColor(s.batteryPct < 15 ? RED : (s.batteryPct < 30 ? AMBER : GREEN_TXT));
        double dispRangeKm = s.realRangeKm(ScooterState.RESERVE_PCT);
        tvRange.setText(String.format(Locale.US, "%.1f", dispRangeKm));
        tvTrip.setText(String.format(Locale.US, "%.1f", s.currentTripDm / 10.0));
    }

    private void ensureViews() {
        if (rootView != null) return;

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(HUD_BG);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), HUD_BDR);
        card.setBackground(bg);
        card.setElevation(dp(8));
        card.setPadding(dp(7), dp(7), dp(7), dp(7));

        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Giant speed readout (unmistakable without a "km/h" label taking vertical space).
        tvSpeed = autoText("0.0", TEXT, 26, 48);
        tvSpeed.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2.0f));
        left.addView(tvSpeed);

        tvPower = autoText("0W", BLUE, 16, 28);
        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.3f);
        pwLp.topMargin = dp(2);
        tvPower.setLayoutParams(pwLp);
        left.addView(tvPower);

        View sep = new View(ctx);
        sep.setBackgroundColor(0x558B949E);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        slp.topMargin = dp(4);
        slp.bottomMargin = dp(4);
        sep.setLayoutParams(slp);
        left.addView(sep);

        // Battery % is self-evident with "%", freeing space for huge digits.
        tvBat = autoText("—%", GREEN_TXT, 16, 28);
        tvBat.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.15f));
        left.addView(tvBat);

        tvRange = metricStack(left, "RNG", TEXT);
        tvTrip = metricStack(left, "TRP", TEXT);
        card.addView(left);

        powerBar = new HudPowerBarView(ctx);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(18), ViewGroup.LayoutParams.MATCH_PARENT);
        barLp.leftMargin = dp(6);
        powerBar.setLayoutParams(barLp);
        card.addView(powerBar);

        card.setOnTouchListener(new DragTouchListener());
        rootView = card;
    }

    private TextView autoText(String initial, int color, int minSp, int maxSp) {
        TextView tv = new TextView(ctx);
        tv.setText(initial);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, maxSp);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setIncludeFontPadding(false);
        tv.setFontFeatureSettings("tnum");
        tv.setMaxLines(1);
        tv.setGravity(Gravity.CENTER);
        if (Build.VERSION.SDK_INT >= 26) {
            tv.setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        return tv;
    }

    private TextView label(String text, float sp, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setIncludeFontPadding(false);
        tv.setGravity(Gravity.CENTER_HORIZONTAL);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return tv;
    }

    private TextView metricStack(LinearLayout parent, String lbl, int color) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.3f));
        box.addView(label(lbl, 8.5f, MUTED));
        TextView v = autoText("—", color, 15, 26);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        box.addView(v);
        parent.addView(box);
        return v;
    }

    private int dp(int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    private final class DragTouchListener implements View.OnTouchListener {
        private int startX, startY;
        private float downRawX, downRawY;
        private boolean moved;
        private long lastTapMs = 0L;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if (wmParams == null || wm == null || !showing) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = wmParams.x;
                    startY = wmParams.y;
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    if (!moved && (dx * dx + dy * dy) > dp(6) * dp(6)) {
                        moved = true;
                    }
                    if (moved) {
                        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                        int maxX = Math.max(0, dm.widthPixels - wmParams.width);
                        int maxY = Math.max(0, dm.heightPixels - wmParams.height);
                        wmParams.x = Math.max(0, Math.min(maxX, startX + Math.round(dx)));
                        wmParams.y = Math.max(dp(24), Math.min(maxY - dp(24), startY + Math.round(dy)));
                        try { wm.updateViewLayout(rootView, wmParams); } catch (Throwable ignored) {}
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (moved) {
                        // Snap cleanly to the nearest screen edge and remember the position.
                        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                        int edge = dp(8);
                        boolean right = (wmParams.x + wmParams.width / 2) > (dm.widthPixels / 2);
                        wmParams.x = right ? Math.max(edge, dm.widthPixels - wmParams.width - edge) : edge;
                        float yFrac = (wmParams.y + wmParams.height * 0.5f) / Math.max(1f, dm.heightPixels);
                        prefs.setHudPosition(right, yFrac);
                        try { wm.updateViewLayout(rootView, wmParams); } catch (Throwable ignored) {}
                    } else {
                        long now = System.currentTimeMillis();
                        if (now - lastTapMs < 350L) {
                            lastTapMs = 0L;
                            Toast.makeText(ctx, "HUD hidden for this route", Toast.LENGTH_SHORT).show();
                            if (dismissListener != null) dismissListener.onUserDismissed();
                        } else {
                            lastTapMs = now;
                        }
                    }
                    return true;
            }
            return false;
        }
    }

    private static final class HudPowerBarView extends View {
        private static final float MAX_DRIVE_W = 1200f;
        private static final float MAX_REGEN_W = 400f;
        private static final float ZERO_FRAC = 0.80f;

        private final Paint trackP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zeroP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float powerW = 0f;
        private boolean charging = false;

        HudPowerBarView(Context ctx) {
            super(ctx);
            trackP.setColor(TRACK_BG);
            tickP.setColor(0x559BA5B0);
            tickP.setStrokeWidth(1.5f);
            zeroP.setColor(MUTED);
            zeroP.setStrokeWidth(2.5f);
        }

        void setPower(double watts, boolean charging) {
            float w = (float) watts;
            if (Math.abs(w - this.powerW) < 1f && this.charging == charging) return;
            this.powerW = w;
            this.charging = charging;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (w <= 2 || h <= 10) return;
            float r = w * 0.45f;
            canvas.drawRoundRect(0f, 0f, w, h, r, r, trackP);

            float zeroY = h * ZERO_FRAC;
            for (int mark = 400; mark <= 800; mark += 400) {
                float my = zeroY * (1f - mark / MAX_DRIVE_W);
                canvas.drawLine(w * 0.2f, my, w * 0.8f, my, tickP);
            }
            if (charging) {
                float frac = Math.min(1f, Math.abs(powerW) / MAX_REGEN_W);
                float bot = zeroY + (h - zeroY) * Math.max(0.15f, frac);
                fillP.setColor(GREEN_TXT);
                canvas.drawRoundRect(0f, zeroY, w, bot, r, r, fillP);
            } else if (powerW >= 1f) {
                float frac = Math.min(1f, powerW / MAX_DRIVE_W);
                float top = zeroY * (1f - frac);
                fillP.setColor(powerW > 950f ? RED : (powerW > 600f ? AMBER : BLUE));
                canvas.drawRoundRect(0f, top, w, zeroY, r, r, fillP);
            } else if (powerW <= -1f) {
                float frac = Math.min(1f, Math.abs(powerW) / MAX_REGEN_W);
                float bot = zeroY + (h - zeroY) * frac;
                fillP.setColor(GREEN_TXT);
                canvas.drawRoundRect(0f, zeroY, w, bot, r, r, fillP);
            }
            canvas.drawLine(0f, zeroY, w, zeroY, zeroP);
        }
    }
}
