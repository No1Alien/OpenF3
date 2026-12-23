package dev.openf3.app.proto;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Serialized BLE GATT client implementing the F3 Pro D Encryption2 handshake,
 * silent reconnect, telemetry reads, and verified read-after-write controls.
 *
 * All blocking methods must be called from the service's single BLE worker thread.
 */
public final class ScooterBleClient {
    public interface Listener {
        void onLog(String msg);
        void onDisconnected(boolean unexpected);
        void onWaitingForButton(int secondsLeft);
        void onNewPairingKey(String keyHex, String serial, String btName);
        void onRssi(int rssi);
    }

    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final UUID SVC_UUID = UUID.fromString(F3Regs.NORDIC_SVC);
    private static final UUID TX_UUID = UUID.fromString(F3Regs.NORDIC_TX);
    private static final UUID RX_UUID = UUID.fromString(F3Regs.NORDIC_RX);

    private final Context context;
    private final Listener listener;
    private final Object cryptoLock = new Object();
    private final FrameBuffer frameBuffer = new FrameBuffer();
    private final BlockingQueue<byte[]> rxQueue = new LinkedBlockingQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic txChar;
    private volatile boolean useWriteNoResp = true;
    private volatile boolean supportsWriteResp = false;
    private volatile boolean connected = false;
    private volatile boolean authenticated = false;
    private volatile int bleBoard = F3Regs.BOARD_BLE;
    private volatile Encryption2 cipher = new Encryption2(true);
    private volatile CountDownLatch connectLatch;
    private volatile CountDownLatch servicesLatch;
    private volatile CountDownLatch mtuLatch;
    private volatile CountDownLatch notifyLatch;
    private volatile CountDownLatch writeLatch;

    public ScooterBleClient(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected && authenticated && !closed.get();
    }

    public boolean connectAndAuth(BluetoothDevice device, String btName, String storedKeyHex, boolean forcePair) throws Exception {
        closed.set(false);
        authenticated = false;
        frameBuffer.clear();
        rxQueue.clear();
        connectLatch = new CountDownLatch(1);
        servicesLatch = new CountDownLatch(1);
        mtuLatch = new CountDownLatch(1);
        notifyLatch = new CountDownLatch(1);

        listener.onLog("GATT connect " + device.getAddress() + " (" + btName + ")");
        if (Build.VERSION.SDK_INT >= 23) {
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } else {
            gatt = device.connectGatt(context, false, gattCallback);
        }
        if (gatt == null) {
            throw new IllegalStateException("connectGatt returned null");
        }

        if (!connectLatch.await(12, TimeUnit.SECONDS) || !connected) {
            close();
            throw new IllegalStateException("GATT connect timeout");
        }

        // Request large MTU so 29-byte SET_PWD fits in one packet
        try {
            gatt.requestMtu(251);
            mtuLatch.await(3, TimeUnit.SECONDS);
        } catch (Throwable ignored) {}

        if (!gatt.discoverServices() || !servicesLatch.await(10, TimeUnit.SECONDS)) {
            close();
            throw new IllegalStateException("Service discovery failed");
        }

        BluetoothGattService svc = gatt.getService(SVC_UUID);
        if (svc == null) {
            close();
            throw new IllegalStateException("Nordic UART service not found");
        }
        txChar = svc.getCharacteristic(TX_UUID);
        BluetoothGattCharacteristic rxChar = svc.getCharacteristic(RX_UUID);
        if (txChar == null || rxChar == null) {
            close();
            throw new IllegalStateException("Nordic UART characteristics missing");
        }
        int props = txChar.getProperties();
        useWriteNoResp = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
        supportsWriteResp = (props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0;

        if (!gatt.setCharacteristicNotification(rxChar, true)) {
            close();
            throw new IllegalStateException("setCharacteristicNotification failed");
        }
        BluetoothGattDescriptor cccd = rxChar.getDescriptor(CCCD);
        if (cccd != null) {
            writeDescriptorCompat(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            notifyLatch.await(4, TimeUnit.SECONDS);
        }

        // Phase 1: PRE_COMM
        synchronized (cryptoLock) {
            frameBuffer.clear();
            cipher = new Encryption2(true);
            cipher.setKey(btName.getBytes(StandardCharsets.US_ASCII), Encryption2.FW_DATA);
        }
        rxQueue.clear();
        Frame pre = request(F3Regs.BOARD_BLE, F3Regs.CMD_PRE_COMM, 0, new byte[0],
                F3Regs.CMD_PRE_COMM, -1, -1, 3000, 0);
        if (pre == null || pre.payload.length < 30) {
            close();
            throw new IllegalStateException("PRE_COMM failed");
        }
        bleBoard = pre.src != 0 ? pre.src : F3Regs.BOARD_BLE;
        int pairFlag = pre.index;
        byte[] authParam = new byte[16];
        System.arraycopy(pre.payload, 0, authParam, 0, 16);
        byte[] serialBytes = new byte[14];
        System.arraycopy(pre.payload, 16, serialBytes, 0, 14);
        String serial = new String(serialBytes, StandardCharsets.US_ASCII).replace("\0", "").trim();
        listener.onLog("PRE_COMM OK ble=0x" + Integer.toHexString(bleBoard) + " pairFlag=" + pairFlag + " sn=" + serial);

        synchronized (cryptoLock) {
            cipher.setAuth(authParam);
            cipher.setSnMode(true);
            cipher.setCounter(1);
        }

        // Try silent AUTH if we have a stored key and the scooter has one stored
        if (!forcePair && pairFlag != 0 && storedKeyHex != null && storedKeyHex.trim().length() == 32) {
            byte[] key = Encryption2.hexToBytes(storedKeyHex);
            synchronized (cryptoLock) {
                cipher.setKey(key, authParam);
            }
            listener.onLog("Trying silent AUTH...");
            Frame auth = request(bleBoard, F3Regs.CMD_AUTH, 0, serialBytes,
                    F3Regs.CMD_AUTH, -1, 1, 7000, 500);
            if (auth != null) {
                authenticated = true;
                requestBalancedPriority();
                listener.onLog("Silent AUTH OK");
                return true;
            }
            listener.onLog("Silent AUTH failed (stored key rejected)");
            close();
            throw new AuthRejectedException("Stored BLE key rejected; pair again with Power button");
        }

        if (!forcePair && (storedKeyHex == null || storedKeyHex.trim().length() != 32)) {
            close();
            throw new AuthRejectedException("No pairing key configured");
        }

        // Phase 2: SET_PWD (physical Power button press)
        byte[] newKey = new byte[16];
        new SecureRandom().nextBytes(newKey);
        synchronized (cryptoLock) {
            cipher.setKey(btName.getBytes(StandardCharsets.US_ASCII), authParam);
        }
        listener.onLog("SET_PWD started — press scooter Power button briefly");
        long timeoutMs = 60_000L;
        long deadline = System.currentTimeMillis() + timeoutMs;
        Frame setPwd = null;
        rxQueue.clear();
        while (!closed.get() && connected && System.currentTimeMillis() < deadline) {
            int left = (int) Math.max(0, (deadline - System.currentTimeMillis() + 999) / 1000);
            listener.onWaitingForButton(left);
            sendRaw(bleBoard, F3Regs.CMD_SET_PWD, 0, newKey);
            long stepEnd = System.currentTimeMillis() + 800L;
            while (!closed.get() && connected && System.currentTimeMillis() < stepEnd) {
                byte[] plain = rxQueue.poll(100, TimeUnit.MILLISECONDS);
                if (plain == null) continue;
                Frame f = Frame.parse(plain);
                if (f.cmd == F3Regs.CMD_SET_PWD) {
                    listener.onLog("SET_PWD rx src=0x" + Integer.toHexString(f.src) + " idx=" + f.index + " len=" + f.payload.length);
                }
                if (f.src == bleBoard && f.dst == 0x3E && f.cmd == F3Regs.CMD_SET_PWD && f.index == 1) {
                    setPwd = f;
                    break;
                }
            }
            if (setPwd != null) break;
        }
        if (setPwd == null) {
            close();
            throw new IllegalStateException("Pairing timed out waiting for Power button");
        }

        // Phase 3: AUTH with new key
        synchronized (cryptoLock) {
            cipher.setKey(newKey, authParam);
        }
        Frame auth = request(bleBoard, F3Regs.CMD_AUTH, 0, serialBytes,
                F3Regs.CMD_AUTH, -1, 1, 8000, 500);
        if (auth == null) {
            close();
            throw new IllegalStateException("AUTH failed after SET_PWD");
        }
        authenticated = true;
        requestBalancedPriority();
        listener.onNewPairingKey(Encryption2.bytesToHex(newKey), serial, btName);
        listener.onLog("Paired & authenticated OK");
        return true;
    }

    private void requestBalancedPriority() {
        BluetoothGatt g = gatt;
        if (g != null && connected) {
            try {
                boolean ok = g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED);
                Log.i("OpenF3", "requestConnectionPriority(BALANCED)=" + ok);
            } catch (Throwable ignored) {}
        }
    }

    public void readRssi() {
        BluetoothGatt g = gatt;
        if (g != null && connected) {
            try {
                g.readRemoteRssi();
            } catch (Throwable ignored) {}
        }
    }

    public byte[] readBytes(int board, int reg, int len) {
        if (!isConnected()) return null;
        Frame f = request(board, F3Regs.CMD_READ, reg, new byte[]{(byte) len},
                F3Regs.CMD_READ_ACK, reg, -1, 1200, 0);
        return f == null ? null : f.payload;
    }

    public Integer readU16(int board, int reg) {
        byte[] b = readBytes(board, reg, 2);
        return (b != null && b.length == 2) ? F3Regs.u16(b) : null;
    }

    public Long readU32(int board, int reg) {
        byte[] b = readBytes(board, reg, 4);
        return (b != null && b.length == 4) ? F3Regs.u32(b) : null;
    }

    public boolean writeNrU16(int board, int reg, int value) {
        if (!isConnected()) return false;
        return sendRaw(board, F3Regs.CMD_WRITE_NR, reg,
                new byte[]{(byte) (value & 0xFF), (byte) ((value >>> 8) & 0xFF)});
    }

    public boolean writeCmdU16(int board, int reg, int value) {
        if (!isConnected()) return false;
        // BMS charge limit accepts CMD_WRITE without always returning CMD_WRITE_ACK.
        return sendRaw(board, F3Regs.CMD_WRITE, reg,
                new byte[]{(byte) (value & 0xFF), (byte) ((value >>> 8) & 0xFF)});
    }

    /** Triggers the F3 Pro D buzzer beep via VCU register 0x77 (no persistent state). */
    public boolean playSound(int id) {
        return writeNrU16(F3Regs.BOARD_VCU, F3Regs.VCU_PLAY_SOUND, id & 0xFF);
    }

    public boolean setAwake(boolean open) {
        if (!isConnected()) return false;
        byte[] payload = open ? F3Regs.ACC_OPEN : F3Regs.ACC_CLOSE;
        // Let any just-finished BLE->VCU UART read settle before sending ACC command.
        sleepQuiet(100);
        // openAcc (01 00) and closeAcc (02 00) are idempotent: retry up to 3 times
        // with ATT write-with-response if the VCU drops or delays the first command.
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (!isConnected()) return false;
            boolean sent = sendRaw(F3Regs.BOARD_VCU, F3Regs.CMD_ACC, 0, payload, supportsWriteResp);
            listener.onLog("ACC " + (open ? "OPEN" : "CLOSE") + " attempt " + attempt + (sent ? " sent" : " TX-fail"));
            long waitMs = (attempt == 1) ? 1500L : 2000L;
            long deadline = System.currentTimeMillis() + waitMs;
            while (isConnected() && System.currentTimeMillis() < deadline) {
                sleepQuiet(300);
                Integer boolVal = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_BOOL);
                if (boolVal != null) {
                    boolean nowAwake = (boolVal & F3Regs.BOOL_AWAKE_BIT) != 0;
                    if (nowAwake == open) {
                        listener.onLog("ACC verified rBool=0x" + Integer.toHexString(boolVal) + " (attempt " + attempt + ")");
                        return true;
                    }
                }
            }
        }
        Integer finalBool = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_BOOL);
        listener.onLog("ACC failed final rBool=" + (finalBool == null ? "TIMEOUT" : ("0x" + Integer.toHexString(finalBool))));
        return false;
    }

    public boolean setFrontLamp(boolean on) {
        Integer orig = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL3);
        if (orig == null) return false;
        int want = on ? (orig | F3Regs.FUN3_FRONT_LAMP) : (orig & ~F3Regs.FUN3_FRONT_LAMP);
        writeNrU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL3, want);
        sleepQuiet(250);
        Integer after = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL3);
        return after != null && ((after & F3Regs.FUN3_FRONT_LAMP) != 0) == on;
    }

    public boolean setRangeDisplay(boolean on) {
        Integer orig = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL4);
        if (orig == null) return false;
        int want = on ? (orig | F3Regs.FUN4_RANGE_DISPLAY) : (orig & ~F3Regs.FUN4_RANGE_DISPLAY);
        writeNrU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL4, want);
        sleepQuiet(250);
        Integer after = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL4);
        return after != null && ((after & F3Regs.FUN4_RANGE_DISPLAY) != 0) == on;
    }

    // --- Live-verified TFT SimpleNavi (board 0x23, cmd 0x71) ---

    public boolean startNav() {
        if (!isConnected()) return false;
        Frame r = request(F3Nav.BOARD_TFT, F3Nav.CMD_NAVI, F3Nav.IDX_START,
                F3Nav.PAYLOAD_START, F3Nav.CMD_NAVI, F3Nav.IDX_START, -1, 3000, 0);
        listener.onLog("TFT NAV START " + (r != null ? "ACK" : "TIMEOUT"));
        return r != null;
    }

    public boolean stopNav() {
        if (!isConnected()) return false;
        Frame r = request(F3Nav.BOARD_TFT, F3Nav.CMD_NAVI, F3Nav.IDX_START,
                F3Nav.PAYLOAD_STOP, F3Nav.CMD_NAVI, F3Nav.IDX_START, -1, 2500, 0);
        listener.onLog("TFT NAV STOP " + (r != null ? "ACK" : "TIMEOUT"));
        return r != null;
    }

    public boolean sendNavTotalDistance(int meters) {
        return isConnected() && sendRaw(F3Nav.BOARD_TFT, F3Nav.CMD_NAVI, F3Nav.IDX_TOTAL_M,
                F3Nav.encodeDistance(meters), false);
    }

    public boolean sendNavRoad(boolean next, String road) {
        return isConnected() && sendRaw(F3Nav.BOARD_TFT, F3Nav.CMD_NAVI,
                next ? F3Nav.IDX_ROAD_NEXT : F3Nav.IDX_ROAD_CUR,
                F3Nav.encodeRoad(road), false);
    }

    public boolean sendNavInfo(int remainingM, int remainingS, int iconId, int stepM, int gpsLevel) {
        return isConnected() && sendRaw(F3Nav.BOARD_TFT, F3Nav.CMD_NAVI, F3Nav.IDX_INFO,
                F3Nav.encodeInfo(remainingM, remainingS, iconId, stepM, gpsLevel), false);
    }

    public boolean setAndVerifyU16(int board, int reg, int value, boolean cmdWrite) {
        boolean sent = cmdWrite ? writeCmdU16(board, reg, value) : writeNrU16(board, reg, value);
        if (!sent) return false;
        sleepQuiet(280);
        Integer after = readU16(board, reg);
        return after != null && after == value;
    }

    public ScooterState.Builder pollFast(ScooterState.Builder b) {
        Integer soc = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_BATTERY_PCT);
        if (soc == null) return null;
        b.hasTelemetry = true;
        b.batteryPct = soc;
        b.updatedMs = System.currentTimeMillis();

        Integer boolVal = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_BOOL);
        if (boolVal != null) {
            b.charging = (boolVal & F3Regs.BOOL_CHARGING_BIT) != 0;
            b.awake = (boolVal & F3Regs.BOOL_AWAKE_BIT) != 0;
        }
        Integer speed = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_SPEED);
        if (speed != null) b.speedRaw = speed;
        Integer range = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_RANGE_KM100);
        if (range != null) b.rangeKm100 = range;
        Long odo = readU32(F3Regs.BOARD_VCU, F3Regs.VCU_ODO_KM10);
        if (odo != null) b.odoDm = odo;
        Integer fun = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL);
        if (fun != null) {
            b.airLockEnabled = (fun & F3Regs.FUN_AIRLOCK_BIT) != 0;
            b.tcsOn = (fun & F3Regs.FUN_TCS_BIT) != 0;
        }
        Integer fun3 = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL3);
        if (fun3 != null) {
            b.frontLampOn = (fun3 & F3Regs.FUN3_FRONT_LAMP) != 0;
            b.autoLightOn = (fun3 & F3Regs.FUN3_AUTO_LIGHT) != 0;
        }
        Integer volt = readU16(F3Regs.BOARD_BMS1, F3Regs.BMS_VOLT_C100);
        if (volt != null) b.voltC100 = volt;
        byte[] cur = readBytes(F3Regs.BOARD_BMS1, F3Regs.BMS_CUR_C100, 2);
        // Live-verified on F3 Pro D: bms1:0x8D is negative on discharge and positive on charge/regen.
        // Normalize here to + = output/discharge, - = charge/regen across the entire app.
        if (cur != null && cur.length == 2) b.curC100 = -F3Regs.s16(cur);
        if (b.charging) {
            Integer tf = readU16(F3Regs.BOARD_BMS1, F3Regs.BMS_TIME_FULL);
            if (tf != null) {
                b.timeFullMin = tf;
                b.chargeFinishMs = tf > 0 ? (System.currentTimeMillis() + tf * 60_000L) : 0L;
            }
        } else {
            b.timeFullMin = 0;
            b.chargeFinishMs = 0L;
        }
        return b;
    }

    public void pollDetails(ScooterState.Builder b, boolean includeVersions) {
        if (!isConnected()) return;
        byte[] bodyTemp = readBytes(F3Regs.BOARD_VCU, F3Regs.VCU_BODY_TEMP_C10, 2);
        if (bodyTemp != null && bodyTemp.length == 2) b.bodyTempC10 = F3Regs.s16(bodyTemp);
        Integer gear = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_GEAR_MODE);
        if (gear != null) b.gearMode = gear;
        Integer kers = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_KERS);
        if (kers != null) b.kersMode = kers;
        Integer tail = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_TAIL_LIGHT);
        if (tail != null) b.tailLightMode = tail;
        Integer autoOff = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_AUTO_OFF);
        if (autoOff != null) b.autoOffMin = autoOff;
        Integer alarm = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_ALARM_LEVEL);
        if (alarm != null) b.alarmLevel = alarm;
        Integer fun4 = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FUN_BOOL4);
        if (fun4 != null) b.rangeDisplayOn = (fun4 & F3Regs.FUN4_RANGE_DISPLAY) != 0;
        Integer err = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_ERROR);
        if (err != null) b.errorCode = err;
        Integer warn = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_WARN);
        if (warn != null) b.warnCode = warn;

        Integer chgLim = readU16(F3Regs.BOARD_BMS1, F3Regs.BMS_CHARGE_LIMIT);
        if (chgLim != null) b.chargeLimitPct = chgLim;
        Integer cyc = readU16(F3Regs.BOARD_BMS1, F3Regs.BMS_CYCLES);
        if (cyc != null) b.cycles = cyc;
        Integer dcap = readU16(F3Regs.BOARD_BMS1, F3Regs.BMS_DESIGN_CAP);
        if (dcap != null) b.designCap10mAh = dcap;
        Integer rcap = readU16(F3Regs.BOARD_BMS1, F3Regs.BMS_REMAIN_CAP);
        if (rcap != null) b.remainCap10mAh = rcap;
        byte[] temps = readBytes(F3Regs.BOARD_BMS1, F3Regs.BMS_TEMPS, 4);
        if (temps != null && temps.length >= 4) {
            b.bmsTemp1C = (temps[0] & 0xFF) | ((temps[1] & 0xFF) << 8);
            b.bmsTemp2C = (temps[2] & 0xFF) | ((temps[3] & 0xFF) << 8);
        }
        byte[] cells = readBytes(F3Regs.BOARD_BMS1, F3Regs.BMS_CELL_VOLTS, 26);
        if (cells != null && cells.length >= 2) {
            int n = cells.length / 2;
            int[] arr = new int[n];
            for (int i = 0; i < n; i++) {
                arr[i] = (cells[i * 2] & 0xFF) | ((cells[i * 2 + 1] & 0xFF) << 8);
            }
            b.cellMv = arr;
        }
        if (includeVersions) {
            Integer v = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FW_CTRL);
            if (v != null) b.fwVcu = F3Regs.fmtVer(v);
            Integer m = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FW_MCU);
            if (m != null) b.fwMcu = F3Regs.fmtVer(m);
            Integer bm = readU16(F3Regs.BOARD_VCU, F3Regs.VCU_FW_BMS);
            if (bm != null) b.fwBms = F3Regs.fmtVer(bm);
            Integer bl = readU16(bleBoard, F3Regs.BLE_FW);
            if (bl != null) b.fwBle = F3Regs.fmtVer(bl);
        }
    }

    public void close() {
        if (closed.getAndSet(true)) return;
        connected = false;
        authenticated = false;
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try { g.disconnect(); } catch (Throwable ignored) {}
            try { g.close(); } catch (Throwable ignored) {}
        }
        if (connectLatch != null) connectLatch.countDown();
        if (servicesLatch != null) servicesLatch.countDown();
        if (mtuLatch != null) mtuLatch.countDown();
        if (notifyLatch != null) notifyLatch.countDown();
        if (writeLatch != null) writeLatch.countDown();
    }

    private Frame request(int board, int cmd, int index, byte[] payload,
                          int expectCmd, int matchIndex, int acceptIndex,
                          long timeoutMs, long repeatMs) {
        rxQueue.clear();
        long deadline = System.currentTimeMillis() + timeoutMs;
        long nextTx = 0;
        while (!closed.get() && connected && System.currentTimeMillis() < deadline) {
            long now = System.currentTimeMillis();
            if (now >= nextTx) {
                if (!sendRaw(board, cmd, index, payload)) {
                    return null;
                }
                nextTx = repeatMs > 0 ? now + repeatMs : deadline + 1000;
            }
            long wait = Math.min(80, Math.max(10, deadline - System.currentTimeMillis()));
            try {
                byte[] plain = rxQueue.poll(wait, TimeUnit.MILLISECONDS);
                while (plain != null) {
                    Frame f = Frame.parse(plain);
                    boolean srcOk = f.src == board || (expectCmd == F3Regs.CMD_PRE_COMM && (f.src == 4 || f.src == 0x21));
                    if (srcOk && f.dst == 0x3E && f.cmd == expectCmd) {
                        if (matchIndex >= 0 && f.index != matchIndex) {
                            // keep waiting
                        } else if (acceptIndex >= 0 && f.index != acceptIndex) {
                            // keep waiting
                        } else {
                            return f;
                        }
                    }
                    plain = rxQueue.poll();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private boolean sendRaw(int board, int cmd, int index, byte[] payload) {
        return sendRaw(board, cmd, index, payload, !useWriteNoResp);
    }

    private boolean sendRaw(int board, int cmd, int index, byte[] payload, boolean forceWriteResp) {
        BluetoothGatt g = gatt;
        BluetoothGattCharacteristic ch = txChar;
        if (g == null || ch == null || !connected || closed.get()) return false;
        byte[] wire;
        synchronized (cryptoLock) {
            try {
                wire = cipher.encrypt(Encryption2.makeFrame(board, cmd, index, payload, 0xA5));
            } catch (Exception e) {
                listener.onLog("Encrypt error: " + e.getMessage());
                return false;
            }
        }
        int writeType = forceWriteResp
                ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        writeLatch = new CountDownLatch(1);
        boolean ok;
        if (Build.VERSION.SDK_INT >= 33) {
            int status = g.writeCharacteristic(ch, wire, writeType);
            ok = (status == android.bluetooth.BluetoothStatusCodes.SUCCESS);
        } else {
            ch.setWriteType(writeType);
            ch.setValue(wire);
            ok = g.writeCharacteristic(ch);
        }
        if (ok) {
            try {
                writeLatch.await(800, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return ok;
    }

    @SuppressWarnings("deprecation")
    private void writeDescriptorCompat(BluetoothGattDescriptor d, byte[] value) {
        BluetoothGatt g = gatt;
        if (g == null) return;
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, value);
        } else {
            d.setValue(value);
            g.writeDescriptor(d);
        }
    }

    private void handleRxBytes(byte[] chunk) {
        List<byte[]> frames = frameBuffer.push(chunk);
        for (byte[] raw : frames) {
            try {
                byte[] plain;
                synchronized (cryptoLock) {
                    plain = cipher.decrypt(raw);
                }
                rxQueue.offer(plain);
            } catch (Exception e) {
                listener.onLog("RX drop: " + e.getMessage());
            }
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            Log.i("OpenF3", "onConnectionStateChange status=" + status + " newState=" + newState);
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true;
                if (connectLatch != null) connectLatch.countDown();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                boolean wasUnexpected = connected && !closed.get();
                connected = false;
                authenticated = false;
                if (wasUnexpected || status != BluetoothGatt.GATT_SUCCESS) {
                    String msg = "GATT disconnected (status=" + status + ")";
                    Log.i("OpenF3", msg);
                    listener.onLog(msg);
                }
                if (connectLatch != null) connectLatch.countDown();
                if (servicesLatch != null) servicesLatch.countDown();
                if (writeLatch != null) writeLatch.countDown();
                if (wasUnexpected) {
                    listener.onDisconnected(true);
                }
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            listener.onLog("MTU=" + mtu + " status=" + status);
            if (mtuLatch != null) mtuLatch.countDown();
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (servicesLatch != null) servicesLatch.countDown();
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (notifyLatch != null) notifyLatch.countDown();
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (writeLatch != null) writeLatch.countDown();
        }

        @Override
        public void onReadRemoteRssi(BluetoothGatt g, int rssi, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                listener.onRssi(rssi);
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            handleRxBytes(value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < 33) {
                byte[] v = c.getValue();
                if (v != null) handleRxBytes(v);
            }
        }
    };

    private static final class Frame {
        final int src, dst, cmd, index;
        final byte[] payload;

        Frame(int src, int dst, int cmd, int index, byte[] payload) {
            this.src = src;
            this.dst = dst;
            this.cmd = cmd;
            this.index = index;
            this.payload = payload;
        }

        static Frame parse(byte[] plain) {
            byte[] pay = new byte[Math.max(0, plain.length - 7)];
            if (pay.length > 0) {
                System.arraycopy(plain, 7, pay, 0, pay.length);
            }
            return new Frame(plain[3] & 0xFF, plain[4] & 0xFF, plain[5] & 0xFF, plain[6] & 0xFF, pay);
        }
    }

    public static final class AuthRejectedException extends Exception {
        public AuthRejectedException(String msg) { super(msg); }
    }
}
