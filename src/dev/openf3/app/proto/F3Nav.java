package dev.openf3.app.proto;

import java.nio.charset.StandardCharsets;

/**
 * Live-verified Segway F3 Pro D TFT turn-by-turn navigation encoder (board 0x23, cmd 0x71).
 */
public final class F3Nav {
    private F3Nav() {}

    public static final int BOARD_TFT     = 0x23;
    public static final int CMD_NAVI      = 0x71;
    public static final int IDX_START     = 0x00;
    public static final int IDX_TOTAL_M   = 0x01;
    public static final int IDX_INFO      = 0x03;
    public static final int IDX_ROAD_CUR  = 0x10;
    public static final int IDX_ROAD_NEXT = 0x24;

    public static final int ARROW_LEFT         = 2;
    public static final int ARROW_RIGHT        = 3;
    public static final int ARROW_SLIGHT_LEFT  = 4;
    public static final int ARROW_SLIGHT_RIGHT = 5;
    public static final int ARROW_SHARP_LEFT   = 6;
    public static final int ARROW_SHARP_RIGHT  = 7;
    public static final int ARROW_UTURN               = 8;
    public static final int ARROW_STRAIGHT            = 9;
    public static final int ARROW_STRAIGHT_DASHED     = 10; // verified on F3 Pro D
    public static final int ARROW_ROUNDABOUT          = 11; // RHD roundabout
    public static final int ARROW_ROUNDABOUT_STRAIGHT = 12; // RHD roundabout, straight exit
    public static final int ARROW_ARRIVE              = 15;
    public static final int ARROW_TUNNEL              = 16; // verified on F3 Pro D
    public static final int ARROW_ROUNDABOUT_LHD      = 17; // LHD (UK) roundabout
    public static final int ARROW_ROUNDABOUT_LHD_STR  = 18; // LHD (UK) roundabout, straight exit
    public static final int ARROW_UTURN_RHD           = 19; // right-hand (UK) U-turn

    public static final byte[] PAYLOAD_START = new byte[]{0x01};
    public static final byte[] PAYLOAD_STOP  = new byte[]{0x00};

    public static byte[] encodeDistance(int meters) {
        int m = Math.max(0, meters);
        return new byte[]{
                (byte) (m & 0xFF),
                (byte) ((m >>> 8) & 0xFF),
                (byte) ((m >>> 16) & 0xFF),
                (byte) ((m >>> 24) & 0xFF)
        };
    }

    public static byte[] encodeInfo(int remainingM, int remainingS, int iconId, int stepM, int gpsLevel) {
        int rem = Math.max(0, remainingM);
        int sec = Math.max(0, remainingS);
        int ico = Math.max(0, Math.min(65535, iconId));
        int stp = Math.max(0, stepM);
        int gps = Math.max(0, Math.min(65535, gpsLevel));
        byte[] b = new byte[18];
        putU32(b, 0, rem);
        putU32(b, 4, sec);
        putU16(b, 8, ico);
        putU32(b, 10, stp);
        putU16(b, 14, 0); // traffic lights
        putU16(b, 16, gps);
        return b;
    }

    /** Null-terminated UTF-8 road string bounded cleanly on codepoint boundaries (<= 39 bytes + NUL). */
    public static byte[] encodeRoad(String text) {
        if (text == null) return new byte[]{0};
        String clean = text.replace("\0", "").trim();
        byte[] buf = new byte[40];
        int len = 0;
        for (int i = 0; i < clean.length(); ) {
            int cp = clean.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            byte[] cb = ch.getBytes(StandardCharsets.UTF_8);
            if (len + cb.length > 39) break;
            System.arraycopy(cb, 0, buf, len, cb.length);
            len += cb.length;
            i += Character.charCount(cp);
        }
        byte[] out = new byte[len + 1];
        System.arraycopy(buf, 0, out, 0, len);
        out[len] = 0;
        return out;
    }

    private static void putU32(byte[] b, int off, int v) {
        b[off]     = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off]     = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }
}
