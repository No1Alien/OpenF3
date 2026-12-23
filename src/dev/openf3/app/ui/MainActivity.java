package dev.openf3.app.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import dev.openf3.app.R;
import dev.openf3.app.data.Prefs;
import dev.openf3.app.data.TripStore;
import dev.openf3.app.proto.F3Regs;
import dev.openf3.app.proto.ScooterState;
import dev.openf3.app.service.ScooterService;
import dev.openf3.app.service.ScooterStateBus;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Clean, Android 15 edge-to-edge safe, zero-dependency dark dashboard for Segway F3 Pro D.
 */
public final class MainActivity extends Activity implements ScooterStateBus.Listener {
    private static final int BG        = 0xFF0D1117;
    private static final int CARD      = 0xFF161B22;
    private static final int CARD_SUB  = 0xFF1C2128;
    private static final int BORDER    = 0xFF2B313A;
    private static final int TEXT      = 0xFFF0F6FC;
    private static final int MUTED     = 0xFF8B949E;
    private static final int GREEN     = 0xFF2EA043;
    private static final int GREEN_TXT = 0xFF3FB950;
    private static final int AMBER     = 0xFFD29922;
    private static final int BLUE      = 0xFF58A6FF;
    private static final int RED       = 0xFFDA3633;
    private static final int CHIP_OFF  = 0xFF21262D;
    private static final int DARK_TEXT = 0xFF0D1117;

    private static final int REQ_PERMS = 101;
    private static final int REQ_LOC_PERM = 102;
    private static final int REQ_BG_LOC_PERM = 103;
    private final SimpleDateFormat tripFmt = new SimpleDateFormat("dd.MM HH:mm", Locale.US);

    private Prefs prefs;
    private TripStore tripStore;

    // Header & tabs
    private ScrollView mainScroll;
    private LinearLayout pipRoot;
    private TextView tvStatus, tvRssi;
    private View statusDot;
    private SignalBarsView signalBars;
    private Button btnConnect, tabDashboard, tabTacho, tabControls;
    private LinearLayout pageDashboard, pageTacho, pageControls;
    private int activeTab = 0;
    private boolean keepScreenOn = true;
    private boolean inPip = false;
    private boolean pipSawAwake = false;
    // Tacho views
    private TextView tvTachoSpeed, tvTachoPower, tvTachoPowerLbl, tvTachoBat, tvTachoRange;
    private TextView tvTachoTrip, tvTachoChg, tvTachoMaxSpd, tvTachoPeakW, tvTachoTime, tvTachoTemp, tvTachoVa, tvTachoErr;
    private View tachoSpeedFill, tachoPowerFill;
    private LinearLayout tachoSpeedTrack, tachoPowerTrack;
    private Button btnKeepOn;
    // PiP views
    private TextView tvPipSpeed, tvPipPower, tvPipBat, tvPipTrip, tvPipRange;
    private VerticalPowerBarView pipPowerBar;
    // Hero
    private TextView tvBattery, tvBatteryMeta;
    private ImageView ivLockBadge;
    private TextView tvVolt, tvCur, tvWatt;
    private View batteryBarFill;
    private LinearLayout batteryBarTrack;
    private Button btnUnlock, btnLock;
    // Grid stats & since-charge
    private TextView tvRangeLabel, tvRange, tvRangeSub;
    private TextView tvMaxRangeLabel, tvMaxRange, tvMaxRangeSub;
    private TextView tvOdo, tvTrip, tvSpeed, tvTemp, tvHealth, tvEffTile;
    private TextView tvChargeOdo, tvChargeDetail, tvChargeEff;
    private LinearLayout tempStatsBox;
    // Controls
    private TextView tvControlsHint;
    private final List<Button> kersBtns = new ArrayList<>();
    private final List<Button> alarmBtns = new ArrayList<>();
    private final List<Button> rangeDispBtns = new ArrayList<>();
    private final List<Button> autoOffBtns = new ArrayList<>();
    private final List<Button> chgLimBtns = new ArrayList<>();
    private final List<Button> allControlBtns = new ArrayList<>();
    private Switch swNavMirror, swNavHud;
    private TextView tvNavPermStatus, tvHudPermStatus;
    private Button btnNavTest;
    // Cells + FW + Trips
    private TextView tvCellMin, tvCellMax, tvCellDelta, tvFw;
    private LinearLayout cellBarRow, cellLabelRow, tripList;
    private TextView tvErrorBanner;

    private boolean isConnectedNow = false;
    private boolean pendingOpenScanner = false;
    private Runnable wizardRefreshFn = null;
    private Runnable wizardBleStatusFn = null;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        tripStore = new TripStore(this);
        setContentView(buildUi());
        if (!prefs.isOnboardingDone()) {
            showOnboardingDialog(true);
        } else {
            requestNeededPermissions();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ScooterStateBus.setUiVisible(true);
        ScooterStateBus.setTachoActive(activeTab == 1 || inPip);
        updateKeepScreenOn();
        updateNavAccessStatus();
        if (wizardRefreshFn != null) wizardRefreshFn.run();
        ScooterStateBus.addListener(this);
        refreshTrips();
        if (hasBlePermissions()) {
            ScooterService.sendAction(this, ScooterService.ACTION_START);
            ScooterService.sendAction(this, ScooterService.ACTION_HUD_SYNC);
        }
    }

    @Override
    protected void onPause() {
        if (!inPip) {
            ScooterStateBus.setUiVisible(false);
            ScooterStateBus.setTachoActive(false);
            ScooterStateBus.removeListener(this);
            ScooterService.sendAction(this, ScooterService.ACTION_HUD_SYNC);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ScooterStateBus.setUiVisible(false);
        ScooterStateBus.setTachoActive(false);
        ScooterStateBus.removeListener(this);
        super.onDestroy();
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Auto-enter PiP when leaving the app from the Tacho tab while connected.
        if (activeTab == 1 && !inPip && isConnectedNow) {
            enterTachoPip();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        inPip = isInPictureInPictureMode;
        if (inPip) {
            ScooterState cur = ScooterStateBus.getState();
            pipSawAwake = cur.hasTelemetry && cur.awake;
        } else {
            pipSawAwake = false;
        }
        if (mainScroll != null && pipRoot != null) {
            mainScroll.setVisibility(inPip ? View.GONE : View.VISIBLE);
            pipRoot.setVisibility(inPip ? View.VISIBLE : View.GONE);
        }
        ScooterStateBus.setTachoActive(inPip || activeTab == 1);
        if (inPip) {
            ScooterStateBus.setUiVisible(true);
            ScooterStateBus.addListener(this);
        }
        updateKeepScreenOn();
        renderState(ScooterStateBus.getState());
    }

    private void enterTachoPip() {
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "PiP not supported on this device", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational(10, 17))
                    .build();
            enterPictureInPictureMode(params);
        } catch (Throwable t) {
            Toast.makeText(this, "PiP failed: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void updateKeepScreenOn() {
        if (keepScreenOn && (activeTab == 1 || inPip)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    public void onStateChanged(ScooterState s) {
        runOnUiThread(() -> renderState(s));
    }

    @Override
    public void onLogAdded(String line) {}

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS && hasBlePermissions()) {
            ScooterService.sendAction(this, ScooterService.ACTION_START);
            if (pendingOpenScanner) {
                pendingOpenScanner = false;
                showScooterPickerDialog(null, null, true);
            }
        } else if (requestCode == REQ_LOC_PERM) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                prefs.setPassiveGps(true);
                ScooterService.sendAction(this, ScooterService.ACTION_SYNC_GPS);
                if (!hasBackgroundLocation() && wizardRefreshFn == null) {
                    promptBackgroundLocation();
                }
            } else {
                prefs.setPassiveGps(false);
                Toast.makeText(this, "Location denied — rides will still record without GPS", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_BG_LOC_PERM) {
            ScooterService.sendAction(this, ScooterService.ACTION_SYNC_GPS);
        }
        if (wizardRefreshFn != null) wizardRefreshFn.run();
    }

    private boolean hasBlePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestNeededPermissions() {
        List<String> req = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                req.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                req.add(Manifest.permission.BLUETOOTH_SCAN);
        } else {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                req.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                req.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!req.isEmpty()) {
            requestPermissions(req.toArray(new String[0]), REQ_PERMS);
        }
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

    private Button pillBtn(String label, int bg, int fg, int stroke, int radiusDp, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(bg, stroke, radiusDp));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(onClick);
        return b;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundRect(CARD, BORDER, 16));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private View divider() {
        View d = new View(this);
        d.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(14);
        lp.bottomMargin = dp(12);
        d.setLayoutParams(lp);
        return d;
    }

    private View buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG);

        ScrollView sv = new ScrollView(this);
        mainScroll = sv;
        sv.setBackgroundColor(BG);
        sv.setClipToPadding(false);
        sv.setFillViewport(true);
        frame.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pipRoot = buildPipView();
        pipRoot.setVisibility(View.GONE);
        frame.addView(pipRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int baseH = dp(16);
        int baseTop = dp(14);
        int baseBot = dp(24);
        root.setPadding(baseH, baseTop, baseH, baseBot);
        sv.addView(root);

        // Apply real Android 15 edge-to-edge system bar & cutout insets.
        if (Build.VERSION.SDK_INT >= 30) {
            sv.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets ins = insets.getInsets(
                        WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime());
                root.setPadding(baseH + ins.left, baseTop + ins.top, baseH + ins.right, baseBot + ins.bottom);
                return insets;
            });
        } else {
            sv.setOnApplyWindowInsetsListener((v, insets) -> {
                root.setPadding(baseH, baseTop + insets.getSystemWindowInsetTop(),
                        baseH, baseBot + insets.getSystemWindowInsetBottom());
                return insets;
            });
        }

        // --- Header ---
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(14);
        header.setLayoutParams(hlp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(this);
        statusDot.setBackground(roundRect(MUTED, 0, 5));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dlp.rightMargin = dp(8);
        statusDot.setLayoutParams(dlp);

        tvStatus = txt("Idle", 15, MUTED, true);
        signalBars = new SignalBarsView(this);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(dp(18), dp(14));
        sblp.leftMargin = dp(8);
        signalBars.setLayoutParams(sblp);
        signalBars.setVisibility(View.GONE);
        tvRssi = txt("", 12, MUTED, false);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = dp(4);
        tvRssi.setLayoutParams(rlp);
        subRow.addView(statusDot);
        subRow.addView(tvStatus);
        subRow.addView(signalBars);
        subRow.addView(tvRssi);
        titleCol.addView(subRow);
        header.addView(titleCol);

        btnConnect = pillBtn("Connect", BLUE, DARK_TEXT, 0, 12, v -> onConnectToggle());
        btnConnect.setTextSize(13);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        clp.rightMargin = dp(8);
        btnConnect.setLayoutParams(clp);
        btnConnect.setPadding(dp(14), 0, dp(14), 0);
        header.addView(btnConnect);

        ImageButton btnSettings = new ImageButton(this);
        btnSettings.setImageResource(R.drawable.ic_settings);
        btnSettings.setBackground(roundRect(CHIP_OFF, BORDER, 12));
        btnSettings.setContentDescription("Settings");
        btnSettings.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        btnSettings.setOnClickListener(v -> showSettingsDialog());
        header.addView(btnSettings);
        root.addView(header);

        // --- Tab Bar (Dashboard | Tacho | Controls) ---
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackground(roundRect(CARD, BORDER, 12));
        tabBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        tblp.bottomMargin = dp(12);
        tabBar.setLayoutParams(tblp);

        tabDashboard = pillBtn("Dashboard", BLUE, DARK_TEXT, 0, 9, v -> selectTab(0));
        tabDashboard.setTextSize(13);
        tabDashboard.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        tabTacho = pillBtn("Tacho", CARD, MUTED, 0, 9, v -> selectTab(1));
        tabTacho.setTextSize(13);
        LinearLayout.LayoutParams ttlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        ttlp.leftMargin = dp(4);
        tabTacho.setLayoutParams(ttlp);
        tabControls = pillBtn("Controls", CARD, MUTED, 0, 9, v -> selectTab(2));
        tabControls.setTextSize(13);
        LinearLayout.LayoutParams t2lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        t2lp.leftMargin = dp(4);
        tabControls.setLayoutParams(t2lp);
        tabBar.addView(tabDashboard);
        tabBar.addView(tabTacho);
        tabBar.addView(tabControls);
        root.addView(tabBar);

        // --- Error Banner ---
        tvErrorBanner = txt("", 13, 0xFFFFD8D6, true);
        tvErrorBanner.setBackground(roundRect(0xFF4B181A, RED, 12));
        tvErrorBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        tvErrorBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.bottomMargin = dp(12);
        tvErrorBanner.setLayoutParams(elp);
        root.addView(tvErrorBanner);

        // --- Page Containers ---
        pageDashboard = new LinearLayout(this);
        pageDashboard.setOrientation(LinearLayout.VERTICAL);
        root.addView(pageDashboard);

        pageTacho = new LinearLayout(this);
        pageTacho.setOrientation(LinearLayout.VERTICAL);
        pageTacho.setVisibility(View.GONE);
        buildTachoPage(pageTacho);
        root.addView(pageTacho);

        pageControls = new LinearLayout(this);
        pageControls.setOrientation(LinearLayout.VERTICAL);
        pageControls.setVisibility(View.GONE);
        root.addView(pageControls);

        // --- Hero Battery & Quick Actions ---
        LinearLayout hero = card();
        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout batCol = new LinearLayout(this);
        batCol.setOrientation(LinearLayout.VERTICAL);
        batCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvBattery = txt("--%", 48, TEXT, true);
        tvBattery.setIncludeFontPadding(false);
        tvBatteryMeta = txt("Waiting for scooter telemetry…", 13, MUTED, false);
        tvBatteryMeta.setPadding(0, dp(2), 0, 0);
        batCol.addView(tvBattery);
        batCol.addView(tvBatteryMeta);
        heroTop.addView(batCol);

        ivLockBadge = new ImageView(this);
        ivLockBadge.setImageResource(R.drawable.ic_notif_locked);
        ivLockBadge.setColorFilter(MUTED);
        ivLockBadge.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivLockBadge.setBackground(roundRect(CHIP_OFF, BORDER, 14));
        ivLockBadge.setPadding(dp(10), dp(10), dp(10), dp(10));
        ivLockBadge.setContentDescription("Lock state");
        ivLockBadge.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        heroTop.addView(ivLockBadge);
        hero.addView(heroTop);

        // Horizontal battery bar
        batteryBarTrack = new LinearLayout(this);
        batteryBarTrack.setOrientation(LinearLayout.HORIZONTAL);
        batteryBarTrack.setBackground(roundRect(CHIP_OFF, 0, 6));
        LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        btlp.topMargin = dp(12);
        btlp.bottomMargin = dp(12);
        batteryBarTrack.setLayoutParams(btlp);
        batteryBarFill = new View(this);
        batteryBarFill.setBackground(roundRect(GREEN, 0, 6));
        batteryBarFill.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f));
        batteryBarTrack.addView(batteryBarFill);
        View barSpacer = new View(this);
        barSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        batteryBarTrack.addView(barSpacer);
        hero.addView(batteryBarTrack);

        // Power strip: V / A / W
        LinearLayout pwrRow = new LinearLayout(this);
        pwrRow.setOrientation(LinearLayout.HORIZONTAL);
        tvVolt = addMiniMetric(pwrRow, "VOLTAGE", false);
        tvCur = addMiniMetric(pwrRow, "CURRENT", false);
        tvWatt = addMiniMetric(pwrRow, "POWER", true);
        hero.addView(pwrRow);

        // Quick action buttons
        LinearLayout heroActions = new LinearLayout(this);
        heroActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(14);
        heroActions.setLayoutParams(alp);

        btnUnlock = pillBtn("Unlock", CHIP_OFF, MUTED, BORDER, 12, v -> {
            btnUnlock.setEnabled(false);
            btnLock.setEnabled(false);
            btnUnlock.setAlpha(0.6f);
            btnLock.setAlpha(0.6f);
            btnUnlock.setText("Unlocking…");
            ScooterService.sendAction(this, ScooterService.ACTION_UNLOCK);
        });
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        ulp.rightMargin = dp(8);
        btnUnlock.setLayoutParams(ulp);
        heroActions.addView(btnUnlock);

        btnLock = pillBtn("Lock", CHIP_OFF, MUTED, BORDER, 12, v -> {
            btnUnlock.setEnabled(false);
            btnLock.setEnabled(false);
            btnUnlock.setAlpha(0.6f);
            btnLock.setAlpha(0.6f);
            btnLock.setText("Locking…");
            ScooterService.sendAction(this, ScooterService.ACTION_LOCK);
        });
        btnLock.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1f));
        heroActions.addView(btnLock);
        hero.addView(heroActions);
        pageDashboard.addView(hero);

        // --- Stats 2x4 grid ---
        LinearLayout row1 = statRow();
        TextView[] rangeTile = addStatTileWithSub(row1, "REAL RANGE (TO 20%)");
        tvRangeLabel = rangeTile[2];
        tvRange = rangeTile[0];
        tvRangeSub = rangeTile[1];
        TextView[] maxRangeTile = addStatTileWithSub(row1, "MAX RANGE (TO 0%)");
        tvMaxRangeLabel = maxRangeTile[2];
        tvMaxRange = maxRangeTile[0];
        tvMaxRangeSub = maxRangeTile[1];
        LinearLayout row2 = statRow();
        tvOdo = addStatTile(row2, "ODOMETER");
        tvTrip = addStatTile(row2, "CURRENT TRIP");
        LinearLayout row3 = statRow();
        tvSpeed = addStatTile(row3, "SPEED");
        tvTemp = addStatTile(row3, "TEMP (BODY / BMS)");
        LinearLayout row4 = statRow();
        tvHealth = addStatTile(row4, "BATTERY HEALTH");
        tvEffTile = addStatTile(row4, "EFFICIENCY");
        pageDashboard.addView(row1);
        pageDashboard.addView(row2);
        pageDashboard.addView(row3);
        pageDashboard.addView(row4);

        // --- Since Last Charge Card ---
        LinearLayout chgCard = card();
        LinearLayout chgHdr = new LinearLayout(this);
        chgHdr.setOrientation(LinearLayout.HORIZONTAL);
        chgHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView chgTitle = txt("SINCE LAST CHARGE", 11, MUTED, true);
        chgTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button btnResetChg = pillBtn("Reset", CHIP_OFF, MUTED, BORDER, 8,
                v -> ScooterService.sendAction(this, ScooterService.ACTION_RESET_CHARGE));
        btnResetChg.setTextSize(11);
        btnResetChg.setPadding(dp(10), dp(4), dp(10), dp(4));
        btnResetChg.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(26)));
        chgHdr.addView(chgTitle);
        chgHdr.addView(btnResetChg);
        chgCard.addView(chgHdr);

        LinearLayout chgRow = new LinearLayout(this);
        chgRow.setOrientation(LinearLayout.HORIZONTAL);
        chgRow.setGravity(Gravity.CENTER_VERTICAL);
        chgRow.setPadding(0, dp(6), 0, 0);
        LinearLayout chgLeft = new LinearLayout(this);
        chgLeft.setOrientation(LinearLayout.VERTICAL);
        chgLeft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvChargeOdo = txt("— km", 24, TEXT, true);
        tvChargeDetail = txt("Resets automatically on charge", 12, MUTED, false);
        chgLeft.addView(tvChargeOdo);
        chgLeft.addView(tvChargeDetail);
        chgRow.addView(chgLeft);
        tvChargeEff = txt("Learning…", 12, MUTED, true);
        tvChargeEff.setBackground(roundRect(CARD_SUB, BORDER, 10));
        tvChargeEff.setPadding(dp(10), dp(6), dp(10), dp(6));
        chgRow.addView(tvChargeEff);
        chgCard.addView(chgRow);
        pageDashboard.addView(chgCard);

        // --- Controls Tab Card ---
        LinearLayout ctl = card();
        LinearLayout ctlHdr = new LinearLayout(this);
        ctlHdr.setOrientation(LinearLayout.HORIZONTAL);
        ctlHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView ctlTitle = txt("SCOOTER CONTROLS", 11, MUTED, true);
        ctlTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvControlsHint = txt("Connect to edit", 11, AMBER, false);
        ctlHdr.addView(ctlTitle);
        ctlHdr.addView(tvControlsHint);
        ctl.addView(ctlHdr);

        addControlSection(ctl, false,
                "Regenerative Braking (KERS)",
                "Slowdown & energy recovery when you release the throttle",
                new String[]{"Off", "Weak", "Strong"}, kersBtns,
                v -> ScooterService.sendIntAction(this, ScooterService.ACTION_SET_KERS, v));

        addControlSection(ctl, true,
                "Alarm Sensitivity",
                "How easily motion triggers the alarm when locked",
                new String[]{"Off", "Low", "Medium", "High"}, alarmBtns,
                v -> ScooterService.sendIntAction(this, ScooterService.ACTION_SET_ALARM, v));

        addControlSection(ctl, true,
                "Range Display on Dash",
                "Show Segway's remaining range estimate on the scooter screen",
                new String[]{"Off", "On"}, rangeDispBtns,
                v -> ScooterService.sendIntAction(this, ScooterService.ACTION_SET_RANGE, v));

        addControlSection(ctl, true,
                "Auto-Off Timer",
                "Idle time before the scooter powers down automatically",
                new String[]{"5 min", "10 min", "15 min"}, autoOffBtns,
                v -> ScooterService.sendIntAction(this, ScooterService.ACTION_SET_AUTOOFF,
                        v == 0 ? 5 : (v == 1 ? 10 : 15)));

        addControlSection(ctl, true,
                "Charge Limit",
                "Stop charging at this percentage to preserve battery health",
                new String[]{"80%", "90%", "100%"}, chgLimBtns,
                v -> ScooterService.sendIntAction(this, ScooterService.ACTION_SET_CHGLIM,
                        v == 0 ? 80 : (v == 1 ? 90 : 100)));

        pageControls.addView(ctl);

        // --- Navigation Display Card (free offline Maps/OsmAnd -> TFT 0x23) ---
        LinearLayout navCard = card();
        navCard.addView(txt("NAVIGATION DISPLAY", 11, MUTED, true));
        TextView navSub = txt("Mirrors Google Maps, OsmAnd & incoming call alerts straight to the scooter screen — no Segway subscription, no headset hijacking.", 12, MUTED, false);
        navSub.setPadding(0, dp(4), 0, dp(10));
        navCard.addView(navSub);

        swNavMirror = new Switch(this);
        swNavMirror.setText("Mirror Maps / OsmAnd / Calls to scooter");
        swNavMirror.setTextColor(TEXT);
        swNavMirror.setChecked(prefs.isNavMirrorEnabled());
        swNavMirror.setOnCheckedChangeListener((bv, checked) -> {
            prefs.setNavMirrorEnabled(checked);
            if (!checked) {
                ScooterService.sendAction(this, ScooterService.ACTION_CALL_END);
                ScooterService.sendAction(this, ScooterService.ACTION_NAV_STOP);
            } else if (!hasNotificationAccess()) {
                Toast.makeText(this, "Grant Notification Access below to read Maps arrows", Toast.LENGTH_LONG).show();
            }
        });
        navCard.addView(swNavMirror);

        tvNavPermStatus = txt("", 11, MUTED, false);
        tvNavPermStatus.setPadding(0, dp(6), 0, dp(8));
        navCard.addView(tvNavPermStatus);

        LinearLayout navBtnRow = new LinearLayout(this);
        navBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnNavAccess = pillBtn("Notification Access", CHIP_OFF, TEXT, BORDER, 10, v -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Throwable t) {
                Toast.makeText(this, "Open Settings → Special App Access → Notification Access", Toast.LENGTH_LONG).show();
            }
        });
        LinearLayout.LayoutParams nalp = new LinearLayout.LayoutParams(0, dp(40), 1.2f);
        nalp.rightMargin = dp(8);
        btnNavAccess.setLayoutParams(nalp);

        btnNavTest = pillBtn("Test Arrow", BLUE, DARK_TEXT, 0, 10, v -> {
            Toast.makeText(this, "Sending 10s left-turn demo to scooter screen…", Toast.LENGTH_SHORT).show();
            ScooterService.sendAction(this, ScooterService.ACTION_NAV_TEST);
        });
        btnNavTest.setLayoutParams(new LinearLayout.LayoutParams(0, dp(40), 1f));
        navBtnRow.addView(btnNavAccess);
        navBtnRow.addView(btnNavTest);
        navCard.addView(navBtnRow);

        navCard.addView(divider());

        swNavHud = new Switch(this);
        swNavHud.setText("Floating HUD over Maps");
        swNavHud.setTextColor(TEXT);
        swNavHud.setChecked(prefs.isNavHudEnabled());
        swNavHud.setOnCheckedChangeListener((bv, checked) -> {
            prefs.setNavHudEnabled(checked);
            ScooterService.sendAction(this, ScooterService.ACTION_HUD_SYNC);
            if (checked && !hasOverlayPermission()) {
                Toast.makeText(this, "Tap 'Overlay Access' below to allow floating HUD", Toast.LENGTH_LONG).show();
            }
        });
        navCard.addView(swNavHud);

        TextView hudSub = txt("Auto-shows only when scooter is powered ON + navigating (ignored in a car). Drag to dock left/right; double-tap to hide.", 11, MUTED, false);
        hudSub.setPadding(0, dp(4), 0, dp(6));
        navCard.addView(hudSub);

        tvHudPermStatus = txt("", 11, MUTED, false);
        tvHudPermStatus.setPadding(0, 0, 0, dp(8));
        navCard.addView(tvHudPermStatus);

        LinearLayout hudBtnRow = new LinearLayout(this);
        hudBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnOverlay = pillBtn("Overlay Access", CHIP_OFF, TEXT, BORDER, 10, v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable t) {
                Toast.makeText(this, "Open Settings → Special App Access → Display over other apps", Toast.LENGTH_LONG).show();
            }
        });
        LinearLayout.LayoutParams ovLp = new LinearLayout.LayoutParams(0, dp(40), 1.2f);
        ovLp.rightMargin = dp(8);
        btnOverlay.setLayoutParams(ovLp);

        Button btnHudPreview = pillBtn("Preview HUD", CHIP_OFF, BLUE, BORDER, 10, v -> {
            if (!hasOverlayPermission()) {
                Toast.makeText(this, "Grant Overlay Access first", Toast.LENGTH_SHORT).show();
                return;
            }
            ScooterService.sendAction(this, ScooterService.ACTION_HUD_PREVIEW);
        });
        btnHudPreview.setLayoutParams(new LinearLayout.LayoutParams(0, dp(40), 1f));
        hudBtnRow.addView(btnOverlay);
        hudBtnRow.addView(btnHudPreview);
        navCard.addView(hudBtnRow);

        pageControls.addView(navCard);

        // --- 13S Battery Cells & Firmware ---
        LinearLayout cellCard = card();
        cellCard.addView(txt("13S CELL VOLTAGES", 11, MUTED, true));

        LinearLayout cStats = new LinearLayout(this);
        cStats.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cslp.topMargin = dp(8);
        cslp.bottomMargin = dp(10);
        cStats.setLayoutParams(cslp);
        tvCellMin = addMiniMetric(cStats, "MIN", false);
        tvCellMax = addMiniMetric(cStats, "MAX", false);
        tvCellDelta = addMiniMetric(cStats, "DELTA", true);
        cellCard.addView(cStats);

        cellBarRow = new LinearLayout(this);
        cellBarRow.setOrientation(LinearLayout.HORIZONTAL);
        cellBarRow.setGravity(Gravity.BOTTOM);
        cellBarRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        cellCard.addView(cellBarRow);

        cellLabelRow = new LinearLayout(this);
        cellLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        cellLabelRow.setPadding(0, dp(4), 0, 0);
        cellCard.addView(cellLabelRow);

        cellCard.addView(divider());
        tvFw = txt("VCU — · MCU — · BMS — · BLE —", 12, MUTED, false);
        cellCard.addView(tvFw);
        pageDashboard.addView(cellCard);

        // --- Recent Trips ---
        LinearLayout tripsCard = card();
        LinearLayout tHdr = new LinearLayout(this);
        tHdr.setOrientation(LinearLayout.HORIZONTAL);
        tHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView tTitle = txt("RECENT TRIPS", 11, MUTED, true);
        tTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button btnClearTrips = pillBtn("Clear", CHIP_OFF, MUTED, BORDER, 8, v -> {
            tripStore.clearAll();
            refreshTrips();
        });
        btnClearTrips.setTextSize(12);
        btnClearTrips.setPadding(dp(10), dp(4), dp(10), dp(4));
        btnClearTrips.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)));
        tHdr.addView(tTitle);
        tHdr.addView(btnClearTrips);
        tripsCard.addView(tHdr);

        tempStatsBox = new LinearLayout(this);
        tempStatsBox.setOrientation(LinearLayout.VERTICAL);
        tempStatsBox.setPadding(0, dp(8), 0, dp(4));
        tripsCard.addView(tempStatsBox);

        tripList = new LinearLayout(this);
        tripList.setOrientation(LinearLayout.VERTICAL);
        tripList.setPadding(0, dp(8), 0, 0);
        tripsCard.addView(tripList);
        pageDashboard.addView(tripsCard);

        selectTab(0);
        setControlsEnabled(false);
        return frame;
    }

    private void buildTachoPage(LinearLayout parent) {
        // Giant Speed & Power Card
        LinearLayout hero = card();
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(dp(18), dp(20), dp(18), dp(18));

        tvTachoErr = txt("", 12, 0xFFFFD8D6, true);
        tvTachoErr.setVisibility(View.GONE);
        hero.addView(tvTachoErr);

        tvTachoSpeed = txt("0.0", 78, TEXT, true);
        tvTachoSpeed.setIncludeFontPadding(false);
        tvTachoSpeed.setFontFeatureSettings("tnum");
        tvTachoSpeed.setGravity(Gravity.CENTER);
        hero.addView(tvTachoSpeed);

        TextView unit = txt("km/h", 14, MUTED, true);
        unit.setGravity(Gravity.CENTER);
        hero.addView(unit);

        tachoSpeedTrack = new LinearLayout(this);
        tachoSpeedTrack.setOrientation(LinearLayout.HORIZONTAL);
        tachoSpeedTrack.setBackground(roundRect(CHIP_OFF, 0, 5));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        slp.topMargin = dp(14);
        slp.bottomMargin = dp(16);
        tachoSpeedTrack.setLayoutParams(slp);
        tachoSpeedFill = new View(this);
        tachoSpeedFill.setBackground(roundRect(GREEN, 0, 5));
        tachoSpeedFill.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f));
        View sSpacer = new View(this);
        sSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        tachoSpeedTrack.addView(tachoSpeedFill);
        tachoSpeedTrack.addView(sSpacer);
        hero.addView(tachoSpeedTrack);

        LinearLayout pwrHdr = new LinearLayout(this);
        pwrHdr.setOrientation(LinearLayout.HORIZONTAL);
        pwrHdr.setGravity(Gravity.CENTER_VERTICAL);
        pwrHdr.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tvTachoPowerLbl = txt("POWER", 11, MUTED, true);
        tvTachoPowerLbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvTachoVa = txt("— V · — A", 12, MUTED, false);
        tvTachoVa.setFontFeatureSettings("tnum");
        pwrHdr.addView(tvTachoPowerLbl);
        pwrHdr.addView(tvTachoVa);
        hero.addView(pwrHdr);

        tvTachoPower = txt("0 W", 36, GREEN_TXT, true);
        tvTachoPower.setFontFeatureSettings("tnum");
        tvTachoPower.setPadding(0, dp(2), 0, dp(6));
        hero.addView(tvTachoPower);

        tachoPowerTrack = new LinearLayout(this);
        tachoPowerTrack.setOrientation(LinearLayout.HORIZONTAL);
        tachoPowerTrack.setBackground(roundRect(CHIP_OFF, 0, 5));
        tachoPowerTrack.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
        tachoPowerFill = new View(this);
        tachoPowerFill.setBackground(roundRect(BLUE, 0, 5));
        tachoPowerFill.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f));
        View pSpacer = new View(this);
        pSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        tachoPowerTrack.addView(tachoPowerFill);
        tachoPowerTrack.addView(pSpacer);
        hero.addView(tachoPowerTrack);

        parent.addView(hero);

        // Key Ride Metrics Grid (2x4)
        LinearLayout tr1 = statRow();
        tvTachoBat = addStatTile(tr1, "BATTERY");
        tvTachoRange = addStatTile(tr1, "REAL RANGE");
        LinearLayout tr2 = statRow();
        tvTachoTrip = addStatTile(tr2, "CURRENT TRIP");
        tvTachoChg = addStatTile(tr2, "SINCE CHARGE");
        LinearLayout tr3 = statRow();
        tvTachoMaxSpd = addStatTile(tr3, "MAX SPEED");
        tvTachoPeakW = addStatTile(tr3, "PEAK POWER");
        LinearLayout tr4 = statRow();
        tvTachoTime = addStatTile(tr4, "RIDE TIME");
        tvTachoTemp = addStatTile(tr4, "TEMP (BODY / BMS)");
        parent.addView(tr1);
        parent.addView(tr2);
        parent.addView(tr3);
        parent.addView(tr4);

        // Action Bar: PiP + Keep Screen On + Reset Peaks
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(4);
        bar.setLayoutParams(blp);

        Button btnPip = pillBtn("PiP Mode", BLUE, DARK_TEXT, 0, 12, v -> enterTachoPip());
        LinearLayout.LayoutParams pipLp = new LinearLayout.LayoutParams(0, dp(46), 1.1f);
        pipLp.rightMargin = dp(8);
        btnPip.setLayoutParams(pipLp);

        btnKeepOn = pillBtn("Screen: ON", GREEN, DARK_TEXT, 0, 12, v -> {
            keepScreenOn = !keepScreenOn;
            btnKeepOn.setText(keepScreenOn ? "Screen: ON" : "Screen: Auto");
            btnKeepOn.setBackground(roundRect(keepScreenOn ? GREEN : CHIP_OFF, keepScreenOn ? 0 : BORDER, 12));
            btnKeepOn.setTextColor(keepScreenOn ? DARK_TEXT : TEXT);
            updateKeepScreenOn();
        });
        LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        kLp.rightMargin = dp(8);
        btnKeepOn.setLayoutParams(kLp);

        Button btnReset = pillBtn("Reset", CHIP_OFF, TEXT, BORDER, 12, v -> {
            ScooterService.sendAction(this, ScooterService.ACTION_RESET_PEAKS);
            Toast.makeText(this, "Current trip & peaks reset", Toast.LENGTH_SHORT).show();
        });
        btnReset.setLayoutParams(new LinearLayout.LayoutParams(dp(76), dp(46)));

        bar.addView(btnPip);
        bar.addView(btnKeepOn);
        bar.addView(btnReset);
        parent.addView(bar);

        TextView tip = txt("Tip: Press Home while connected on Tacho to pop into PiP automatically.", 11, MUTED, false);
        tip.setPadding(dp(4), dp(8), dp(4), 0);
        parent.addView(tip);
    }

    private LinearLayout buildPipView() {
        // Compact vertical PiP with max-size auto-fitting numbers on the left and a full-height power bar on the right.
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.HORIZONTAL);
        p.setBackgroundColor(BG);
        p.setPadding(dp(5), dp(5), dp(5), dp(5));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        tvPipSpeed = pipAutoText("0.0", TEXT, 24, 48);
        tvPipSpeed.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 2.0f));
        left.addView(tvPipSpeed);

        tvPipPower = pipAutoText("0W", BLUE, 16, 28);
        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.25f);
        pwLp.topMargin = dp(2);
        tvPipPower.setLayoutParams(pwLp);
        left.addView(tvPipPower);

        View sep = new View(this);
        sep.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        slp.topMargin = dp(3);
        slp.bottomMargin = dp(3);
        sep.setLayoutParams(slp);
        left.addView(sep);

        tvPipBat = pipAutoText("—%", GREEN_TXT, 16, 28);
        tvPipBat.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.15f));
        left.addView(tvPipBat);

        tvPipRange = pipMetricStack(left, "RNG", TEXT);
        tvPipTrip = pipMetricStack(left, "TRP", TEXT);
        p.addView(left);

        pipPowerBar = new VerticalPowerBarView(this);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(16), ViewGroup.LayoutParams.MATCH_PARENT);
        barLp.leftMargin = dp(5);
        pipPowerBar.setLayoutParams(barLp);
        p.addView(pipPowerBar);
        return p;
    }

    private TextView pipAutoText(String initial, int color, int minSp, int maxSp) {
        TextView tv = txt(initial, maxSp, color, true);
        tv.setIncludeFontPadding(false);
        tv.setFontFeatureSettings("tnum");
        tv.setMaxLines(1);
        tv.setGravity(Gravity.CENTER);
        if (Build.VERSION.SDK_INT >= 26) {
            tv.setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        return tv;
    }

    private TextView pipMetricStack(LinearLayout parent, String label, int color) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.25f));
        TextView lbl = txt(label, 8.5f, MUTED, true);
        lbl.setIncludeFontPadding(false);
        lbl.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(lbl);
        TextView v = pipAutoText("—", color, 15, 26);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        box.addView(v);
        parent.addView(box);
        return v;
    }

    private void selectTab(int idx) {
        activeTab = idx;
        boolean dash = (idx == 0);
        boolean tacho = (idx == 1);
        boolean ctrl = (idx == 2);
        pageDashboard.setVisibility(dash ? View.VISIBLE : View.GONE);
        pageTacho.setVisibility(tacho ? View.VISIBLE : View.GONE);
        pageControls.setVisibility(ctrl ? View.VISIBLE : View.GONE);

        tabDashboard.setBackground(roundRect(dash ? BLUE : CARD, 0, 9));
        tabDashboard.setTextColor(dash ? DARK_TEXT : MUTED);
        tabTacho.setBackground(roundRect(tacho ? BLUE : CARD, 0, 9));
        tabTacho.setTextColor(tacho ? DARK_TEXT : MUTED);
        tabControls.setBackground(roundRect(ctrl ? BLUE : CARD, 0, 9));
        tabControls.setTextColor(ctrl ? DARK_TEXT : MUTED);

        ScooterStateBus.setTachoActive(tacho || inPip);
        updateKeepScreenOn();
        if (tacho && ScooterStateBus.getState().linkState == ScooterState.LinkState.CONNECTED) {
            ScooterService.sendAction(this, ScooterService.ACTION_REFRESH);
        }
    }

    private TextView[] addStatTileWithSub(LinearLayout row, String label) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(roundRect(CARD, BORDER, 14));
        tile.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (row.getChildCount() == 0) lp.rightMargin = dp(8);
        tile.setLayoutParams(lp);
        TextView lbl = txt(label, 10, MUTED, true);
        tile.addView(lbl);
        TextView val = txt("—", 19, TEXT, true);
        val.setPadding(0, dp(3), 0, 0);
        TextView sub = txt("", 10, MUTED, false);
        sub.setPadding(0, dp(2), 0, 0);
        tile.addView(val);
        tile.addView(sub);
        row.addView(tile);
        return new TextView[]{val, sub, lbl};
    }

    private TextView addMiniMetric(LinearLayout parent, String label, boolean last) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(CARD_SUB, 0, 10));
        box.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (!last) lp.rightMargin = dp(6);
        box.setLayoutParams(lp);
        box.addView(txt(label, 9, MUTED, true));
        TextView v = txt("—", 14, TEXT, true);
        v.setPadding(0, dp(1), 0, 0);
        box.addView(v);
        parent.addView(box);
        return v;
    }

    private LinearLayout statRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private TextView addStatTile(LinearLayout row, String label) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(roundRect(CARD, BORDER, 14));
        tile.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (row.getChildCount() == 0) lp.rightMargin = dp(8);
        tile.setLayoutParams(lp);
        tile.addView(txt(label, 10, MUTED, true));
        TextView val = txt("—", 19, TEXT, true);
        val.setPadding(0, dp(3), 0, 0);
        tile.addView(val);
        row.addView(tile);
        return val;
    }

    private interface IntCb { void call(int index); }

    private void addControlSection(LinearLayout parent, boolean withDivider,
                                   String title, String subtitle,
                                   String[] labels, List<Button> out, IntCb cb) {
        if (withDivider) {
            parent.addView(divider());
        } else {
            View sp = new View(this);
            sp.setLayoutParams(new LinearLayout.LayoutParams(1, dp(10)));
            parent.addView(sp);
        }
        parent.addView(txt(title, 14, TEXT, true));
        TextView sub = txt(subtitle, 12, MUTED, false);
        sub.setPadding(0, dp(2), 0, dp(8));
        parent.addView(sub);

        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            Button b = pillBtn(labels[i], CHIP_OFF, MUTED, BORDER, 10, v -> cb.call(idx));
            b.setTextSize(13);
            b.setPadding(dp(4), 0, dp(4), 0);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) blp.leftMargin = dp(6);
            b.setLayoutParams(blp);
            out.add(b);
            allControlBtns.add(b);
            seg.addView(b);
        }
        parent.addView(seg);
    }

    private void markSeg(List<Button> btns, int activeIdx) {
        for (int i = 0; i < btns.size(); i++) {
            boolean on = (i == activeIdx);
            Button b = btns.get(i);
            b.setBackground(roundRect(on ? BLUE : CHIP_OFF, on ? BLUE : BORDER, 10));
            b.setTextColor(on ? DARK_TEXT : MUTED);
            b.setAlpha(isConnectedNow ? 1f : 0.45f);
        }
    }

    private void setControlsEnabled(boolean enabled) {
        isConnectedNow = enabled;
        btnUnlock.setEnabled(enabled);
        btnUnlock.setAlpha(enabled ? 1f : 0.45f);
        btnLock.setEnabled(enabled);
        btnLock.setAlpha(enabled ? 1f : 0.45f);
        for (Button b : allControlBtns) {
            b.setEnabled(enabled);
            b.setAlpha(enabled ? 1f : 0.45f);
        }
        if (btnNavTest != null) {
            btnNavTest.setEnabled(enabled);
            btnNavTest.setAlpha(enabled ? 1f : 0.45f);
        }
        tvControlsHint.setVisibility(enabled ? View.GONE : View.VISIBLE);
    }

    private boolean hasNotificationAccess() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return flat != null && flat.contains(getPackageName());
    }

    private boolean hasOverlayPermission() {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
    }

    private void updateNavAccessStatus() {
        if (tvNavPermStatus != null) {
            boolean ok = hasNotificationAccess();
            tvNavPermStatus.setText(ok
                    ? "● Notification access granted (Maps / OsmAnd only)"
                    : "● Missing access (Android 13+: App Info → ⋮ → Allow restricted settings first)");
            tvNavPermStatus.setTextColor(ok ? GREEN_TXT : AMBER);
        }
        if (tvHudPermStatus != null) {
            boolean ov = hasOverlayPermission();
            tvHudPermStatus.setText(ov
                    ? "● Overlay permission granted"
                    : "● Missing overlay access (tap Overlay Access below)");
            tvHudPermStatus.setTextColor(ov ? GREEN_TXT : AMBER);
        }
    }

    private void onConnectToggle() {
        ScooterState s = ScooterStateBus.getState();
        if (s.linkState == ScooterState.LinkState.CONNECTED
                || s.linkState == ScooterState.LinkState.CONNECTING) {
            ScooterService.sendAction(this, ScooterService.ACTION_DISCONNECT);
        } else {
            BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
            if (ad == null || !ad.isEnabled()) {
                Toast.makeText(this, "Enable Bluetooth first", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!hasBlePermissions()) {
                pendingOpenScanner = prefs.getMac().isEmpty();
                requestNeededPermissions();
                return;
            }
            if (prefs.getMac().isEmpty()) {
                showScooterPickerDialog(null, null, true);
                return;
            }
            ScooterService.sendAction(this, ScooterService.ACTION_CONNECT_NOW);
        }
    }

    private void renderState(ScooterState s) {
        tvStatus.setText(s.statusText);
        boolean hasRssi = s.rssi != 0;
        signalBars.setVisibility(hasRssi ? View.VISIBLE : View.GONE);
        signalBars.setRssi(hasRssi ? s.rssi : 0, s.linkState == ScooterState.LinkState.CONNECTED);
        tvRssi.setText(hasRssi ? (s.rssi + " dBm") : "");

        boolean conn = s.linkState == ScooterState.LinkState.CONNECTED;
        boolean err = s.linkState == ScooterState.LinkState.ERROR;
        boolean paused = s.linkState == ScooterState.LinkState.PAUSED;
        int dotColor = conn ? GREEN_TXT : (err ? RED : (paused ? AMBER : MUTED));
        statusDot.setBackground(roundRect(dotColor, 0, 4));
        tvStatus.setTextColor(conn ? GREEN_TXT : (err ? 0xFFFF7B72 : MUTED));
        setControlsEnabled(conn);

        boolean noDevice = prefs.getMac().isEmpty();
        btnConnect.setText(conn ? "Disconnect" : (noDevice ? "Find Scooter" : (paused ? "Resume" : "Connect")));
        btnConnect.setBackground(roundRect(conn ? CHIP_OFF : BLUE, conn ? BORDER : 0, 12));
        btnConnect.setTextColor(conn ? TEXT : DARK_TEXT);
        if (wizardBleStatusFn != null) wizardBleStatusFn.run();

        if (s.errorCode != 0 || s.warnCode != 0) {
            tvErrorBanner.setVisibility(View.VISIBLE);
            tvErrorBanner.setText("Error " + s.errorCode + " · Warning " + s.warnCode);
        } else {
            tvErrorBanner.setVisibility(View.GONE);
        }

        if (!s.hasTelemetry) {
            ivLockBadge.setImageResource(R.drawable.ic_notif_locked);
            ivLockBadge.setColorFilter(MUTED);
            ivLockBadge.setBackground(roundRect(CHIP_OFF, BORDER, 14));
            ivLockBadge.setContentDescription(conn ? "Reading lock state" : "Offline");
            return;
        }

        tvBattery.setText(s.batteryPct + "%");
        float pctFrac = Math.max(0.02f, Math.min(1f, s.batteryPct / 100f));
        int barColor = s.batteryPct < 15 ? RED : (s.batteryPct < 30 ? AMBER : GREEN);
        batteryBarFill.setBackground(roundRect(barColor, 0, 6));
        LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) batteryBarFill.getLayoutParams();
        flp.weight = pctFrac;
        batteryBarFill.setLayoutParams(flp);
        LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) batteryBarTrack.getChildAt(1).getLayoutParams();
        slp.weight = 1f - pctFrac;
        batteryBarTrack.getChildAt(1).setLayoutParams(slp);

        double v = s.voltC100 / 100.0;
        double a = s.curC100 / 100.0;
        double w = v * a;
        tvVolt.setText(String.format(Locale.US, "%.2f V", v));
        tvCur.setText(String.format(Locale.US, "%.2f A", a));
        tvWatt.setText(String.format(Locale.US, "%.0f W", w));
        if (s.charging) {
            long finishMs = s.chargeFinishMs;
            if (finishMs > 0L) {
                String clock = ScooterState.formatClock(finishMs);
                if (conn) {
                    tvBatteryMeta.setText("⚡ Charging · " + ScooterState.formatHm(s.timeFullMin)
                            + " remaining · finish at " + clock);
                } else {
                    int remMin = s.chargeRemainingMin(System.currentTimeMillis());
                    tvBatteryMeta.setText(remMin > 0
                            ? ("⚡ Charging (last) · ~" + ScooterState.formatHm(remMin)
                                    + " left · finish at " + clock)
                            : ("⚡ Charging (last) · est. done at " + clock));
                }
            } else {
                tvBatteryMeta.setText(conn ? "⚡ Charging" : "⚡ Charging (last)");
            }
            tvBatteryMeta.setTextColor(GREEN_TXT);
        } else {
            tvBatteryMeta.setText(s.awake ? "Ready to ride" : "Standby / Locked");
            tvBatteryMeta.setTextColor(MUTED);
        }

        ivLockBadge.setImageResource(s.awake ? R.drawable.ic_notif_unlocked : R.drawable.ic_notif_locked);
        ivLockBadge.setColorFilter(s.awake ? GREEN_TXT : AMBER);
        ivLockBadge.setBackground(roundRect(s.awake ? 0xFF12261E : 0xFF2B2111, s.awake ? GREEN : AMBER, 14));
        ivLockBadge.setContentDescription(s.awake ? "Unlocked" : "Locked");

        boolean transitioning = "Locking…".equals(s.statusText) || "Unlocking…".equals(s.statusText);
        boolean canTap = conn && !transitioning;
        btnUnlock.setEnabled(canTap);
        btnLock.setEnabled(canTap);
        btnUnlock.setAlpha(canTap ? 1f : 0.55f);
        btnLock.setAlpha(canTap ? 1f : 0.55f);
        btnUnlock.setText("Unlocking…".equals(s.statusText) ? "Unlocking…" : "Unlock");
        btnLock.setText("Locking…".equals(s.statusText) ? "Locking…" : "Lock");
        // Highlight the action matching the next likely intent when connected; clean muted style offline.
        if (!conn) {
            btnUnlock.setBackground(roundRect(CHIP_OFF, BORDER, 12));
            btnUnlock.setTextColor(MUTED);
            btnLock.setBackground(roundRect(CHIP_OFF, BORDER, 12));
            btnLock.setTextColor(MUTED);
        } else {
            btnUnlock.setBackground(roundRect(s.awake ? CHIP_OFF : GREEN, s.awake ? BORDER : 0, 12));
            btnUnlock.setTextColor(s.awake ? TEXT : DARK_TEXT);
            btnLock.setBackground(roundRect(s.awake ? AMBER : CHIP_OFF, s.awake ? 0 : BORDER, 12));
            btnLock.setTextColor(s.awake ? DARK_TEXT : TEXT);
        }

        double segwayKm = s.rangeKm100 / 100.0;
        double dispRangeKm = s.realRangeKm(ScooterState.RESERVE_PCT);
        double zeroRangeKm = s.realRangeKm(0);
        if (s.hasLearnedRange) {
            tvRangeLabel.setText("REAL RANGE (TO " + ScooterState.RESERVE_PCT + "%)");
            tvRange.setText(String.format(Locale.US, "%.1f km", dispRangeKm));
            tvRangeSub.setText(String.format(Locale.US, "%.2f km/%% · learned", s.learnedKmPerPct));
            tvMaxRangeLabel.setText("MAX RANGE (TO 0%)");
            tvMaxRange.setText(String.format(Locale.US, "%.1f km", zeroRangeKm));
            tvMaxRangeSub.setText("Theoretical full");
        } else {
            tvRangeLabel.setText("REAL RANGE (~TO " + ScooterState.RESERVE_PCT + "%)");
            tvRange.setText(String.format(Locale.US, "~%.1f km", dispRangeKm));
            tvRangeSub.setText("½ × Segway · learning");
            tvMaxRangeLabel.setText("MAX RANGE (~TO 0%)");
            tvMaxRange.setText(String.format(Locale.US, "~%.1f km", zeroRangeKm));
            tvMaxRangeSub.setText("Theoretical full");
        }
        tvEffTile.setText(s.hasLearnedRange
                ? String.format(Locale.US, "%.2f km/%%", s.learnedKmPerPct)
                : "—");

        tvChargeOdo.setText(String.format(Locale.US, "%.1f km", s.sinceChargeDm / 10.0));
        if (s.chargeAnchorSoc >= 0) {
            tvChargeDetail.setText(String.format(Locale.US, "From %d%% → %d%% (used %d%%)",
                    s.chargeAnchorSoc, s.batteryPct, s.chargeUsedPct));
        } else {
            tvChargeDetail.setText("Resets automatically on charge");
        }
        if (s.hasLearnedRange) {
            tvChargeEff.setText(String.format(Locale.US, "%.2f km/%%", s.learnedKmPerPct));
            tvChargeEff.setTextColor(GREEN_TXT);
        } else {
            tvChargeEff.setText("Learning…");
            tvChargeEff.setTextColor(MUTED);
        }
        tvOdo.setText(String.format(Locale.US, "%.1f km", s.odoDm / 10.0));
        tvTrip.setText(String.format(Locale.US, "%.1f km", s.currentTripDm / 10.0));
        tvSpeed.setText(String.format(Locale.US, "%.1f km/h", s.speedRaw / 10.0));
        tvTemp.setText(String.format(Locale.US, "%.0f° / %d°C", s.bodyTempC10 / 10.0, s.bmsTemp1C));
        if (s.designCap10mAh > 0 && s.remainCap10mAh > 0) {
            int health = Math.round(100f * s.remainCap10mAh / s.designCap10mAh);
            tvHealth.setText(health + "% · " + s.cycles + "c");
        } else {
            tvHealth.setText(s.cycles + " cyc");
        }

        markSeg(kersBtns, Math.min(2, Math.max(0, s.kersMode)));
        markSeg(alarmBtns, Math.min(3, Math.max(0, s.alarmLevel)));
        markSeg(rangeDispBtns, s.rangeDisplayOn ? 1 : 0);
        markSeg(autoOffBtns, s.autoOffMin <= 5 ? 0 : (s.autoOffMin <= 10 ? 1 : 2));
        markSeg(chgLimBtns, s.chargeLimitPct <= 82 ? 0 : (s.chargeLimitPct <= 92 ? 1 : 2));

        renderCells(s.cellMv);
        tvFw.setText(String.format(Locale.US, "VCU %s · MCU %s · BMS %s · BLE %s · AirLock %s",
                s.fwVcu, s.fwMcu, s.fwBms, s.fwBle, s.airLockEnabled ? "On" : "Off"));

        // --- Tacho & PiP updates ---
        double spd = s.speedRaw / 10.0;
        double absW = Math.abs(w);
        String rngStr = String.format(Locale.US, "%s%.1f", s.hasLearnedRange ? "" : "~", dispRangeKm);
        int bodyTempC = Math.round(s.bodyTempC10 / 10.0f);

        tvTachoSpeed.setText(String.format(Locale.US, "%.1f", spd));
        float spdFrac = (float) Math.max(0.0, Math.min(1.0, spd / 22.0));
        int spdColor = spd >= 19.5 ? AMBER : (spd >= 12.0 ? BLUE : GREEN);
        tachoSpeedFill.setBackground(roundRect(spdColor, 0, 5));
        ((LinearLayout.LayoutParams) tachoSpeedFill.getLayoutParams()).weight = spdFrac;
        ((LinearLayout.LayoutParams) tachoSpeedTrack.getChildAt(1).getLayoutParams()).weight = 1f - spdFrac;
        tachoSpeedTrack.requestLayout();

        boolean isRegen = !s.charging && w < -1.0;
        boolean isFlowIn = s.charging || isRegen;
        tvTachoPowerLbl.setText(s.charging ? "CHARGING POWER" : (isRegen ? "REGEN POWER" : "POWER"));
        tvTachoPower.setText(isRegen
                ? String.format(Locale.US, "-%.0f W", absW)
                : String.format(Locale.US, "%.0f W", absW));
        tvTachoPower.setTextColor(isFlowIn ? GREEN_TXT : (absW > 800 ? AMBER : BLUE));
        tvTachoVa.setText(String.format(Locale.US, "%.2f V · %.2f A", v, a));
        float pwrFrac = (float) Math.max(0.0, Math.min(1.0, absW / 1200.0));
        int pwrColor = isFlowIn ? GREEN : (absW > 800 ? AMBER : BLUE);
        tachoPowerFill.setBackground(roundRect(pwrColor, 0, 5));
        ((LinearLayout.LayoutParams) tachoPowerFill.getLayoutParams()).weight = pwrFrac;
        ((LinearLayout.LayoutParams) tachoPowerTrack.getChildAt(1).getLayoutParams()).weight = 1f - pwrFrac;
        tachoPowerTrack.requestLayout();

        tvTachoBat.setText(s.batteryPct + "%");
        tvTachoRange.setText(rngStr + " km");
        tvTachoTrip.setText(String.format(Locale.US, "%.1f km", s.currentTripDm / 10.0));
        tvTachoChg.setText(String.format(Locale.US, "%.1f km", s.sinceChargeDm / 10.0));
        tvTachoMaxSpd.setText(String.format(Locale.US, "%.1f km/h", s.tripMaxSpeedRaw / 10.0));
        tvTachoPeakW.setText(s.tripPeakPowerW + " W");
        int rm = s.tripRideSec / 60;
        int rs = s.tripRideSec % 60;
        tvTachoTime.setText(String.format(Locale.US, "%02d:%02d", rm, rs));
        tvTachoTemp.setText(String.format(Locale.US, "%d° / %d°C", bodyTempC, s.bmsTemp1C));
        if (s.errorCode != 0 || s.warnCode != 0) {
            tvTachoErr.setVisibility(View.VISIBLE);
            tvTachoErr.setText("ERR " + s.errorCode + " · WARN " + s.warnCode);
        } else {
            tvTachoErr.setVisibility(View.GONE);
        }

        // PiP compact overlay
        tvPipSpeed.setText(String.format(Locale.US, "%.1f", spd));
        tvPipSpeed.setTextColor(spd >= 19.5 ? AMBER : TEXT);
        tvPipPower.setText(isRegen
                ? String.format(Locale.US, "-%.0fW", absW)
                : String.format(Locale.US, "%.0fW", absW));
        tvPipPower.setTextColor(isFlowIn ? GREEN_TXT : (absW > 950 ? RED : (absW > 600 ? AMBER : BLUE)));
        if (pipPowerBar != null) {
            pipPowerBar.setPower(w, s.charging);
        }
        tvPipBat.setText(s.batteryPct + "%");
        tvPipBat.setTextColor(s.batteryPct < 15 ? RED : (s.batteryPct < 30 ? AMBER : GREEN_TXT));
        tvPipTrip.setText(String.format(Locale.US, "%.1f", s.currentTripDm / 10.0));
        tvPipRange.setText(String.format(Locale.US, "%.1f", dispRangeKm));

        if (s.currentTripDm >= 1) {
            refreshTrips();
        }

        // Auto-close PiP window when the scooter powers down / locks (while keeping ScooterService alive).
        if (inPip && s.hasTelemetry) {
            if (s.awake) {
                pipSawAwake = true;
            } else if (pipSawAwake) {
                pipSawAwake = false;
                ScooterStateBus.log("Scooter powered off — closing PiP");
                finish();
            }
        }
    }

    private void renderCells(int[] cells) {
        if (cells == null || cells.length == 0) return;
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int mv : cells) {
            if (mv < min) min = mv;
            if (mv > max) max = mv;
        }
        int delta = max - min;
        tvCellMin.setText(min + " mV");
        tvCellMax.setText(max + " mV");
        tvCellDelta.setText(delta + " mV");
        tvCellDelta.setTextColor(delta > 50 ? AMBER : GREEN_TXT);

        cellBarRow.removeAllViews();
        cellLabelRow.removeAllViews();
        int lo = 3000, hi = 4250;
        for (int i = 0; i < cells.length; i++) {
            int mv = cells[i];
            float frac = Math.max(0.08f, Math.min(1f, (mv - lo) / (float) (hi - lo)));
            View bar = new View(this);
            int color = (mv == min && delta > 30) ? AMBER : GREEN;
            bar.setBackground(roundRect(color, 0, 3));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(dp(52) * frac), 1f);
            lp.leftMargin = dp(2);
            lp.rightMargin = dp(2);
            bar.setLayoutParams(lp);
            cellBarRow.addView(bar);

            TextView lbl = txt(String.valueOf(i + 1), 9, MUTED, false);
            lbl.setGravity(Gravity.CENTER);
            lbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            cellLabelRow.addView(lbl);
        }
    }

    private void refreshTrips() {
        // Efficiency grouped by average body temperature across logged rides.
        tempStatsBox.removeAllViews();
        List<TripStore.TempBucket> buckets = tripStore.getTempEfficiencyBuckets();
        if (!buckets.isEmpty()) {
            tempStatsBox.addView(txt("EFFICIENCY BY TEMP", 10, MUTED, true));
            LinearLayout bRow = new LinearLayout(this);
            bRow.setOrientation(LinearLayout.VERTICAL);
            bRow.setPadding(0, dp(4), 0, dp(4));
            for (TripStore.TempBucket b : buckets) {
                LinearLayout line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.setBackground(roundRect(CARD_SUB, 0, 8));
                line.setPadding(dp(10), dp(6), dp(10), dp(6));
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                llp.bottomMargin = dp(4);
                line.setLayoutParams(llp);
                TextView lbl = txt(String.format(Locale.US, "%s · %d ride%s (%.1f km / %d%%)",
                        b.label, b.trips, b.trips == 1 ? "" : "s", b.km, b.usedPct), 11, MUTED, false);
                lbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView val = txt(String.format(Locale.US, "%.2f km/%%", b.kmPerPct()), 12, GREEN_TXT, true);
                line.addView(lbl);
                line.addView(val);
                bRow.addView(line);
            }
            tempStatsBox.addView(bRow);
        }

        List<TripStore.Trip> list = tripStore.getRecent(10);
        tripList.removeAllViews();
        if (list.isEmpty()) {
            tripList.addView(txt("No rides logged yet. Trips ≥ 0.1 km appear here automatically.", 12, MUTED, false));
            return;
        }
        for (TripStore.Trip t : list) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundRect(CARD_SUB, BORDER, 10));
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);
            String when = tripFmt.format(new Date(t.startMs));
            long mins = Math.max(1, (t.endMs - t.startMs) / 60_000L);
            String tempPart = "";
            if (t.hasTemp) {
                int tMin = Math.round(t.minTempC10 / 10f);
                int tMax = Math.round(t.maxTempC10 / 10f);
                tempPart = tMin == tMax ? (" · " + tMin + "°C") : (" · " + tMin + "°–" + tMax + "°C");
            }
            String meta = when + " · " + mins + " min" + tempPart + (t.gpsCount >= 2 ? " · GPS" : "");
            TextView left = txt(meta, 12, MUTED, false);
            left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView right = txt(String.format(Locale.US, "%.1f km  %d%%→%d%%  ›",
                    t.distDm / 10.0, t.startSoc, t.endSoc), 13, TEXT, true);
            row.addView(left);
            row.addView(right);
            final long tid = t.id;
            row.setOnClickListener(v -> {
                Intent i = new Intent(this, RideDetailActivity.class);
                i.putExtra(RideDetailActivity.EXTRA_TRIP_ID, tid);
                startActivity(i);
            });
            tripList.addView(row);
        }
    }

    private EditText darkInput(String value, boolean noSuggest) {
        EditText et = new EditText(this);
        et.setText(value);
        et.setTextColor(TEXT);
        et.setHintTextColor(MUTED);
        et.setTextSize(14);
        et.setSingleLine(true);
        et.setBackground(roundRect(CARD_SUB, BORDER, 10));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (noSuggest) et.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(10);
        et.setLayoutParams(lp);
        return et;
    }

    private void showSettingsDialog() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));
        sv.addView(box);

        box.addView(txt("Scooter MAC", 11, MUTED, true));
        EditText etMac = darkInput(prefs.getMac(), true);
        box.addView(etMac);

        box.addView(txt("BT Name / Serial", 11, MUTED, true));
        EditText etName = darkInput(prefs.getBtName(), true);
        box.addView(etName);

        Button btnScan = pillBtn("Scan for Nearby Scooters", BLUE, DARK_TEXT, 0, 10,
                v -> showScooterPickerDialog(etMac, etName, false));
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        sclp.bottomMargin = dp(12);
        btnScan.setLayoutParams(sclp);
        box.addView(btnScan, 0);

        box.addView(txt("BLE Pairing Key (32 hex chars)", 11, MUTED, true));
        EditText etKey = darkInput(prefs.getPairingKeyHex(), true);
        etKey.setTypeface(Typeface.MONOSPACE);
        etKey.setTextSize(12);
        box.addView(etKey);

        Switch swAuto = new Switch(this);
        swAuto.setText("Background auto-connect");
        swAuto.setTextColor(TEXT);
        swAuto.setChecked(prefs.isAutoConnect());
        swAuto.setPadding(0, dp(8), 0, dp(6));
        box.addView(swAuto);

        Switch swAuth = new Switch(this);
        swAuth.setText("Require unlock for notification Lock/Unlock");
        swAuth.setTextColor(TEXT);
        swAuth.setChecked(prefs.isRequireUnlockForActions());
        swAuth.setPadding(0, dp(6), 0, dp(6));
        box.addView(swAuth);

        Switch swRec = new Switch(this);
        swRec.setText("Auto-record trip curves (Speed/Power/V/SOC)");
        swRec.setTextColor(TEXT);
        swRec.setChecked(prefs.isAutoRecord());
        swRec.setPadding(0, dp(6), 0, dp(6));
        box.addView(swRec);

        Switch swGps = new Switch(this);
        swGps.setText("Passive GPS (only when Maps/navi is active)");
        swGps.setTextColor(TEXT);
        swGps.setChecked(prefs.isPassiveGps());
        swGps.setPadding(0, dp(6), 0, dp(12));
        box.addView(swGps);

        int initRssi = prefs.getRssiMin();
        TextView tvRssiLbl = txt(formatRssiLabel(initRssi), 12, MUTED, true);
        box.addView(tvRssiLbl);
        SeekBar sb = new SeekBar(this);
        sb.setMax(35);
        sb.setProgress(Math.max(0, Math.min(35, initRssi + 95)));
        sb.setPadding(0, dp(6), 0, dp(2));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                tvRssiLbl.setText(formatRssiLabel(-95 + p));
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(sb);
        TextView tvRssiHint = txt(
                "← Weaker / farther (-95)  ·  Stronger / closer (-60) →\n"
                        + "4 bars ≥ -65  ·  3 bars ≥ -75  ·  2 bars ≥ -85  ·  1 bar < -85\n"
                        + "Backoff breaks automatically at +12 dBm stronger (max -60).",
                10, MUTED, false);
        tvRssiHint.setPadding(0, 0, 0, dp(10));
        box.addView(tvRssiHint);

        Button btnBat = pillBtn("Disable Battery Optimization", CHIP_OFF, TEXT, BORDER, 10,
                v -> requestIgnoreBatteryOpt());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        blp.topMargin = dp(8);
        btnBat.setLayoutParams(blp);
        box.addView(btnBat);

        Button btnPair = pillBtn("Re-pair (Press Power Button)", CHIP_OFF, AMBER, BORDER, 10, v -> {
            prefs.setDevice(etMac.getText().toString(), etName.getText().toString(), etName.getText().toString());
            ScooterService.sendAction(this, ScooterService.ACTION_PAIR);
            Toast.makeText(this, "Press scooter Power button when prompted", Toast.LENGTH_LONG).show();
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        plp.topMargin = dp(8);
        btnPair.setLayoutParams(plp);
        box.addView(btnPair);

        Button btnLog = pillBtn("View Live BLE Log", CHIP_OFF, TEXT, BORDER, 10, v -> showLogDialog());
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        llp.topMargin = dp(8);
        btnLog.setLayoutParams(llp);
        box.addView(btnLog);

        Button btnGuide = pillBtn("Quick Setup Guide", CHIP_OFF, BLUE, BORDER, 10, v -> showOnboardingDialog(false));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        glp.topMargin = dp(8);
        btnGuide.setLayoutParams(glp);
        box.addView(btnGuide);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Settings")
                .setView(sv)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    prefs.setDevice(etMac.getText().toString(), etName.getText().toString(), etName.getText().toString());
                    prefs.setPairingKeyHex(etKey.getText().toString());
                    prefs.setAutoConnect(swAuto.isChecked());
                    prefs.setRequireUnlockForActions(swAuth.isChecked());
                    prefs.setAutoRecord(swRec.isChecked());
                    boolean wantGps = swGps.isChecked();
                    if (wantGps && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                        }, REQ_LOC_PERM);
                    } else {
                        prefs.setPassiveGps(wantGps);
                        ScooterService.sendAction(this, ScooterService.ACTION_SYNC_GPS);
                        if (wantGps && !hasBackgroundLocation()) {
                            promptBackgroundLocation();
                        }
                    }
                    prefs.setRssiMin(-95 + sb.getProgress());
                    ScooterService.sendAction(this, ScooterService.ACTION_START);
                })
                .show();
    }

    private static String formatRssiLabel(int rssi) {
        String tier;
        if (rssi >= -65) tier = "Excellent · 4 bars";
        else if (rssi >= -75) tier = "Strong · 3 bars";
        else if (rssi >= -85) tier = "Fair · 2 bars";
        else tier = "Weak · 1 bar";
        return "Auto-connect RSSI: " + rssi + " dBm (" + tier + ")";
    }

    private boolean hasBackgroundLocation() {
        if (Build.VERSION.SDK_INT < 29) return true;
        return checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void openBackgroundLocationSettings() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, REQ_BG_LOC_PERM);
                return;
            } catch (Throwable ignored) {}
        }
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            Toast.makeText(this, "Open App Info → Permissions → Location → Allow all the time", Toast.LENGTH_LONG).show();
        }
    }

    private void promptBackgroundLocation() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Allow Location All the Time")
                .setMessage("To record Passive GPS tracks while Google Maps is in the foreground (or with the screen off), open Location settings and choose \"Allow all the time\".\n\nOpenF3 never wakes the GPS chip on its own — it only reads fixes already requested by your navigation app.")
                .setNegativeButton("Later", null)
                .setPositiveButton("Open Location Settings", (d, w) -> openBackgroundLocationSettings())
                .show();
    }

    private boolean isIgnoringBatteryOpt() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void showOnboardingDialog(boolean isFirstRun) {
        final int TOTAL_STEPS = 4;
        final int[] step = {0};

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(14), dp(20), dp(14));

        // Top step label + 4-segment progress bar
        TextView tvStepLbl = txt("STEP 1 OF 4", 10, BLUE, true);
        root.addView(tvStepLbl);

        LinearLayout progRow = new LinearLayout(this);
        progRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        prLp.topMargin = dp(6);
        prLp.bottomMargin = dp(14);
        progRow.setLayoutParams(prLp);
        View[] progBars = new View[TOTAL_STEPS];
        for (int i = 0; i < TOTAL_STEPS; i++) {
            View seg = new View(this);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) slp.leftMargin = dp(5);
            seg.setLayoutParams(slp);
            progBars[i] = seg;
            progRow.addView(seg);
        }
        root.addView(progRow);

        ScrollView pageScroll = new ScrollView(this);
        LinearLayout pageBody = new LinearLayout(this);
        pageBody.setOrientation(LinearLayout.VERTICAL);
        pageScroll.addView(pageBody);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(310));
        pageScroll.setLayoutParams(psLp);
        root.addView(pageScroll);

        // Footer navigation bar (Back/Skip on left, Next/Finish on right)
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.topMargin = dp(12);
        footer.setLayoutParams(fLp);

        Button btnPrev = pillBtn("Skip", CHIP_OFF, MUTED, BORDER, 10, null);
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        b1Lp.rightMargin = dp(8);
        btnPrev.setLayoutParams(b1Lp);

        Button btnNext = pillBtn("Next →", BLUE, DARK_TEXT, 0, 10, null);
        btnNext.setLayoutParams(new LinearLayout.LayoutParams(0, dp(42), 1.3f));

        footer.addView(btnPrev);
        footer.addView(btnNext);
        root.addView(footer);

        final AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(root)
                .setCancelable(!isFirstRun)
                .create();

        final Runnable[] renderStep = {null};
        renderStep[0] = () -> {
            int s = step[0];
            tvStepLbl.setText("STEP " + (s + 1) + " OF " + TOTAL_STEPS);
            for (int i = 0; i < TOTAL_STEPS; i++) {
                progBars[i].setBackground(roundRect(i <= s ? BLUE : CHIP_OFF, 0, 2));
            }
            btnPrev.setText(s == 0 ? (isFirstRun ? "Skip" : "Close") : "← Back");
            btnNext.setText(s == TOTAL_STEPS - 1 ? "Finish" : "Next →");
            btnNext.setBackground(roundRect(s == TOTAL_STEPS - 1 ? GREEN : BLUE, 0, 10));

            pageBody.removeAllViews();
            wizardBleStatusFn = null;

            if (s == 0) {
                // --- Page 1: Scan & Pair Scooter ---
                pageBody.addView(txt("Pair Your Scooter", 18, TEXT, true));
                TextView sub = txt("Scan for your nearby F3 scooter, tap it in the list, and press its Power button once when prompted.\n\nNote: Opening the official Segway app later rotates the BLE key — just tap Re-pair in Settings afterward.", 12.5f, MUTED, false);
                sub.setPadding(0, dp(8), 0, dp(12));
                sub.setLineSpacing(dp(2), 1f);
                pageBody.addView(sub);

                TextView tvPairStatus = wizardStatusBox("", AMBER);
                pageBody.addView(tvPairStatus);
                Runnable updatePairStatus = () -> {
                    ScooterState st = ScooterStateBus.getState();
                    boolean hasMac = !prefs.getMac().isEmpty();
                    boolean hasKey = !prefs.getPairingKeyHex().isEmpty();
                    boolean connected = st.linkState == ScooterState.LinkState.CONNECTED;
                    boolean waitingBtn = st.linkState == ScooterState.LinkState.PAIRING_WAIT_BUTTON;
                    String statusLine;
                    int statusColor;
                    if (connected) {
                        String nm = prefs.getBtName().isEmpty() ? prefs.getMac() : prefs.getBtName();
                        statusLine = "● Paired & Connected (" + nm + ")";
                        statusColor = GREEN_TXT;
                    } else if (waitingBtn) {
                        statusLine = "● " + st.statusText;
                        statusColor = AMBER;
                    } else if (st.linkState == ScooterState.LinkState.CONNECTING
                            || st.linkState == ScooterState.LinkState.AUTHENTICATING) {
                        statusLine = "● " + st.statusText;
                        statusColor = BLUE;
                    } else if (hasMac && hasKey) {
                        statusLine = "● Configured: " + (prefs.getBtName().isEmpty() ? prefs.getMac() : prefs.getBtName());
                        statusColor = GREEN_TXT;
                    } else if (hasMac) {
                        statusLine = "● Selected " + prefs.getMac() + " — waiting to pair";
                        statusColor = AMBER;
                    } else {
                        statusLine = "● No scooter paired yet";
                        statusColor = AMBER;
                    }
                    tvPairStatus.setText(statusLine);
                    tvPairStatus.setTextColor(statusColor);
                };
                updatePairStatus.run();
                wizardBleStatusFn = updatePairStatus;

                boolean hasMac = !prefs.getMac().isEmpty();
                Button btnScan = pillBtn(hasMac ? "Scan / Switch Scooter" : "Scan & Pair Scooter",
                        BLUE, DARK_TEXT, 0, 10, v -> {
                            if (hasBlePermissions()) {
                                requestNeededPermissions();
                                showScooterPickerDialog(null, null, true);
                            } else {
                                pendingOpenScanner = true;
                                requestNeededPermissions();
                            }
                        });
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
                slp.topMargin = dp(10);
                btnScan.setLayoutParams(slp);
                pageBody.addView(btnScan);

                if (!hasBlePermissions()) {
                    Button btnPerm = pillBtn("Grant Bluetooth & Notification Permissions",
                            CHIP_OFF, TEXT, BORDER, 10, v -> requestNeededPermissions());
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
                    plp.topMargin = dp(8);
                    btnPerm.setLayoutParams(plp);
                    pageBody.addView(btnPerm);
                }
            } else if (s == 1) {
                // --- Page 2: Classic Bluetooth (AirLock & Headsets) ---
                pageBody.addView(txt("Best Bluetooth Setup", 18, TEXT, true));
                TextView sub = txt("If your phone is bonded to Segway ScooterXXXX for AirLock in Android Bluetooth settings, open its gear icon and turn OFF:", 12.5f, MUTED, false);
                sub.setPadding(0, dp(8), 0, dp(10));
                sub.setLineSpacing(dp(2), 1f);
                pageBody.addView(sub);

                pageBody.addView(wizardTipCard("Phone calls  →  OFF",
                        "Stops the scooter from hijacking your Bluetooth headset/earbuds on incoming calls (OpenF3 mirrors caller ID over BLE instead)."));
                pageBody.addView(wizardTipCard("Input device  →  OFF",
                        "Eliminates random BLE disconnects while OpenF3 still wakes the scooter for hands-free walk-up AirLock."));

                Button btnBt = pillBtn("Open Android Bluetooth Settings", BLUE, DARK_TEXT, 0, 10, v -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                    } catch (Throwable t) {
                        Toast.makeText(this, "Open Android Settings → Connected devices", Toast.LENGTH_LONG).show();
                    }
                });
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
                blp.topMargin = dp(6);
                btnBt.setLayoutParams(blp);
                pageBody.addView(btnBt);
            } else if (s == 2) {
                // --- Page 3: TFT Navigation, Calls & Floating Maps HUD ---
                pageBody.addView(txt("Navigation & Maps HUD", 18, TEXT, true));
                TextView sub = txt("Mirror Google Maps / OsmAnd turns & incoming call alerts straight to the scooter screen, plus an optional translucent vertical HUD over Maps.", 12, MUTED, false);
                sub.setPadding(0, dp(6), 0, dp(8));
                sub.setLineSpacing(dp(2), 1f);
                pageBody.addView(sub);

                boolean notifOk = hasNotificationAccess();
                boolean ovOk = hasOverlayPermission();
                pageBody.addView(wizardStatusBox(
                        (notifOk ? "● Notification Access: Granted" : "● Notification Access: Needed for Maps & Calls")
                                + "\n" + (ovOk ? "● Overlay Access: Granted" : "● Overlay Access: Optional (for Maps HUD)"),
                        (notifOk && ovOk) ? GREEN_TXT : AMBER));

                Switch swMir = new Switch(this);
                swMir.setText("Mirror Maps / OsmAnd / Calls to scooter");
                swMir.setTextColor(TEXT);
                swMir.setTextSize(13);
                swMir.setChecked(prefs.isNavMirrorEnabled());
                swMir.setPadding(0, dp(6), 0, dp(4));
                swMir.setOnCheckedChangeListener((bv, checked) -> {
                    prefs.setNavMirrorEnabled(checked);
                    if (swNavMirror != null) swNavMirror.setChecked(checked);
                });
                pageBody.addView(swMir);

                Switch swHud = new Switch(this);
                swHud.setText("Auto-show Floating HUD over Maps");
                swHud.setTextColor(TEXT);
                swHud.setTextSize(13);
                swHud.setChecked(prefs.isNavHudEnabled());
                swHud.setPadding(0, dp(2), 0, dp(8));
                swHud.setOnCheckedChangeListener((bv, checked) -> {
                    prefs.setNavHudEnabled(checked);
                    if (swNavHud != null) swNavHud.setChecked(checked);
                    ScooterService.sendAction(this, ScooterService.ACTION_HUD_SYNC);
                });
                pageBody.addView(swHud);

                LinearLayout row1 = new LinearLayout(this);
                row1.setOrientation(LinearLayout.HORIZONTAL);
                Button btnNotif = pillBtn("Notification Access", notifOk ? CHIP_OFF : BLUE,
                        notifOk ? TEXT : DARK_TEXT, notifOk ? BORDER : 0, 10, v -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                            } catch (Throwable t) {
                                Toast.makeText(this, "Open Settings → Special App Access → Notification Access", Toast.LENGTH_LONG).show();
                            }
                        });
                LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, dp(40), 1.2f);
                nLp.rightMargin = dp(8);
                btnNotif.setLayoutParams(nLp);

                Button btnOv = pillBtn("Overlay Access", ovOk ? CHIP_OFF : BLUE,
                        ovOk ? TEXT : DARK_TEXT, ovOk ? BORDER : 0, 10, v -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Throwable t) {
                                Toast.makeText(this, "Open Settings → Special App Access → Display over other apps", Toast.LENGTH_LONG).show();
                            }
                        });
                btnOv.setLayoutParams(new LinearLayout.LayoutParams(0, dp(40), 1f));
                row1.addView(btnNotif);
                row1.addView(btnOv);
                pageBody.addView(row1);

                if (!notifOk) {
                    TextView tip = txt("Android 13+ sideload tip: if Notification Access is greyed out, tap App Info below → ⋮ (top right) → Allow restricted settings first.", 10.5f, MUTED, false);
                    tip.setPadding(0, dp(8), 0, dp(6));
                    pageBody.addView(tip);
                    Button btnInfo = pillBtn("Open App Info (Allow Restricted Settings)", CHIP_OFF, AMBER, BORDER, 10, v -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Throwable ignored) {}
                    });
                    btnInfo.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));
                    pageBody.addView(btnInfo);
                }
            } else {
                // --- Page 4: Background Reliability & Passive GPS ---
                pageBody.addView(txt("Background & Route Maps", 18, TEXT, true));
                TextView sub = txt("Two optional tweaks for rock-solid background auto-connect and OpenStreetMap ride tracks (0% extra GPS drain — only piggybacks when Maps is active).", 12, MUTED, false);
                sub.setPadding(0, dp(8), 0, dp(10));
                sub.setLineSpacing(dp(2), 1f);
                pageBody.addView(sub);

                boolean batOk = isIgnoringBatteryOpt();
                boolean fineGps = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
                boolean bgGps = hasBackgroundLocation();
                boolean gpsOn = prefs.isPassiveGps() && fineGps;
                String gpsStatus = !gpsOn
                        ? "● Passive GPS Route Logging: Off (optional)"
                        : (bgGps
                                ? "● Passive GPS Route Logging: Always allowed ✓"
                                : "● Passive GPS: Foreground only — set to \"Allow all the time\"");
                pageBody.addView(wizardStatusBox(
                        (batOk ? "● Battery Optimization: Unrestricted ✓" : "● Battery Optimization: Still restricted")
                                + "\n" + gpsStatus,
                        (batOk && (!gpsOn || bgGps)) ? GREEN_TXT : AMBER));

                Button btnBat = pillBtn(batOk ? "Battery Optimization: Unrestricted ✓" : "Disable Battery Optimization",
                        batOk ? CHIP_OFF : BLUE, batOk ? GREEN_TXT : DARK_TEXT, batOk ? BORDER : 0, 10,
                        v -> requestIgnoreBatteryOpt());
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
                bLp.topMargin = dp(10);
                btnBat.setLayoutParams(bLp);
                pageBody.addView(btnBat);

                Button btnGps = pillBtn(
                        !gpsOn ? "Enable Passive GPS (Optional)"
                                : (bgGps ? "Passive GPS: Always Allowed ✓" : "Set Location to \"Allow all the time\""),
                        (gpsOn && !bgGps) ? BLUE : CHIP_OFF,
                        (gpsOn && !bgGps) ? DARK_TEXT : (gpsOn ? GREEN_TXT : TEXT),
                        (gpsOn && !bgGps) ? 0 : BORDER,
                        10, v -> {
                            if (!fineGps) {
                                requestPermissions(new String[]{
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                }, REQ_LOC_PERM);
                            } else if (!prefs.isPassiveGps()) {
                                prefs.setPassiveGps(true);
                                ScooterService.sendAction(this, ScooterService.ACTION_SYNC_GPS);
                                if (wizardRefreshFn != null) wizardRefreshFn.run();
                            } else if (!bgGps) {
                                openBackgroundLocationSettings();
                            } else {
                                prefs.setPassiveGps(false);
                                ScooterService.sendAction(this, ScooterService.ACTION_SYNC_GPS);
                                if (wizardRefreshFn != null) wizardRefreshFn.run();
                            }
                        });
                LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
                gLp.topMargin = dp(8);
                btnGps.setLayoutParams(gLp);
                pageBody.addView(btnGps);

                if (gpsOn && !bgGps) {
                    TextView bgTip = txt("Tap the button above and select \"Allow all the time\" so GPS tracks keep recording while Google Maps is open or the screen is off.", 11, MUTED, false);
                    bgTip.setPadding(0, dp(6), 0, 0);
                    pageBody.addView(bgTip);
                }

                TextView doneHint = txt("You can re-open this guide anytime under Settings → Quick Setup Guide.", 10.5f, MUTED, false);
                doneHint.setPadding(0, dp(10), 0, 0);
                pageBody.addView(doneHint);
            }
        };

        btnPrev.setOnClickListener(v -> {
            if (step[0] == 0) {
                prefs.setOnboardingDone(true);
                dlg.dismiss();
                if (isFirstRun) requestNeededPermissions();
            } else {
                step[0]--;
                renderStep[0].run();
            }
        });
        btnNext.setOnClickListener(v -> {
            if (step[0] < TOTAL_STEPS - 1) {
                step[0]++;
                renderStep[0].run();
            } else {
                prefs.setOnboardingDone(true);
                dlg.dismiss();
                if (isFirstRun) requestNeededPermissions();
                ScooterService.sendAction(this, ScooterService.ACTION_START);
            }
        });

        wizardRefreshFn = () -> {
            if (dlg.isShowing() && renderStep[0] != null) {
                renderStep[0].run();
            }
        };
        dlg.setOnDismissListener(d -> {
            wizardRefreshFn = null;
            wizardBleStatusFn = null;
        });
        renderStep[0].run();
        dlg.show();
    }

    private TextView wizardStatusBox(String text, int color) {
        TextView tv = txt(text, 12, color, true);
        tv.setBackground(roundRect(CARD_SUB, BORDER, 10));
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout wizardTipCard(String title, String body) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundRect(CARD_SUB, BORDER, 10));
        c.setPadding(dp(12), dp(9), dp(12), dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        c.setLayoutParams(lp);
        c.addView(txt(title, 12.5f, TEXT, true));
        TextView b = txt(body, 11.5f, MUTED, false);
        b.setPadding(0, dp(3), 0, 0);
        b.setLineSpacing(dp(2), 1f);
        c.addView(b);
        return c;
    }

    private static final class ScannedScooter {
        final String mac;
        String name;
        int rssi;
        ScannedScooter(String mac, String name, int rssi) {
            this.mac = mac;
            this.name = name;
            this.rssi = rssi;
        }
    }

    private void showScooterPickerDialog(EditText etMac, EditText etName, boolean autoPair) {
        if (!hasBlePermissions()) {
            pendingOpenScanner = (etMac == null);
            requestNeededPermissions();
            Toast.makeText(this, "Grant Bluetooth permission to scan for scooters", Toast.LENGTH_SHORT).show();
            return;
        }
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) {
            Toast.makeText(this, "Enable Bluetooth first", Toast.LENGTH_SHORT).show();
            return;
        }
        BluetoothLeScanner scanner = ad.getBluetoothLeScanner();
        if (scanner == null) {
            Toast.makeText(this, "BLE scanner unavailable", Toast.LENGTH_SHORT).show();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(12), dp(18), dp(6));

        TextView tvScanStatus = txt("Scanning for nearby Ninebot / F3 scooters…", 12, BLUE, true);
        tvScanStatus.setPadding(0, 0, 0, dp(8));
        root.addView(tvScanStatus);

        Switch swAll = new Switch(this);
        swAll.setText("Show all named BLE devices");
        swAll.setTextColor(MUTED);
        swAll.setTextSize(12);
        swAll.setChecked(false);
        swAll.setPadding(0, 0, 0, dp(8));
        root.addView(swAll);

        ScrollView sv = new ScrollView(this);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240));
        sv.setLayoutParams(svLp);
        root.addView(sv);

        final Map<String, ScannedScooter> found = new LinkedHashMap<>();
        final Map<String, TextView[]> rowHolders = new LinkedHashMap<>(); // mac -> [nameTv, rssiTv]
        final boolean[] scanRunning = {false};
        final AlertDialog[] dlgRef = {null};
        final Runnable[] stopScanFn = {null};

        TextView emptyTv = txt("Listening for nearby scooters…", 12, MUTED, false);
        emptyTv.setPadding(dp(4), dp(12), dp(4), dp(12));
        listBox.addView(emptyTv);

        Runnable resetList = () -> {
            found.clear();
            rowHolders.clear();
            listBox.removeAllViews();
            emptyTv.setText(scanRunning[0]
                    ? "Listening for nearby scooters…"
                    : "Nothing detected yet. Make sure the scooter is awake or nearby, then tap Rescan.");
            listBox.addView(emptyTv);
        };

        ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult r) {
                if (r == null || r.getDevice() == null) return;
                String mac = r.getDevice().getAddress();
                if (mac == null || mac.isEmpty()) return;
                String name = null;
                if (r.getScanRecord() != null) name = r.getScanRecord().getDeviceName();
                if (name == null || name.isEmpty()) {
                    try { name = r.getDevice().getName(); } catch (SecurityException ignored) {}
                }
                if (swAll.isChecked() && (name == null || name.trim().isEmpty())) return;
                String finalName = (name == null || name.trim().isEmpty()) ? "(Unnamed BLE device)" : name.trim();
                int rssi = r.getRssi();
                runOnUiThread(() -> {
                    ScannedScooter cur = found.get(mac);
                    if (cur != null) {
                        // Update existing row in-place (never removeAllViews mid-tap!).
                        if (!finalName.startsWith("(")) cur.name = finalName;
                        cur.rssi = rssi;
                        TextView[] holder = rowHolders.get(mac);
                        if (holder != null) {
                            holder[0].setText(cur.name);
                            int rColor = cur.rssi >= -70 ? GREEN_TXT : (cur.rssi >= -82 ? AMBER : MUTED);
                            holder[1].setText(cur.rssi + " dBm  ›");
                            holder[1].setTextColor(rColor);
                        }
                        return;
                    }
                    ScannedScooter sc = new ScannedScooter(mac, finalName, rssi);
                    found.put(mac, sc);
                    if (emptyTv.getParent() == listBox) {
                        listBox.removeView(emptyTv);
                    }
                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    StateListDrawable bg = new StateListDrawable();
                    bg.addState(new int[]{android.R.attr.state_pressed}, roundRect(0xFF2B3543, BLUE, 12));
                    bg.addState(new int[]{}, roundRect(CARD_SUB, BORDER, 12));
                    row.setBackground(bg);
                    row.setClickable(true);
                    row.setPadding(dp(12), dp(10), dp(12), dp(10));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = dp(8);
                    row.setLayoutParams(rlp);

                    LinearLayout info = new LinearLayout(MainActivity.this);
                    info.setOrientation(LinearLayout.VERTICAL);
                    info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView nameTv = txt(sc.name, 14, TEXT, true);
                    info.addView(nameTv);
                    TextView macTv = txt(sc.mac, 11, MUTED, false);
                    macTv.setTypeface(Typeface.MONOSPACE);
                    info.addView(macTv);
                    row.addView(info);

                    int rColor = sc.rssi >= -70 ? GREEN_TXT : (sc.rssi >= -82 ? AMBER : MUTED);
                    TextView rssiTv = txt(sc.rssi + " dBm  ›", 12, rColor, true);
                    rssiTv.setFontFeatureSettings("tnum");
                    row.addView(rssiTv);

                    row.setOnClickListener(v -> {
                        stopScanFn[0].run();
                        String chosenName = sc.name.startsWith("(") ? "" : sc.name;
                        if (etMac != null) etMac.setText(sc.mac);
                        if (etName != null && !chosenName.isEmpty()) etName.setText(chosenName);
                        prefs.setDevice(sc.mac, chosenName, chosenName);
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        if (autoPair || prefs.getPairingKeyHex().isEmpty()) {
                            ScooterService.sendAction(MainActivity.this, ScooterService.ACTION_PAIR);
                            Toast.makeText(MainActivity.this, "Pairing with " + (chosenName.isEmpty() ? sc.mac : chosenName)
                                    + " — press scooter Power button when prompted", Toast.LENGTH_LONG).show();
                        } else {
                            ScooterService.sendAction(MainActivity.this, ScooterService.ACTION_START);
                            Toast.makeText(MainActivity.this, "Selected " + (chosenName.isEmpty() ? sc.mac : chosenName), Toast.LENGTH_SHORT).show();
                        }
                    });

                    // Insert sorted by strongest RSSI without destroying existing rows.
                    int insertAt = listBox.getChildCount();
                    for (int i = 0; i < listBox.getChildCount(); i++) {
                        Object tag = listBox.getChildAt(i).getTag();
                        if (tag instanceof ScannedScooter && sc.rssi > ((ScannedScooter) tag).rssi) {
                            insertAt = i;
                            break;
                        }
                    }
                    row.setTag(sc);
                    rowHolders.put(mac, new TextView[]{nameTv, rssiTv});
                    listBox.addView(row, insertAt);
                    tvScanStatus.setText("Found " + found.size() + " device" + (found.size() == 1 ? "" : "s") + " — tap to select");
                    tvScanStatus.setTextColor(GREEN_TXT);
                });
            }
        };

        Runnable stopTimeout = () -> {
            if (stopScanFn[0] != null) stopScanFn[0].run();
            if (found.isEmpty()) {
                emptyTv.setText("Nothing detected yet. Make sure the scooter is awake or nearby, then tap Rescan.");
            }
            tvScanStatus.setText(found.isEmpty()
                    ? "No scooters found — move closer or toggle 'Show all named BLE devices'"
                    : ("Found " + found.size() + " device" + (found.size() == 1 ? "" : "s") + " — tap to select"));
            tvScanStatus.setTextColor(found.isEmpty() ? AMBER : GREEN_TXT);
        };

        stopScanFn[0] = () -> {
            uiHandler.removeCallbacks(stopTimeout);
            if (!scanRunning[0]) return;
            scanRunning[0] = false;
            try { scanner.stopScan(cb); } catch (Throwable ignored) {}
        };

        Runnable startScan = () -> {
            stopScanFn[0].run();
            scanRunning[0] = true;
            resetList.run();
            tvScanStatus.setText(swAll.isChecked()
                    ? "Scanning all named BLE devices…"
                    : "Scanning for nearby Ninebot / F3 scooters…");
            tvScanStatus.setTextColor(BLUE);
            try {
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .setReportDelay(0)
                        .build();
                if (swAll.isChecked()) {
                    scanner.startScan(null, settings, cb);
                } else {
                    ScanFilter filter = new ScanFilter.Builder()
                            .setServiceUuid(ParcelUuid.fromString(F3Regs.NORDIC_SVC))
                            .build();
                    scanner.startScan(Collections.singletonList(filter), settings, cb);
                }
                uiHandler.postDelayed(stopTimeout, 12_000L);
            } catch (Throwable t) {
                scanRunning[0] = false;
                tvScanStatus.setText("Scan failed: " + t.getMessage());
                tvScanStatus.setTextColor(RED);
            }
        };

        swAll.setOnCheckedChangeListener((bv, checked) -> startScan.run());

        AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Select Scooter")
                .setView(root)
                .setNeutralButton("Rescan", null)
                .setNegativeButton("Cancel", null)
                .create();
        dlgRef[0] = dlg;
        dlg.setOnDismissListener(d -> stopScanFn[0].run());
        dlg.show();
        Button rescanBtn = dlg.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (rescanBtn != null) {
            rescanBtn.setOnClickListener(v -> startScan.run());
        }
        startScan.run();
    }

    private void showLogDialog() {
        List<String> lines = ScooterStateBus.getLogs();
        StringBuilder sb = new StringBuilder();
        for (int i = lines.size() - 1; i >= 0; i--) {
            sb.append(lines.get(i)).append('\n');
        }
        TextView tv = txt(sb.length() == 0 ? "No logs yet." : sb.toString(), 11, TEXT, false);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Live BLE Log")
                .setView(sv)
                .setPositiveButton("Close", null)
                .show();
    }

    /** Full-height vertical PiP power gauge: motor discharge rises up from zero line, regen drops down in green. */
    private static final class VerticalPowerBarView extends View {
        private static final float MAX_DRIVE_W = 1200f;
        private static final float MAX_REGEN_W = 400f;
        private static final float ZERO_FRAC = 0.80f; // top 80% = drive (0..1200W), bottom 20% = regen (0..-400W)

        private final Paint trackP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zeroP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float powerW = 0f;
        private boolean charging = false;

        VerticalPowerBarView(android.content.Context ctx) {
            super(ctx);
            trackP.setColor(CHIP_OFF);
            tickP.setColor(0x558B949E);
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
            // Subtle 400 W and 800 W reference ticks in the drive zone.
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

            // Crisp zero baseline.
            canvas.drawLine(0f, zeroY, w, zeroY, zeroP);
        }
    }

    private static final class SignalBarsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int rssi = 0;
        private boolean active = false;

        SignalBarsView(android.content.Context ctx) {
            super(ctx);
        }

        void setRssi(int rssi, boolean active) {
            if (this.rssi == rssi && this.active == active) return;
            this.rssi = rssi;
            this.active = active;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int bars = 0;
            int litColor = MUTED;
            if (rssi != 0) {
                if (rssi >= -65) {
                    bars = 4;
                    litColor = GREEN_TXT;
                } else if (rssi >= -75) {
                    bars = 3;
                    litColor = GREEN_TXT;
                } else if (rssi >= -85) {
                    bars = 2;
                    litColor = AMBER;
                } else {
                    bars = 1;
                    litColor = RED;
                }
                if (!active) {
                    litColor = (litColor & 0x00FFFFFF) | 0x88000000;
                }
            }
            float w = getWidth();
            float h = getHeight();
            float gap = w * 0.10f;
            float bw = (w - gap * 3f) / 4f;
            float r = bw * 0.35f;
            int offColor = 0xFF30363D;
            for (int i = 0; i < 4; i++) {
                float bh = h * (0.28f + 0.24f * i);
                float left = i * (bw + gap);
                float top = h - bh;
                paint.setColor(i < bars ? litColor : offColor);
                canvas.drawRoundRect(left, top, left + bw, h, r, r, paint);
            }
        }
    }

    private void requestIgnoreBatteryOpt() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                Toast.makeText(this, "Already exempted", Toast.LENGTH_SHORT).show();
                return;
            }
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "Open App Info → Battery → Unrestricted", Toast.LENGTH_LONG).show();
        }
    }
}
