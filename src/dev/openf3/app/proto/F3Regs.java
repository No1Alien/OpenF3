package dev.openf3.app.proto;

/**
 * Live-verified Segway-Ninebot F3 Pro D (VCU 1.6.2 / MCU 1.5.0 / BMS 1.6.8 / BLE 0.4.5)
 * boards, commands, and registers.
 */
public final class F3Regs {
    private F3Regs() {}

    public static final String NORDIC_SVC = "6e400001-b5a3-f393-e0a9-e50e24dcca9e";
    public static final String NORDIC_TX  = "6e400002-b5a3-f393-e0a9-e50e24dcca9e";
    public static final String NORDIC_RX  = "6e400003-b5a3-f393-e0a9-e50e24dcca9e";

    // Board IDs
    public static final int BOARD_BLE  = 0x04;
    public static final int BOARD_BMS1 = 0x07;
    public static final int BOARD_VCU  = 0x16;

    // Commands
    public static final int CMD_READ       = 0x01;
    public static final int CMD_WRITE      = 0x02;
    public static final int CMD_WRITE_NR   = 0x03;
    public static final int CMD_READ_ACK   = 0x04;
    public static final int CMD_WRITE_ACK  = 0x05;
    public static final int CMD_PRE_COMM   = 0x5B;
    public static final int CMD_SET_PWD    = 0x5C;
    public static final int CMD_AUTH       = 0x5D;
    public static final int CMD_ACC        = 0x79;

    // VCU registers
    public static final int VCU_FW_CTRL        = 0x17;
    public static final int VCU_FW_MCU         = 0x18;
    public static final int VCU_FW_BMS         = 0x19;
    public static final int VCU_BOOL           = 0x1C;
    public static final int VCU_FUN_BOOL       = 0x1D;
    public static final int VCU_FUN_BOOL3      = 0x1F;
    public static final int VCU_FUN_BOOL4      = 0x2F;
    public static final int VCU_AUTO_OFF       = 0x49;
    public static final int VCU_BATTERY_PCT    = 0x55;
    public static final int VCU_SPEED          = 0x57;
    public static final int VCU_ERROR          = 0x58;
    public static final int VCU_WARN           = 0x59;
    public static final int VCU_GEAR_MODE      = 0x5A;
    public static final int VCU_TAIL_LIGHT     = 0x5D;
    public static final int VCU_RANGE_KM100    = 0x5F; // verified: 4140 -> 41.40 km
    public static final int VCU_ODO_KM10       = 0x62; // verified: 10675 -> 1067.5 km
    public static final int VCU_RIDE_TIME_S    = 0x66;
    public static final int VCU_SINGLE_MILEAGE = 0x68;
    public static final int VCU_BODY_TEMP_C10  = 0x6B;
    public static final int VCU_KERS           = 0x70;
    public static final int VCU_ALARM_LEVEL    = 0x74;
    public static final int VCU_PLAY_SOUND     = 0x77; // beep (all tested IDs produce same tone on F3 Pro D)

    // BLE registers
    public static final int BLE_FW = 0x01;

    // BMS1 registers
    public static final int BMS_DESIGN_CAP   = 0x13; // 10 mAh units (1020 = 10.20 Ah)
    public static final int BMS_CYCLES       = 0x59;
    public static final int BMS_CHARGE_LIMIT = 0x82; // % (writes via CMD_WRITE, verify by readback)
    public static final int BMS_REMAIN_CAP   = 0x8A; // 10 mAh units (1003 = 10.03 Ah)
    public static final int BMS_VOLT_C100    = 0x8C; // 0.01 V units
    public static final int BMS_CUR_C100     = 0x8D; // signed 0.01 A units
    public static final int BMS_SOC          = 0x8F;
    public static final int BMS_TIME_FULL    = 0x94; // minutes
    public static final int BMS_TEMPS        = 0x96; // 2x uint16 LE deg C
    public static final int BMS_CELL_VOLTS   = 0xA0; // 13x uint16 LE mV

    // Bitmasks verified on F3 Pro D
    public static final int BOOL_AWAKE_BIT     = 1 << 0;  // 0x0805 when openAcc/on
    public static final int BOOL_OFF_BIT       = 1 << 1;  // 0x0806 when closeAcc/off
    public static final int BOOL_CHARGING_BIT  = 1 << 2;
    public static final int BOOL_ACTIVATED_BIT = 1 << 11;

    public static final int FUN_AIRLOCK_BIT    = 1 << 2;  // Auto Key lock / Walk-away Auto-Lock
    public static final int FUN_TCS_BIT        = 1 << 0;
    public static final int FUN3_FRONT_LAMP    = 1 << 11;
    public static final int FUN3_AUTO_LIGHT    = 1 << 0;
    public static final int FUN4_RANGE_DISPLAY = 1 << 4;

    public static final byte[] ACC_OPEN  = new byte[]{0x01, 0x00};
    public static final byte[] ACC_CLOSE = new byte[]{0x02, 0x00};

    public static int u16(byte[] b) {
        return (b[0] & 0xFF) | ((b[1] & 0xFF) << 8);
    }

    public static int s16(byte[] b) {
        int v = u16(b);
        return v >= 0x8000 ? v - 0x10000 : v;
    }

    public static long u32(byte[] b) {
        return (b[0] & 0xFFL)
                | ((b[1] & 0xFFL) << 8)
                | ((b[2] & 0xFFL) << 16)
                | ((b[3] & 0xFFL) << 24);
    }

    public static String fmtVer(int v) {
        return ((v >>> 8) & 0xF) + "." + ((v >>> 4) & 0xF) + "." + (v & 0xF);
    }
}
