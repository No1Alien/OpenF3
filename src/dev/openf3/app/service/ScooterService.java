package dev.openf3.app.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;
import dev.openf3.app.R;
import dev.openf3.app.data.ChargeTracker;
import dev.openf3.app.data.Prefs;
import dev.openf3.app.data.TripStore;
import dev.openf3.app.proto.F3Nav;
import dev.openf3.app.proto.F3Regs;
import dev.openf3.app.proto.ScooterBleClient;
import dev.openf3.app.proto.ScooterState;
import dev.openf3.app.ui.MainActivity;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground BLE service with:
 * - Low-power hardware-filtered scanning
 * - RSSI gate + 2-hit hysteresis (edge-of-range anti-flap)
 * - Exponential backoff on short/failed sessions
 * - Silent persistent notification with live Battery %, Trip, and Lock/Unlock/Light/Pause buttons
 * - Adaptive polling (1.5s UI open / 15s background active / 60s locked & parked)
 */
public final class ScooterService extends Service {
    public static final String ACTION_START        = "dev.openf3.app.START";
    public static final String ACTION_CONNECT_NOW  = "dev.openf3.app.CONNECT_NOW";
    public static final String ACTION_PAIR         = "dev.openf3.app.PAIR";
    public static final String ACTION_DISCONNECT   = "dev.openf3.app.DISCONNECT";
    public static final String ACTION_TOGGLE_LOCK  = "dev.openf3.app.TOGGLE_LOCK";
    public static final String ACTION_LOCK         = "dev.openf3.app.LOCK";
    public static final String ACTION_UNLOCK       = "dev.openf3.app.UNLOCK";
    public static final String ACTION_SET_KERS     = "dev.openf3.app.SET_KERS";
    public static final String ACTION_SET_RANGE    = "dev.openf3.app.SET_RANGE";
    public static final String ACTION_SET_AUTOOFF  = "dev.openf3.app.SET_AUTOOFF";
    public static final String ACTION_SET_ALARM    = "dev.openf3.app.SET_ALARM";
    public static final String ACTION_SET_CHGLIM   = "dev.openf3.app.SET_CHGLIM";
    public static final String ACTION_PAUSE_2H     = "dev.openf3.app.PAUSE_2H";
    public static final String ACTION_RESUME       = "dev.openf3.app.RESUME";
    public static final String ACTION_REFRESH      = "dev.openf3.app.REFRESH";
    public static final String ACTION_RESET_CHARGE = "dev.openf3.app.RESET_CHARGE";
    public static final String ACTION_RESET_PEAKS  = "dev.openf3.app.RESET_PEAKS";
    public static final String ACTION_SYNC_GPS     = "dev.openf3.app.SYNC_GPS";
    public static final String ACTION_NAV_UPDATE   = "dev.openf3.app.NAV_UPDATE";
    public static final String ACTION_NAV_HUD_ACTIVE = "dev.openf3.app.NAV_HUD_ACTIVE";
    public static final String ACTION_NAV_STOP     = "dev.openf3.app.NAV_STOP";
    public static final String ACTION_NAV_TEST     = "dev.openf3.app.NAV_TEST";
    public static final String ACTION_HUD_SYNC     = "dev.openf3.app.HUD_SYNC";
    public static final String ACTION_HUD_PREVIEW  = "dev.openf3.app.HUD_PREVIEW";
    public static final String ACTION_CALL_START   = "dev.openf3.app.CALL_START";
    public static final String ACTION_CALL_END     = "dev.openf3.app.CALL_END";
    public static final String EXTRA_VALUE         = "val";
    public static final String EXTRA_NAV_ICON      = "nav_icon";
    public static final String EXTRA_NAV_STEP_M    = "nav_step_m";
    public static final String EXTRA_NAV_REM_M     = "nav_rem_m";
    public static final String EXTRA_NAV_REM_S     = "nav_rem_s";
    public static final String EXTRA_NAV_ROAD      = "nav_road";
    public static final String EXTRA_CALL_NAME     = "call_name";
    public static final String EXTRA_CALL_MISSED   = "call_missed";

    private static final String CHANNEL_ID = "openf3_status";
    private static final int NOTIF_ID = 1001;
    private static final int[] BACKOFF_SEC = {10, 30, 120, 300, 900};
    private static final long STABLE_SESSION_MS = 60_000L;
    private static final long GRACE_HOLD_MS = 20_000L;
    private static final long IDLE_BACKOFF_MS = 180_000L; // 3 min (covers long red lights / rail crossings)
    private static final int FAST_RETRY_RSSI = -72;
    private static final int CLOSE_ONE_HIT_RSSI = -68;
    private static final int FAST_RETRY_MAX = 3;
    private static final long FAST_RETRY_MS = 2500L;
    private static final long IDLE_MISSED_DISPLAY_MS = 5 * 60_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busyConnecting = new AtomicBoolean(false);
    private final AtomicBoolean scanning = new AtomicBoolean(false);

    private Prefs prefs;
    private TripStore tripStore;
    private ChargeTracker chargeTracker;
    private NavHudOverlay navHud;
    private volatile boolean hudPreview = false;
    private volatile boolean hudDismissedForRoute = false;
    private NotificationManager nm;
    private LocationManager lm;
    private boolean passiveGpsActive = false;
    private volatile Location lastPassiveFix = null;
    private BluetoothAdapter adapter;
    private ScooterBleClient client;
    private ScooterState.Builder state = new ScooterState.Builder();

    private int rssiHitCount = 0;
    private long lastRssiHitMs = 0L;
    private int backoffStep = 0;
    private int fastRetryCount = 0;
    private long nextAutoAttemptMs = 0L;
    private boolean authBackoff = false;
    private long sessionConnectedMs = 0L;
    private long lastDetailsPollMs = 0L;
    private long lastFastPollMs = 0L;
    private long lastActivityMs = 0L;
    private long lastSeenOdoDm = -1L;
    private boolean prevAwake = false;
    private int lastTripDm = 0;
    private boolean navActive = false;
    private boolean realNavActive = false;
    private long navStartedMs = 0L;
    private int lastNavIcon = F3Nav.ARROW_STRAIGHT;
    private int lastNavStepM = 0;
    private int lastNavRemM = 0;
    private int lastNavRemS = 0;
    private String lastRealNavRoad = "";
    private boolean callActive = false;
    private String currentCaller = "";
    private String callDisplay = "";
    private int missedCallCount = 0;
    private String lastMissedCaller = "";
    private boolean idleMissedActive = false;
    private final Runnable idleMissedClearTask = () -> worker.execute(this::clearIdleMissedOverlay);
    private String lastNavRoad = "";
    private int lastNavTotalM = -1;
    private long lastNavTxMs = 0L;
    private final Object navLock = new Object();
    private int[] pendingNavInts = null; // [icon, stepM, remM, remS]
    private String pendingNavRoad = "";
    private boolean navFlushScheduled = false;
    private final Runnable navFlushTask = () -> {
        final int[] vals;
        final String road;
        synchronized (navLock) {
            navFlushScheduled = false;
            vals = pendingNavInts;
            road = pendingNavRoad;
            pendingNavInts = null;
        }
        if (vals != null) {
            worker.execute(() -> handleNavUpdate(vals[0], vals[1], vals[2], vals[3], road));
        }
    };
    private boolean firstDetailsDone = false;
    private boolean forceNextPollDetails = false;
    private boolean manualDisconnect = false;
    private long graceDropAtMs = 0L;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (client != null && client.isConnected()) {
                worker.execute(() -> doPollOnce());
            }
            scheduleNextPoll();
        }
    };

    private final Runnable graceTask = () -> {
        if (client == null || !client.isConnected()) {
            if (prefs.isPausedNow()) {
                state.linkState = ScooterState.LinkState.PAUSED;
                state.statusText = "Paused";
            } else {
                state.linkState = ScooterState.LinkState.SCANNING;
                state.statusText = "Waiting for scooter";
            }
            publishAndNotify();
        }
    };

    private final Runnable retryScanTask = this::ensureScannerState;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        tripStore = new TripStore(this);
        chargeTracker = new ChargeTracker(this);
        navHud = new NavHudOverlay(this, prefs, () -> {
            if (hudPreview) {
                hudPreview = false;
            } else {
                hudDismissedForRoute = true;
            }
            syncNavHud();
        });
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
        createChannel();
        startForegroundSafe(buildNotification());
        syncPassiveGps();
        ScooterStateBus.log("Service started");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundSafe(buildNotification());
        String action = intent == null ? ACTION_START : intent.getAction();
        if (action == null) action = ACTION_START;

        switch (action) {
            case ACTION_START:
                syncPassiveGps();
                ensureScannerState();
                break;
            case ACTION_SYNC_GPS:
                syncPassiveGps();
                break;
            case ACTION_NAV_UPDATE: {
                if ((client == null || !client.isConnected()) && !busyConnecting.get() && !manualDisconnect) {
                    ensureScannerState();
                }
                final int icon = intent.getIntExtra(EXTRA_NAV_ICON, F3Nav.ARROW_STRAIGHT);
                final int stepM = intent.getIntExtra(EXTRA_NAV_STEP_M, 0);
                final int remM = intent.getIntExtra(EXTRA_NAV_REM_M, stepM);
                final int remS = intent.getIntExtra(EXTRA_NAV_REM_S, 0);
                final String road = intent.getStringExtra(EXTRA_NAV_ROAD) == null ? "" : intent.getStringExtra(EXTRA_NAV_ROAD);
                // Coalesce rapid Maps bursts into a single latest snapshot (max ~1 update / 650 ms).
                synchronized (navLock) {
                    pendingNavInts = new int[]{icon, stepM, remM, remS};
                    pendingNavRoad = road;
                    if (!navFlushScheduled) {
                        navFlushScheduled = true;
                        long wait = Math.max(0L, 650L - (System.currentTimeMillis() - lastNavTxMs));
                        main.postDelayed(navFlushTask, wait);
                    }
                }
                break;
            }
            case ACTION_NAV_HUD_ACTIVE:
                if ((client == null || !client.isConnected()) && !busyConnecting.get() && !manualDisconnect) {
                    ensureScannerState();
                }
                worker.execute(() -> {
                    boolean wasReal = realNavActive;
                    realNavActive = true;
                    if (!wasReal) navStartedMs = System.currentTimeMillis();
                    syncNavHud();
                    if (!wasReal && client != null && client.isConnected() && !state.awake) {
                        main.post(this::scheduleNextPoll);
                    }
                });
                break;
            case ACTION_NAV_STOP:
                worker.execute(this::handleNavStop);
                break;
            case ACTION_CALL_START: {
                if ((client == null || !client.isConnected()) && !busyConnecting.get() && !manualDisconnect) {
                    ensureScannerState();
                }
                String name = intent.getStringExtra(EXTRA_CALL_NAME);
                worker.execute(() -> handleCallStart(name));
                break;
            }
            case ACTION_CALL_END: {
                boolean missed = intent.getBooleanExtra(EXTRA_CALL_MISSED, false);
                worker.execute(() -> handleCallEnd(missed));
                break;
            }
            case ACTION_NAV_TEST:
                worker.execute(this::handleNavTest);
                break;
            case ACTION_HUD_SYNC:
                if (!prefs.isNavHudEnabled()) hudPreview = false;
                syncNavHud();
                break;
            case ACTION_HUD_PREVIEW:
                hudPreview = !hudPreview;
                syncNavHud();
                break;
            case ACTION_CONNECT_NOW:
                prefs.clearPause();
                manualDisconnect = false;
                authBackoff = false;
                backoffStep = 0;
                fastRetryCount = 0;
                nextAutoAttemptMs = 0L;
                rssiHitCount = 0;
                triggerConnect(false);
                break;
            case ACTION_PAIR:
                prefs.clearPause();
                manualDisconnect = false;
                authBackoff = false;
                backoffStep = 0;
                fastRetryCount = 0;
                nextAutoAttemptMs = 0L;
                triggerConnect(true);
                break;
            case ACTION_DISCONNECT:
                manualDisconnect = true;
                resetMissedCalls();
                stopScanner();
                worker.execute(this::disconnectInternal);
                state.linkState = ScooterState.LinkState.IDLE;
                state.statusText = "Disconnected";
                publishAndNotify();
                break;
            case ACTION_PAUSE_2H:
                prefs.pauseForMinutes(120);
                stopScanner();
                worker.execute(this::disconnectInternal);
                state.linkState = ScooterState.LinkState.PAUSED;
                state.pausedUntilMs = prefs.getPausedUntilMs();
                state.statusText = "Auto-connect paused (2h)";
                ScooterStateBus.log("Auto-connect paused for 2 hours");
                publishAndNotify();
                break;
            case ACTION_RESUME:
                prefs.clearPause();
                manualDisconnect = false;
                authBackoff = false;
                backoffStep = 0;
                fastRetryCount = 0;
                nextAutoAttemptMs = 0L;
                state.pausedUntilMs = 0L;
                state.statusText = "Waiting for scooter";
                ScooterStateBus.log("Auto-connect resumed");
                publishAndNotify();
                ensureScannerState();
                break;
            case ACTION_TOGGLE_LOCK:
                lastActivityMs = System.currentTimeMillis();
                worker.execute(() -> handleSetAwake(!state.awake));
                break;
            case ACTION_LOCK:
                lastActivityMs = System.currentTimeMillis();
                worker.execute(() -> handleSetAwake(false));
                break;
            case ACTION_UNLOCK:
                lastActivityMs = System.currentTimeMillis();
                worker.execute(() -> handleSetAwake(true));
                break;
            case ACTION_REFRESH:
                lastActivityMs = System.currentTimeMillis();
                forceNextPollDetails = true;
                if (client != null && client.isConnected()) {
                    worker.execute(this::doPollOnce);
                } else {
                    ensureScannerState();
                }
                break;
            case ACTION_RESET_CHARGE:
                if (state.hasTelemetry) {
                    chargeTracker.resetCurrentCycle(state.odoDm, state.batteryPct);
                    state.sinceChargeDm = 0;
                    state.chargeAnchorSoc = state.batteryPct;
                    state.chargeUsedPct = 0;
                    publishAndNotify();
                }
                break;
            case ACTION_RESET_PEAKS:
                worker.execute(() -> {
                    tripStore.resetCurrentTrip(state.hasTelemetry ? state.odoDm : -1L, state.batteryPct);
                    lastTripDm = 0;
                    state.currentTripDm = 0;
                    state.tripMaxSpeedRaw = 0;
                    state.tripPeakPowerW = 0;
                    state.tripRideSec = 0;
                    resetMissedCalls();
                    publishAndNotify();
                });
                break;
            case ACTION_SET_KERS: {
                int v = intent.getIntExtra(EXTRA_VALUE, 0);
                worker.execute(() -> writeSetting("KERS", F3Regs.BOARD_VCU, F3Regs.VCU_KERS, v, false));
                break;
            }
            case ACTION_SET_RANGE: {
                boolean on = intent.getIntExtra(EXTRA_VALUE, 1) != 0;
                worker.execute(() -> {
                    if (client == null || !client.isConnected()) return;
                    boolean ok = client.setRangeDisplay(on);
                    ScooterStateBus.log("Range display -> " + on + (ok ? " OK" : " FAILED"));
                    if (ok) { state.rangeDisplayOn = on; publishAndNotify(); }
                });
                break;
            }
            case ACTION_SET_AUTOOFF: {
                int v = intent.getIntExtra(EXTRA_VALUE, 5);
                worker.execute(() -> writeSetting("Auto-off", F3Regs.BOARD_VCU, F3Regs.VCU_AUTO_OFF, v, false));
                break;
            }
            case ACTION_SET_ALARM: {
                int v = intent.getIntExtra(EXTRA_VALUE, 1);
                worker.execute(() -> writeSetting("Alarm", F3Regs.BOARD_VCU, F3Regs.VCU_ALARM_LEVEL, v, false));
                break;
            }
            case ACTION_SET_CHGLIM: {
                int v = intent.getIntExtra(EXTRA_VALUE, 100);
                worker.execute(() -> writeSetting("Charge limit", F3Regs.BOARD_BMS1, F3Regs.BMS_CHARGE_LIMIT, v, true));
                break;
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (navHud != null) navHud.hide();
        stopPassiveGps();
        stopScanner();
        worker.execute(this::disconnectInternal);
        worker.shutdown();
        super.onDestroy();
    }

    private void syncPassiveGps() {
        if (lm == null) return;
        boolean want = prefs.isPassiveGps()
                && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (want && !passiveGpsActive) {
            try {
                // PASSIVE_PROVIDER never powers on the GPS chip; it only piggybacks fixes
                // requested by Google Maps, OsmAnd, or another active navigation app.
                lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 1000L, 1f, passiveListener, Looper.getMainLooper());
                passiveGpsActive = true;
                ScooterStateBus.log("Passive GPS listener enabled (0% extra GPS drain)");
            } catch (Throwable t) {
                ScooterStateBus.log("Passive GPS unavailable: " + t.getMessage());
            }
        } else if (!want && passiveGpsActive) {
            stopPassiveGps();
        }
    }

    private void stopPassiveGps() {
        if (!passiveGpsActive || lm == null) return;
        try { lm.removeUpdates(passiveListener); } catch (Throwable ignored) {}
        passiveGpsActive = false;
        lastPassiveFix = null;
    }

    private final LocationListener passiveListener = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            if (loc == null) return;
            // Ignore coarse cell/Wi-Fi estimates (>50m) so route plots stay crisp.
            if (loc.hasAccuracy() && loc.getAccuracy() > 50f) return;
            lastPassiveFix = loc;
        }
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onProviderDisabled(String provider) {}
        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundSafe(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            ScooterStateBus.log("startForeground err: " + t.getMessage());
        }
    }

    private boolean hasBlePermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensureScannerState() {
        main.removeCallbacks(retryScanTask);
        if (client != null && client.isConnected()) return;
        if (busyConnecting.get()) return;
        if (manualDisconnect) return;

        if (prefs.isPausedNow()) {
            stopScanner();
            state.linkState = ScooterState.LinkState.PAUSED;
            state.pausedUntilMs = prefs.getPausedUntilMs();
            state.statusText = "Auto-connect paused";
            publishAndNotify();
            return;
        }
        state.pausedUntilMs = 0L;

        if (!prefs.isAutoConnect()) {
            stopScanner();
            state.linkState = ScooterState.LinkState.IDLE;
            state.statusText = "Auto-connect off";
            publishAndNotify();
            return;
        }
        if (adapter == null || !adapter.isEnabled() || !hasBlePermission()) {
            stopScanner();
            state.linkState = ScooterState.LinkState.IDLE;
            state.statusText = "Bluetooth or permission needed";
            publishAndNotify();
            return;
        }
        String mac = prefs.getMac();
        if (mac.isEmpty()) {
            stopScanner();
            state.linkState = ScooterState.LinkState.IDLE;
            state.statusText = "No scooter configured";
            publishAndNotify();
            return;
        }
        if (prefs.getPairingKeyHex().isEmpty()) {
            stopScanner();
            state.linkState = ScooterState.LinkState.IDLE;
            state.statusText = "Tap Re-pair to pair scooter";
            publishAndNotify();
            return;
        }
        long now = System.currentTimeMillis();
        boolean inBackoff = now < nextAutoAttemptMs;
        if (inBackoff && authBackoff) {
            stopScanner();
            long waitMs = Math.min(60_000L, nextAutoAttemptMs - now);
            state.linkState = ScooterState.LinkState.SCANNING;
            state.statusText = "Key rejected — re-pair in Settings";
            publishAndNotify();
            main.postDelayed(retryScanTask, waitMs);
            return;
        }
        if (inBackoff) {
            long remSec = (nextAutoAttemptMs - now + 999) / 1000;
            state.linkState = ScooterState.LinkState.SCANNING;
            state.statusText = "Backoff " + remSec + "s (close-range active)";
            publishAndNotify();
            main.postDelayed(retryScanTask, Math.min(60_000L, nextAutoAttemptMs - now));
            // Fall through to keep low-power scan alive for close-range proximity override.
        }
        if (scanning.get()) return;

        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return;
        try {
            ScanFilter filter = new ScanFilter.Builder()
                    .setDeviceAddress(mac)
                    .setServiceUuid(ParcelUuid.fromString(F3Regs.NORDIC_SVC))
                    .build();
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                    .setReportDelay(0)
                    .build();
            scanner.startScan(Collections.singletonList(filter), settings, scanCallback);
            scanning.set(true);
            if (!inBackoff) {
                state.linkState = ScooterState.LinkState.SCANNING;
                state.statusText = "Waiting for scooter…";
                publishAndNotify();
            }
            ScooterStateBus.log("Low-power scan active for " + mac + " (RSSI >= " + prefs.getRssiMin() + " dBm)");
        } catch (Throwable t) {
            ScooterStateBus.log("Scan start failed: " + t.getMessage());
        }
    }

    private void stopScanner() {
        if (!scanning.getAndSet(false)) return;
        try {
            if (adapter != null && adapter.isEnabled() && hasBlePermission()) {
                BluetoothLeScanner sc = adapter.getBluetoothLeScanner();
                if (sc != null) sc.stopScan(scanCallback);
            }
        } catch (Throwable ignored) {}
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (manualDisconnect || prefs.isPausedNow() || busyConnecting.get()) return;
            if (client != null && client.isConnected()) return;
            if (authBackoff) return;

            int rssi = result.getRssi();
            state.rssi = rssi;
            int minRssi = prefs.getRssiMin();
            long now = System.currentTimeMillis();
            boolean inBackoff = now < nextAutoAttemptMs;
            // During backoff, require a much stronger signal (+12 dBm, capped at -60 dBm)
            // so walking right up to the scooter catches immediately while wall ghosts stay quiet.
            int reqRssi = inBackoff ? Math.min(-60, minRssi + 12) : minRssi;
            if (rssi < reqRssi) {
                rssiHitCount = 0;
                return;
            }
            if (now - lastRssiHitMs > 12_000L) {
                rssiHitCount = 0;
            }
            lastRssiHitMs = now;
            rssiHitCount++;
            // Standing right next to the scooter (RSSI >= -68 dBm): connect on 1 hit so walk-up
            // AirLock wakes immediately; keep 2-hit hysteresis for weaker/farther signals.
            boolean immediateClose = !inBackoff && rssi >= CLOSE_ONE_HIT_RSSI;
            if (immediateClose || rssiHitCount >= 2) {
                rssiHitCount = 0;
                if (inBackoff) {
                    nextAutoAttemptMs = 0L;
                    ScooterStateBus.log("Close-range override (" + rssi + " dBm >= " + reqRssi + " dBm), breaking backoff");
                }
                String name = result.getDevice().getName();
                if (name != null && !name.isEmpty() && prefs.getBtName().isEmpty()) {
                    prefs.setDevice(result.getDevice().getAddress(), name, name);
                }
                ScooterStateBus.log("Scooter in range (RSSI " + rssi + " dBm"
                        + (immediateClose ? ", close 1-hit" : "") + "), connecting");
                triggerConnect(false);
            }
        }
    };

    private void triggerConnect(boolean forcePair) {
        if (!hasBlePermission() || adapter == null || !adapter.isEnabled()) {
            state.linkState = ScooterState.LinkState.ERROR;
            state.statusText = "Enable Bluetooth & grant permissions";
            publishAndNotify();
            return;
        }
        String mac = prefs.getMac();
        if (mac.isEmpty()) {
            state.linkState = ScooterState.LinkState.ERROR;
            state.statusText = "Set scooter MAC in Settings";
            publishAndNotify();
            return;
        }
        if (!busyConnecting.compareAndSet(false, true)) {
            if (forcePair) {
                ScooterStateBus.log("Preempting in-flight connect for pairing...");
                ScooterBleClient old = client;
                if (old != null) old.close();
                main.postDelayed(() -> triggerConnect(true), 400L);
            }
            return;
        }
        stopScanner();
        main.removeCallbacks(graceTask);
        main.removeCallbacks(pollTask);

        state.linkState = forcePair ? ScooterState.LinkState.PAIRING_WAIT_BUTTON : ScooterState.LinkState.CONNECTING;
        state.statusText = forcePair ? "Connecting to pair…" : "Connecting…";
        publishAndNotify();

        worker.execute(() -> {
            try {
                boolean hadClient = (client != null);
                disconnectInternal();
                if (hadClient) {
                    sleepQuiet(350); // let BLE link finish tearing down before reconnecting
                }
                BluetoothDevice dev = adapter.getRemoteDevice(mac);
                String btName = prefs.getBtName();
                if (btName.isEmpty()) btName = dev.getName();
                if (btName == null || btName.isEmpty()) {
                    throw new IllegalStateException("Scooter BT name (serial) missing in Settings");
                }
                ScooterBleClient c = new ScooterBleClient(this, bleListener);
                client = c;
                c.connectAndAuth(dev, btName, prefs.getPairingKeyHex(), forcePair);
                sessionConnectedMs = System.currentTimeMillis();
                lastActivityMs = sessionConnectedMs;
                if (realNavActive) navStartedMs = sessionConnectedMs;
                prevAwake = false;
                firstDetailsDone = false;
                state.linkState = ScooterState.LinkState.CONNECTED;
                state.statusText = "Connected";
                publishAndNotify();
                doPollOnce();
                scheduleNextPoll();
            } catch (ScooterBleClient.AuthRejectedException e) {
                ScooterStateBus.log("Auth rejected: " + e.getMessage());
                disconnectInternal();
                // Stop auto-retrying (even close-range) if pairing key is wrong/missing.
                authBackoff = true;
                nextAutoAttemptMs = System.currentTimeMillis() + 10 * 60_000L;
                state.linkState = ScooterState.LinkState.ERROR;
                state.statusText = e.getMessage();
                publishAndNotify();
            } catch (Throwable t) {
                ScooterStateBus.log("Connect error: " + t.getMessage());
                disconnectInternal();
                authBackoff = false;
                long delayMs = scheduleRetryOrBackoff();
                state.linkState = ScooterState.LinkState.ERROR;
                state.statusText = "Connect failed — retrying";
                publishAndNotify();
                main.postDelayed(retryScanTask, delayMs);
            } finally {
                busyConnecting.set(false);
            }
        });
    }

    private void disconnectInternal() {
        main.removeCallbacks(pollTask);
        main.removeCallbacks(navFlushTask);
        main.removeCallbacks(idleMissedClearTask);
        synchronized (navLock) {
            navFlushScheduled = false;
            pendingNavInts = null;
        }
        // Reset only BLE/TFT session state — preserve phone-side realNavActive & cached route
        // so starting Google Maps before connecting (or brief BLE drops) immediately pushes nav
        // to the TFT once connected and unlocked.
        navActive = false;
        idleMissedActive = false;
        syncNavHud();
        callActive = false;
        currentCaller = "";
        callDisplay = "";
        lastNavRoad = "";
        lastNavTotalM = -1;
        ScooterBleClient c = client;
        client = null;
        if (c != null) {
            c.close();
        }
        tripStore.onSessionEnded();
    }

    private long scheduleRetryOrBackoff() {
        if (state.rssi >= FAST_RETRY_RSSI && state.rssi < 0 && fastRetryCount < FAST_RETRY_MAX) {
            fastRetryCount++;
            nextAutoAttemptMs = System.currentTimeMillis() + FAST_RETRY_MS;
            String msg = "Fast retry " + fastRetryCount + "/" + FAST_RETRY_MAX + " in 2.5s (RSSI " + state.rssi + " dBm)";
            Log.i("OpenF3", msg);
            ScooterStateBus.log(msg);
            return FAST_RETRY_MS;
        }
        applyBackoff();
        return 2000L;
    }

    private void applyBackoff() {
        int sec = BACKOFF_SEC[Math.min(backoffStep, BACKOFF_SEC.length - 1)];
        if (backoffStep < BACKOFF_SEC.length - 1) backoffStep++;
        nextAutoAttemptMs = System.currentTimeMillis() + sec * 1000L;
        ScooterStateBus.log("Anti-flap backoff: next attempt in " + sec + "s");
    }

    private void doPollOnce() {
        ScooterBleClient c = client;
        if (c == null || !c.isConnected()) return;
        c.readRssi();
        ScooterState.Builder res = c.pollFast(state);
        if (res == null) {
            ScooterStateBus.log("Poll timeout (checking link)");
            return;
        }
        // Reset backoff once a session stays healthy for >= 60s.
        if (sessionConnectedMs > 0 && System.currentTimeMillis() - sessionConnectedMs >= STABLE_SESSION_MS) {
            backoffStep = 0;
            fastRetryCount = 0;
        }
        long now = System.currentTimeMillis();
        int newTripDm = tripStore.onOdometerUpdate(state.odoDm, state.batteryPct);
        if (newTripDm < lastTripDm) {
            state.tripMaxSpeedRaw = 0;
            state.tripPeakPowerW = 0;
            state.tripRideSec = 0;
        }
        lastTripDm = newTripDm;
        state.currentTripDm = newTripDm;
        if (state.speedRaw > state.tripMaxSpeedRaw) {
            state.tripMaxSpeedRaw = state.speedRaw;
        }
        if (!state.charging) {
            // Standard Ninebot BMS sign: + = discharging (motor), - = regen/charging.
            int powerW = (int) Math.round((state.voltC100 / 100.0) * (state.curC100 / 100.0));
            if (powerW > state.tripPeakPowerW) {
                state.tripPeakPowerW = powerW;
            }
        }
        if (lastFastPollMs > 0 && state.speedRaw > 0) {
            long dtSec = Math.min(30L, Math.max(0L, (now - lastFastPollMs) / 1000L));
            state.tripRideSec += (int) dtSec;
        }
        lastFastPollMs = now;

        // Track genuine activity (movement, odometer change, charging, or fresh unlock/power-on)
        boolean odoMoved = lastSeenOdoDm >= 0 && state.odoDm > lastSeenOdoDm;
        boolean justWoke = !prevAwake && state.awake;
        boolean justLocked = prevAwake && !state.awake;
        if (justLocked) {
            resetMissedCalls();
            navActive = false;
            lastNavRoad = "";
            lastNavTotalM = -1;
        }
        if (state.speedRaw > 0 || odoMoved || state.charging || justWoke || lastActivityMs == 0L) {
            lastActivityMs = now;
        }
        lastSeenOdoDm = state.odoDm;
        prevAwake = state.awake;

        // App-side idle auto-off: guarantees the scooter powers off after rAutoOffMin
        // even when active BLE polling prevents the scooter's internal timer from firing.
        if (state.awake && state.speedRaw == 0 && !state.charging) {
            int autoOffMin = Math.max(5, state.autoOffMin > 0 ? state.autoOffMin : 5);
            long idleMs = now - lastActivityMs;
            if (idleMs >= autoOffMin * 60_000L) {
                ScooterStateBus.log("Idle auto-off after " + autoOffMin + " min (sending closeAcc)");
                boolean ok = c.setAwake(false);
                if (ok) {
                    state.awake = false;
                    prevAwake = false;
                    resetMissedCalls();
                    navActive = false;
                    lastNavRoad = "";
                    lastNavTotalM = -1;
                }
                lastActivityMs = now;
            }
        }

        if (!firstDetailsDone || forceNextPollDetails || now - lastDetailsPollMs >= 60_000L) {
            c.pollDetails(state, !firstDetailsDone);
            firstDetailsDone = true;
            forceNextPollDetails = false;
            lastDetailsPollMs = now;
        }

        if (prefs.isAutoRecord() && ((state.awake && !state.charging) || state.speedRaw > 0)) {
            // Store signed BMS power directly (+ = discharge, - = charge/regen).
            int recPowerW = (int) Math.round((state.voltC100 / 100.0) * (state.curC100 / 100.0));
            Location fix = lastPassiveFix;
            boolean freshGps = false;
            double lat = 0.0, lon = 0.0, alt = 0.0;
            if (fix != null && (now - fix.getTime()) <= 15_000L) {
                freshGps = true;
                lat = fix.getLatitude();
                lon = fix.getLongitude();
                alt = fix.hasAltitude() ? fix.getAltitude() : 0.0;
            }
            tripStore.recordSample(state.speedRaw, recPowerW,
                    state.voltC100, state.curC100, state.batteryPct, state.bodyTempC10,
                    firstDetailsDone, state.bmsTemp1C,
                    state.odoDm, freshGps, lat, lon, alt);
        }

        ChargeTracker.Snapshot cs = chargeTracker.update(state.odoDm, state.batteryPct, state.charging);
        state.sinceChargeDm = cs.sinceChargeDm;
        state.chargeAnchorSoc = cs.anchorSoc;
        state.chargeUsedPct = cs.usedPct;
        state.hasLearnedRange = cs.hasLearned;
        state.learnedKmPerPct = cs.kmPerPct;
        state.linkState = ScooterState.LinkState.CONNECTED;
        state.updatedMs = now;
        state.statusText = state.charging
                ? String.format(Locale.US, "Charging · %.2f A", Math.abs(state.curC100) / 100.0)
                : (state.awake ? "Unlocked / On" : "Locked / Standby");
        publishAndNotify();
        // If Google Maps was already navigating before power-on / reconnect, push it to the TFT now.
        if (state.awake && realNavActive && !navActive && prefs.isNavMirrorEnabled()) {
            handleNavUpdate(lastNavIcon, lastNavStepM, lastNavRemM, lastNavRemS, lastRealNavRoad);
        }
    }

    private void scheduleNextPoll() {
        main.removeCallbacks(pollTask);
        if (client == null || !client.isConnected()) return;
        long now = System.currentTimeMillis();
        boolean parkedIdle = !state.charging && state.speedRaw == 0
                && lastActivityMs > 0L && (now - lastActivityMs) >= IDLE_BACKOFF_MS;
        long delayMs;
        if (!state.awake && state.speedRaw == 0 && !state.charging) {
            // Watch for unlock (3s) only during the first 2 min after starting nav / connecting,
            // then drop back to 60s standby (e.g. scooter powered off in a car trunk).
            boolean navWakeWatch = realNavActive && navStartedMs > 0L && (now - navStartedMs) < 120_000L;
            delayMs = navWakeWatch ? 3_000L : 60_000L;
        } else if (parkedIdle) {
            // Comfortably past long red lights (>3 min stationary & unplugged): relax polling
            delayMs = ScooterStateBus.isUiVisible() ? 5_000L : 60_000L;
        } else if (ScooterStateBus.isTachoActive() || (navHud != null && navHud.isShowing())) {
            delayMs = 800L;  // Snappy live speed & power updates on Tacho / PiP / Maps HUD
        } else if (ScooterStateBus.isUiVisible()) {
            delayMs = 1500L;
        } else if (prefs.isAutoRecord() && state.speedRaw > 0) {
            delayMs = 2000L; // Smooth curve logging while riding with screen off
        } else {
            delayMs = 15_000L; // Background brief stop / charging
        }
        main.postDelayed(pollTask, delayMs);
    }

    private void handleSetAwake(boolean wantOpen) {
        ScooterBleClient c = client;
        if (c == null || !c.isConnected()) {
            ScooterStateBus.log("Not connected — reconnecting to " + (wantOpen ? "unlock" : "lock"));
            triggerConnect(false);
            return;
        }
        // Pause periodic polling so the BLE->VCU UART isn't congested during lock/unlock.
        main.removeCallbacks(pollTask);
        state.statusText = wantOpen ? "Unlocking…" : "Locking…";
        publishAndNotify();
        boolean ok = c.setAwake(wantOpen);
        ScooterStateBus.log((wantOpen ? "Unlock/On" : "Lock/Off") + (ok ? " OK" : " FAILED"));
        if (ok) {
            state.awake = wantOpen;
            prevAwake = wantOpen;
            if (!wantOpen) {
                resetMissedCalls();
                navActive = false;
                lastNavRoad = "";
                lastNavTotalM = -1;
            }
            lastActivityMs = System.currentTimeMillis();
            state.statusText = wantOpen ? "Unlocked / On" : "Locked / Standby";
        } else {
            // Sync real state from VCU if available so button never gets stuck stale.
            Integer rb = c.readU16(F3Regs.BOARD_VCU, F3Regs.VCU_BOOL);
            if (rb != null) {
                state.awake = (rb & F3Regs.BOOL_AWAKE_BIT) != 0;
                prevAwake = state.awake;
            }
            state.statusText = state.awake ? "Unlocked / On" : "Locked / Standby";
        }
        publishAndNotify();
        if (state.awake && realNavActive && !navActive && prefs.isNavMirrorEnabled()) {
            sleepQuiet(400); // let TFT finish waking before starting nav mode
            handleNavUpdate(lastNavIcon, lastNavStepM, lastNavRemM, lastNavRemS, lastRealNavRoad);
        }
        main.post(this::scheduleNextPoll);
    }

    private void handleNavUpdate(int icon, int stepM, int remM, int remS, String road) {
        boolean wasRealNav = realNavActive;
        realNavActive = true;
        if (!wasRealNav) {
            navStartedMs = System.currentTimeMillis();
        }
        if (idleMissedActive) {
            idleMissedActive = false;
            main.removeCallbacks(idleMissedClearTask);
        }
        lastNavIcon = icon;
        lastNavStepM = stepM;
        lastNavRemM = remM;
        lastNavRemS = remS;
        lastRealNavRoad = road == null ? "" : road;
        syncNavHud();
        ScooterBleClient c = client;
        if (c == null || !c.isConnected() || !state.awake) {
            if (!wasRealNav && c != null && c.isConnected()) {
                main.post(this::scheduleNextPoll);
            }
            return;
        }
        if (!prefs.isNavMirrorEnabled()) return;
        String displayRoad = callActive ? callDisplay : formatNavRoad(lastRealNavRoad);
        if (!navActive) {
            if (!c.startNav()) return;
            navActive = true;
            lastNavRoad = "";
            lastNavTotalM = -1;
            Log.i("OpenF3", "Nav started: icon=" + icon + " step=" + stepM + "m");
            ScooterStateBus.log("Nav started: icon=" + icon + " " + stepM + "m " + displayRoad);
            sleepQuiet(40);
        }
        int totalM = Math.max(remM, stepM);
        // Only send total distance on first frame or large route changes (>100 m) to avoid spam.
        if (lastNavTotalM < 0 || Math.abs(totalM - lastNavTotalM) > 100) {
            lastNavTotalM = totalM;
            c.sendNavTotalDistance(totalM);
            sleepQuiet(35);
        }
        if (!displayRoad.equals(lastNavRoad)) {
            // F3 Pro D TFT displays IDX_ROAD_NEXT (0x24) as the visible street/text line.
            c.sendNavRoad(true, displayRoad);
            lastNavRoad = displayRoad;
            sleepQuiet(35);
        }
        c.sendNavInfo(totalM, remS, icon, stepM, 1);
        lastNavTxMs = System.currentTimeMillis();
        lastActivityMs = lastNavTxMs; // keep scooter awake while actively navigating
    }

    private void handleCallStart(String rawName) {
        if (!prefs.isNavMirrorEnabled()) return;
        main.removeCallbacks(idleMissedClearTask);
        idleMissedActive = false;
        String clean = rawName == null ? "" : rawName.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim();
        currentCaller = clean.isEmpty() ? "Call" : clean;
        callDisplay = missedCallCount > 0 ? ("[!!] " + currentCaller) : currentCaller;
        callActive = true;
        ScooterBleClient c = client;
        if (c == null || !c.isConnected() || !state.awake) return;
        boolean navWasAlreadyActive = navActive;
        if (!navActive) {
            boolean ok = c.startNav();
            Log.i("OpenF3", "TFT call startNav=" + ok + " realNav=" + realNavActive);
            if (!ok) return;
            navActive = true;
            lastNavRoad = "";
            lastNavTotalM = -1;
            sleepQuiet(40);
            int totalM = realNavActive ? Math.max(lastNavRemM, lastNavStepM) : 0;
            c.sendNavTotalDistance(totalM);
            lastNavTotalM = totalM;
            sleepQuiet(35);
        }
        boolean rOk = c.sendNavRoad(true, callDisplay);
        lastNavRoad = callDisplay;
        sleepQuiet(35);
        boolean iOk;
        if (realNavActive) {
            int totalM = Math.max(lastNavRemM, lastNavStepM);
            iOk = c.sendNavInfo(totalM, lastNavRemS, lastNavIcon, lastNavStepM, 1);
        } else {
            iOk = c.sendNavInfo(0, 0, F3Nav.ARROW_STRAIGHT_DASHED, 0, 1);
        }
        // Only beep manually when nav screen was already open; startNav() beeps automatically.
        if (navWasAlreadyActive) {
            sleepQuiet(35);
            c.playSound(1);
        }
        lastNavTxMs = System.currentTimeMillis();
        lastActivityMs = lastNavTxMs;
        Log.i("OpenF3", "TFT call alert shown (roadOk=" + rOk + " infoOk=" + iOk + " beep=" + navWasAlreadyActive + " len=" + callDisplay.length() + ")");
        ScooterStateBus.log("TFT call alert shown");
    }

    private String formatNavRoad(String road) {
        String r = road == null ? "" : road;
        if (missedCallCount <= 0) return r;
        String prefix = "[" + missedCallCount + "] ";
        return r.isEmpty() ? prefix.trim() : (prefix + r);
    }

    private void resetMissedCalls() {
        missedCallCount = 0;
        lastMissedCaller = "";
        idleMissedActive = false;
        main.removeCallbacks(idleMissedClearTask);
    }

    private void clearIdleMissedOverlay() {
        if (!idleMissedActive) return;
        idleMissedActive = false;
        if (callActive || realNavActive) return;
        navActive = false;
        lastNavRoad = "";
        lastNavTotalM = -1;
        ScooterBleClient c = client;
        if (c != null && c.isConnected()) {
            c.stopNav();
        }
        Log.i("OpenF3", "Idle missed-call banner auto-cleared (5 min)");
    }

    private void handleCallEnd(boolean missed) {
        if (!callActive) {
            if (!missed && idleMissedActive) {
                clearIdleMissedOverlay();
            }
            return;
        }
        String endedCaller = currentCaller;
        callActive = false;
        currentCaller = "";
        callDisplay = "";
        if (missed && state.awake) {
            missedCallCount++;
            lastMissedCaller = endedCaller;
        }
        ScooterBleClient c = client;
        if (c == null || !c.isConnected() || !state.awake) {
            if (!realNavActive) {
                navActive = false;
                idleMissedActive = false;
                main.removeCallbacks(idleMissedClearTask);
                lastNavRoad = "";
                lastNavTotalM = -1;
            }
            return;
        }
        if (realNavActive) {
            idleMissedActive = false;
            main.removeCallbacks(idleMissedClearTask);
            // Immediately restore the real road name (with [N] missed-call badge if >0).
            String restoreRoad = formatNavRoad(lastRealNavRoad);
            c.sendNavRoad(true, restoreRoad);
            lastNavRoad = restoreRoad;
            sleepQuiet(35);
            int totalM = Math.max(lastNavRemM, lastNavStepM);
            c.sendNavInfo(totalM, lastNavRemS, lastNavIcon, lastNavStepM, 1);
            lastNavTxMs = System.currentTimeMillis();
        } else if (missed && missedCallCount > 0 && !lastMissedCaller.isEmpty()) {
            // No navigation active: show "[N] <last caller>" for up to 5 min, then restore speedometer.
            if (!navActive) {
                if (!c.startNav()) return;
                navActive = true;
                lastNavRoad = "";
                lastNavTotalM = 0;
                sleepQuiet(40);
                c.sendNavTotalDistance(0);
                sleepQuiet(35);
            }
            String idleText = "[" + missedCallCount + "] " + lastMissedCaller;
            c.sendNavRoad(true, idleText);
            lastNavRoad = idleText;
            sleepQuiet(35);
            c.sendNavInfo(0, 0, F3Nav.ARROW_STRAIGHT_DASHED, 0, 1);
            lastNavTxMs = System.currentTimeMillis();
            idleMissedActive = true;
            main.removeCallbacks(idleMissedClearTask);
            main.postDelayed(idleMissedClearTask, IDLE_MISSED_DISPLAY_MS);
        } else {
            idleMissedActive = false;
            main.removeCallbacks(idleMissedClearTask);
            navActive = false;
            lastNavRoad = "";
            lastNavTotalM = -1;
            c.stopNav();
        }
        Log.i("OpenF3", "TFT call alert cleared (missed=" + missed + " count=" + missedCallCount + " realNav=" + realNavActive + " idleBanner=" + idleMissedActive + ")");
        ScooterStateBus.log("TFT call alert cleared");
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void handleNavStop() {
        main.removeCallbacks(navFlushTask);
        synchronized (navLock) {
            navFlushScheduled = false;
            pendingNavInts = null;
        }
        realNavActive = false;
        navStartedMs = 0L;
        hudDismissedForRoute = false;
        lastRealNavRoad = "";
        syncNavHud();
        if (callActive) return; // keep ringing call alert until the call ends
        ScooterBleClient c = client;
        if (!navActive) return;
        navActive = false;
        lastNavRoad = "";
        lastNavTotalM = -1;
        if (c != null && c.isConnected()) {
            c.stopNav();
        }
    }

    private void handleNavTest() {
        ScooterBleClient c = client;
        if (c == null || !c.isConnected()) {
            ScooterStateBus.log("Nav test skipped: not connected");
            return;
        }
        if (!state.awake) {
            ScooterStateBus.log("Nav test: unlock/wake scooter first");
            return;
        }
        ScooterStateBus.log("Nav test: starting 10s LEFT arrow demo");
        if (!c.startNav()) return;
        navActive = true;
        c.sendNavTotalDistance(1200);
        c.sendNavRoad(false, "Testweg");
        c.sendNavRoad(true, "Hauptstrasse");
        for (int i = 0; i < 10 && c.isConnected() && state.awake; i++) {
            c.sendNavInfo(1200 - i * 10, 240 - i, F3Nav.ARROW_LEFT, Math.max(10, 100 - i * 10), 1);
            try { Thread.sleep(1000L); } catch (InterruptedException e) { break; }
        }
        c.stopNav();
        navActive = false;
        lastNavRoad = "";
        lastNavTotalM = -1;
        ScooterStateBus.log("Nav test finished");
    }

    private void writeSetting(String label, int board, int reg, int val, boolean cmdWrite) {
        ScooterBleClient c = client;
        if (c == null || !c.isConnected()) return;
        boolean ok = c.setAndVerifyU16(board, reg, val, cmdWrite);
        ScooterStateBus.log(label + " -> " + val + (ok ? " OK" : " FAILED"));
        if (ok) {
            switch (reg) {
                case F3Regs.VCU_KERS: state.kersMode = val; break;
                case F3Regs.VCU_AUTO_OFF:
                    state.autoOffMin = val;
                    lastActivityMs = System.currentTimeMillis();
                    break;
                case F3Regs.VCU_ALARM_LEVEL: state.alarmLevel = val; break;
                case F3Regs.BMS_CHARGE_LIMIT: state.chargeLimitPct = val; break;
            }
            publishAndNotify();
        }
    }

    private final ScooterBleClient.Listener bleListener = new ScooterBleClient.Listener() {
        @Override public void onLog(String msg) { ScooterStateBus.log(msg); }

        @Override public void onDisconnected(boolean unexpected) {
            main.post(() -> {
                main.removeCallbacks(pollTask);
                boolean wasShort = sessionConnectedMs == 0 || (System.currentTimeMillis() - sessionConnectedMs < 25_000L);
                disconnectInternal();
                if (unexpected && !manualDisconnect) {
                    long retryMs;
                    if (wasShort) {
                        retryMs = scheduleRetryOrBackoff();
                    } else {
                        backoffStep = 0;
                        fastRetryCount = 0;
                        retryMs = (state.rssi >= FAST_RETRY_RSSI && state.rssi < 0) ? FAST_RETRY_MS : 5000L;
                        nextAutoAttemptMs = System.currentTimeMillis() + retryMs;
                    }
                    // Hold current notification state briefly to prevent flicker.
                    graceDropAtMs = System.currentTimeMillis() + GRACE_HOLD_MS;
                    main.removeCallbacks(graceTask);
                    main.postDelayed(graceTask, GRACE_HOLD_MS);
                    main.postDelayed(retryScanTask, retryMs);
                }
            });
        }

        @Override public void onWaitingForButton(int secondsLeft) {
            state.linkState = ScooterState.LinkState.PAIRING_WAIT_BUTTON;
            state.statusText = "Press scooter Power button (" + secondsLeft + "s)";
            publishAndNotify();
        }

        @Override public void onNewPairingKey(String keyHex, String serial, String btName) {
            prefs.setPairingKeyHex(keyHex);
            prefs.setDevice(prefs.getMac(), btName, serial);
            ScooterStateBus.log("Saved new pairing key for " + serial);
        }

        @Override public void onRssi(int rssi) {
            state.rssi = rssi;
        }
    };

    private void syncNavHud() {
        main.post(() -> {
            if (navHud == null) return;
            ScooterState snap = state.build();
            boolean hasPerm = Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(this);
            // Only auto-show when scooter is CONNECTED + AWAKE (powered ON) + actively navigating.
            // Transporting the scooter powered OFF in a car trunk will never trigger the HUD.
            boolean autoShow = prefs.isNavHudEnabled()
                    && hasPerm
                    && snap.linkState == ScooterState.LinkState.CONNECTED
                    && snap.hasTelemetry
                    && snap.awake
                    && realNavActive
                    && !hudDismissedForRoute
                    && !ScooterStateBus.isUiVisible();
            boolean want = (hudPreview && hasPerm) || autoShow;
            boolean wasShowing = navHud.isShowing();
            if (want) {
                navHud.show(snap);
            } else {
                navHud.hide();
            }
            if (want != wasShowing) {
                ScooterStateBus.log("Maps HUD " + (want ? "SHOWN" : "HIDDEN")
                        + " (preview=" + hudPreview + " nav=" + realNavActive
                        + " awake=" + snap.awake + " ui=" + ScooterStateBus.isUiVisible() + ")");
                if (client != null && client.isConnected()) {
                    scheduleNextPoll();
                }
            }
        });
    }

    private void publishAndNotify() {
        ScooterState snap = state.build();
        ScooterStateBus.publish(snap);
        syncNavHud();
        try {
            nm.notify(NOTIF_ID, buildNotification(snap));
        } catch (Throwable ignored) {}
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "OpenF3 Status", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Live scooter battery, trip, and lock controls");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        return buildNotification(state.build());
    }

    private Notification buildNotification(ScooterState s) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title;
        String text;
        if (s.linkState == ScooterState.LinkState.CONNECTED && s.hasTelemetry) {
            String lockLabel = s.awake ? "Unlocked" : "Locked";
            int tempC = Math.round(s.bodyTempC10 / 10.0f);
            double realKm = s.realRangeKm(ScooterState.RESERVE_PCT);
            String rangePrefix = s.hasLearnedRange ? "" : "~";
            title = s.batteryPct + "% · " + lockLabel + " · " + tempC + "°C" + (s.charging ? " ⚡" : "");
            if (s.charging && s.chargeFinishMs > 0L) {
                text = String.format(Locale.US, "Charging %s left · finish at %s · %s%.1f km",
                        ScooterState.formatHm(s.timeFullMin),
                        ScooterState.formatClock(s.chargeFinishMs),
                        rangePrefix, realKm);
            } else if (s.currentTripDm >= 1) {
                text = String.format(Locale.US, "Trip %.1f km · Chg %.1f km · %s%.1f km left",
                        s.currentTripDm / 10.0, s.sinceChargeDm / 10.0, rangePrefix, realKm);
            } else {
                text = String.format(Locale.US, "%s%.1f km left · Chg %.1f km · Odo %.1f km",
                        rangePrefix, realKm, s.sinceChargeDm / 10.0, s.odoDm / 10.0);
            }
        } else if (s.linkState == ScooterState.LinkState.PAUSED) {
            String seen = formatLastSeen(s.updatedMs);
            String chgBolt = s.charging ? " ⚡" : "";
            title = s.hasTelemetry
                    ? (s.batteryPct + "% · " + (s.awake ? "Unlocked" : "Locked")
                            + (seen.isEmpty() ? "" : " (" + seen + ")") + chgBolt + " · Paused")
                    : "Paused";
            if (s.hasTelemetry && s.charging && s.chargeFinishMs > 0L) {
                String est = (System.currentTimeMillis() < s.chargeFinishMs ? "Est. finish at " : "Est. done at ")
                        + ScooterState.formatClock(s.chargeFinishMs);
                text = est + " · Auto-connect paused";
            } else {
                text = seen.isEmpty() ? "Auto-connect paused" : ("Last seen " + seen + " · Auto-connect paused");
            }
        } else if (s.linkState == ScooterState.LinkState.PAIRING_WAIT_BUTTON) {
            title = "Pairing";
            text = s.statusText;
        } else {
            String seen = formatLastSeen(s.updatedMs);
            String chgBolt = s.charging ? " ⚡" : "";
            title = s.hasTelemetry
                    ? (s.batteryPct + "% · " + (s.awake ? "Unlocked" : "Locked")
                            + (seen.isEmpty() ? " (last)" : " (" + seen + ")") + chgBolt)
                    : "Waiting";
            if (s.hasTelemetry && s.charging && s.chargeFinishMs > 0L) {
                String est = (System.currentTimeMillis() < s.chargeFinishMs ? "Est. finish at " : "Est. done at ")
                        + ScooterState.formatClock(s.chargeFinishMs);
                text = seen.isEmpty() ? est : (est + " · Last seen " + seen);
            } else {
                text = seen.isEmpty() ? "Watching for scooter" : ("Last seen " + seen + " · Watching for scooter");
            }
        }

        int smallIcon = (s.hasTelemetry && s.awake)
                ? R.drawable.ic_notif_unlocked
                : R.drawable.ic_notif_locked;
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        nb.setSmallIcon(smallIcon)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(contentPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC);

        boolean reqAuth = prefs.isRequireUnlockForActions();
        if (s.linkState == ScooterState.LinkState.CONNECTED) {
            nb.addAction(makeAction(1, "Unlock", ACTION_UNLOCK, reqAuth));
            nb.addAction(makeAction(2, "Lock", ACTION_LOCK, reqAuth));
            nb.addAction(makeAction(3, "Pause 2h", ACTION_PAUSE_2H, false));
        } else if (s.linkState == ScooterState.LinkState.PAUSED) {
            nb.addAction(makeAction(4, "Resume", ACTION_RESUME, false));
        } else {
            nb.addAction(makeAction(5, "Retry", ACTION_CONNECT_NOW, false));
            nb.addAction(makeAction(3, "Pause 2h", ACTION_PAUSE_2H, false));
        }
        return nb.build();
    }

    private static String formatLastSeen(long ts) {
        if (ts <= 0L) return "";
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(ts);
        boolean sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR);
        String fmt = sameDay ? "HH:mm" : "MMM d HH:mm";
        return new SimpleDateFormat(fmt, Locale.getDefault()).format(new Date(ts));
    }

    private Notification.Action makeAction(int code, String label, String action, boolean requireUnlock) {
        Intent i = new Intent(this, ScooterService.class).setAction(action);
        PendingIntent pi = PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action.Builder ab = new Notification.Action.Builder(null, label, pi);
        if (Build.VERSION.SDK_INT >= 31 && requireUnlock) {
            ab.setAuthenticationRequired(true);
        }
        return ab.build();
    }

    public static void sendAction(Context ctx, String action) {
        Intent i = new Intent(ctx, ScooterService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    public static void sendIntAction(Context ctx, String action, int value) {
        Intent i = new Intent(ctx, ScooterService.class).setAction(action).putExtra(EXTRA_VALUE, value);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }
}
