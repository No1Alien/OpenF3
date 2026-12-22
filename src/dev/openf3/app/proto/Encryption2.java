package dev.openf3.app.proto;

import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Clean-room implementation of the Segway-Ninebot Encryption2 wire protocol.
 * AES-128-ECB custom CTR + 4-byte truncated CBC-MAC + chained 16-bit counter.
 */
public final class Encryption2 {
    public static final byte[] FW_DATA = hexToBytes("97cfb802844143de56002b3b34780a5d");

    private final byte[] staticInput;
    private byte[] auth = new byte[16];
    private int counter = 0;
    private int lastRx = -1;
    private boolean snMode = false;
    private Cipher ecb;

    public Encryption2(boolean gen2) {
        this.staticInput = gen2 ? FW_DATA.clone() : new byte[16];
    }

    public void setAuth(byte[] authParam) {
        byte[] copy = new byte[16];
        if (authParam != null) {
            System.arraycopy(authParam, 0, copy, 0, Math.min(16, authParam.length));
        }
        this.auth = copy;
    }

    public byte[] getAuth() {
        return auth.clone();
    }

    public void setSnMode(boolean enabled) {
        this.snMode = enabled;
    }

    public boolean isSnMode() {
        return snMode;
    }

    public void setCounter(int value) {
        this.counter = value;
    }

    public int getCounter() {
        return counter;
    }

    public int getLastRx() {
        return lastRx;
    }

    public void setKey(byte[] first, byte[] second) throws Exception {
        byte[] combined = new byte[32];
        if (first != null) {
            System.arraycopy(first, 0, combined, 0, Math.min(16, first.length));
        }
        if (second != null) {
            System.arraycopy(second, 0, combined, 16, Math.min(16, second.length));
        }
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(combined);
        byte[] aesKey = Arrays.copyOf(digest, 16);
        Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"));
        this.ecb = c;
    }

    private byte[] block(byte[] in) throws Exception {
        return ecb.doFinal(in);
    }

    private byte[] buildNonce(int ctr) {
        byte[] n = new byte[13];
        n[0] = (byte) ((ctr >>> 24) & 0xFF);
        n[1] = (byte) ((ctr >>> 16) & 0xFF);
        n[2] = (byte) ((ctr >>> 8) & 0xFF);
        n[3] = (byte) (ctr & 0xFF);
        System.arraycopy(auth, 0, n, 4, 8);
        n[12] = 0;
        return n;
    }

    private static byte[] pad16(byte[] src, int offset, int len) {
        byte[] out = new byte[16];
        int copy = Math.min(16, Math.max(0, len));
        if (copy > 0) {
            System.arraycopy(src, offset, out, 0, copy);
        }
        return out;
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[a.length];
        for (int i = 0; i < a.length; i++) {
            out[i] = (byte) (a[i] ^ b[i]);
        }
        return out;
    }

    private byte[] cbcMac(byte[] plain, byte[] nonce) throws Exception {
        byte[] b0 = new byte[16];
        b0[0] = 0x59;
        System.arraycopy(nonce, 0, b0, 1, 13);
        b0[14] = 0;
        b0[15] = (byte) ((plain.length - 3) & 0xFF);
        byte[] x = block(b0);
        x = block(xor(x, pad16(plain, 0, 3)));
        for (int i = 3; i < plain.length; i += 16) {
            x = block(xor(x, pad16(plain, i, plain.length - i)));
        }
        return Arrays.copyOf(x, 4);
    }

    private byte[] cryptPayload(byte[] payload, byte[] nonce) throws Exception {
        byte[] out = new byte[payload.length];
        int idx = 1;
        for (int off = 0; off < payload.length; off += 16, idx++) {
            byte[] inp;
            if (nonce != null) {
                inp = new byte[16];
                inp[0] = 0x01;
                System.arraycopy(nonce, 0, inp, 1, 13);
                inp[14] = 0;
                inp[15] = (byte) (idx & 0xFF);
            } else {
                inp = staticInput;
            }
            byte[] ks = block(inp);
            int chunk = Math.min(16, payload.length - off);
            for (int i = 0; i < chunk; i++) {
                out[off + i] = (byte) (payload[off + i] ^ ks[i]);
            }
        }
        return out;
    }

    public byte[] encrypt(byte[] plain) throws Exception {
        if (plain.length < 7) {
            throw new IllegalArgumentException("Plain frame too short: " + plain.length);
        }
        byte[] payload = Arrays.copyOfRange(plain, 3, plain.length);
        byte[] out = new byte[plain.length + 6];
        System.arraycopy(plain, 0, out, 0, 3);
        if (!snMode) {
            byte[] enc = cryptPayload(payload, null);
            System.arraycopy(enc, 0, out, 3, enc.length);
            int sum = 0;
            for (byte b : payload) {
                sum += (b & 0xFF);
            }
            int chk = (~sum) & 0xFFFF;
            out[plain.length] = 0;
            out[plain.length + 1] = 0;
            out[plain.length + 2] = (byte) (chk & 0xFF);
            out[plain.length + 3] = (byte) ((chk >>> 8) & 0xFF);
            out[plain.length + 4] = 0;
            out[plain.length + 5] = 0;
            return out;
        }
        if (counter >= 65535) {
            throw new IllegalStateException("Session counter exhausted; reconnect required");
        }
        int ctr = ++counter;
        byte[] nonce = buildNonce(ctr);
        byte[] rawMac = cbcMac(plain, nonce);
        byte[] a0 = new byte[16];
        a0[0] = 0x01;
        System.arraycopy(nonce, 0, a0, 1, 13);
        byte[] tagKs = block(a0);
        byte[] enc = cryptPayload(payload, nonce);
        System.arraycopy(enc, 0, out, 3, enc.length);
        for (int i = 0; i < 4; i++) {
            out[plain.length + i] = (byte) (rawMac[i] ^ tagKs[i]);
        }
        out[plain.length + 4] = (byte) ((ctr >>> 8) & 0xFF);
        out[plain.length + 5] = (byte) (ctr & 0xFF);
        return out;
    }

    public byte[] decrypt(byte[] raw) throws Exception {
        if (raw.length < 13 || raw.length != (raw[2] & 0xFF) + 13
                || raw[0] != 0x5A || (raw[1] != (byte) 0xA5 && raw[1] != (byte) 0xB5)) {
            throw new IllegalArgumentException("Invalid frame header/length");
        }
        int ctr = ((raw[raw.length - 2] & 0xFF) << 8) | (raw[raw.length - 1] & 0xFF);
        byte[] payload = Arrays.copyOfRange(raw, 3, raw.length - 6);
        if (ctr == 0) {
            if (snMode) {
                throw new SecurityException("Unencrypted frame rejected in SN mode");
            }
            byte[] p = cryptPayload(payload, null);
            int sum = 0;
            for (byte b : p) {
                sum += (b & 0xFF);
            }
            int chk = (~sum) & 0xFFFF;
            if (raw[raw.length - 6] != 0 || raw[raw.length - 5] != 0
                    || (raw[raw.length - 4] & 0xFF) != (chk & 0xFF)
                    || (raw[raw.length - 3] & 0xFF) != ((chk >>> 8) & 0xFF)) {
                throw new SecurityException("Non-SN checksum mismatch");
            }
            byte[] out = new byte[3 + p.length];
            System.arraycopy(raw, 0, out, 0, 3);
            System.arraycopy(p, 0, out, 3, p.length);
            return out;
        }
        if (!snMode || ctr <= lastRx) {
            throw new SecurityException("Replay or unexpected counter: " + ctr + " <= " + lastRx);
        }
        byte[] nonce = buildNonce(ctr);
        byte[] p = cryptPayload(payload, nonce);
        byte[] plain = new byte[3 + p.length];
        System.arraycopy(raw, 0, plain, 0, 3);
        System.arraycopy(p, 0, plain, 3, p.length);
        byte[] rawMac = cbcMac(plain, nonce);
        byte[] a0 = new byte[16];
        a0[0] = 0x01;
        System.arraycopy(nonce, 0, a0, 1, 13);
        byte[] tagKs = block(a0);
        int diff = 0;
        for (int i = 0; i < 4; i++) {
            int expected = (rawMac[i] ^ tagKs[i]) & 0xFF;
            diff |= expected ^ (raw[raw.length - 6 + i] & 0xFF);
        }
        if (diff != 0) {
            throw new SecurityException("MAC verification failed for counter " + ctr);
        }
        // Chained counter shared across incoming and outgoing frames.
        lastRx = ctr;
        if (ctr > counter) {
            counter = ctr;
        }
        return plain;
    }

    public static byte[] makeFrame(int board, int cmd, int index, byte[] payload, int sync) {
        int plen = payload == null ? 0 : payload.length;
        if (plen > 255) {
            throw new IllegalArgumentException("Payload too long: " + plen);
        }
        byte[] out = new byte[7 + plen];
        out[0] = 0x5A;
        out[1] = (byte) sync;
        out[2] = (byte) plen;
        out[3] = 0x3E;
        out[4] = (byte) board;
        out[5] = (byte) cmd;
        out[6] = (byte) index;
        if (plen > 0) {
            System.arraycopy(payload, 0, out, 7, plen);
        }
        return out;
    }

    public static byte[] hexToBytes(String hex) {
        String s = hex == null ? "" : hex.trim().replaceAll("\\s+", "");
        if (s.isEmpty() || (s.length() & 1) != 0) {
            throw new IllegalArgumentException("Invalid hex length");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex character");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static String bytesToHex(byte[] data) {
        if (data == null) return "";
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }
}
