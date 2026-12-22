import dev.openf3.app.proto.Encryption2;
import dev.openf3.app.proto.FrameBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Standalone JVM unit tests for Encryption2 and FrameBuffer using cross-reference vectors. */
public final class CryptoTest {
    private static void eq(String label, String got, String exp) {
        if (!got.equals(exp)) {
            throw new AssertionError(label + ": got " + got + " expected " + exp);
        }
    }

    private static void testGen(boolean gen2, String pre, String preEnc,
                                String plain, String enc, String multi, String multiEnc) throws Exception {
        Encryption2 c = new Encryption2(gen2);
        c.setKey("1CGBC2510C0000".getBytes(StandardCharsets.US_ASCII), gen2 ? Encryption2.FW_DATA : null);
        byte[] pe = c.encrypt(Encryption2.hexToBytes(pre));
        eq("preEnc gen2=" + gen2, Encryption2.bytesToHex(pe), preEnc);
        eq("preDec gen2=" + gen2, Encryption2.bytesToHex(c.decrypt(pe)), pre);

        byte[] auth = Encryption2.hexToBytes("00112233445566778899aabbccddeeff");
        byte[] pwd = Encryption2.hexToBytes("ffeeddccbbaa99887766554433221100");
        c.setAuth(auth);
        c.setSnMode(true);
        c.setCounter(1);
        c.setKey(pwd, auth);
        byte[] e1 = c.encrypt(Encryption2.hexToBytes(plain));
        byte[] e2 = c.encrypt(Encryption2.hexToBytes(multi));
        eq("enc gen2=" + gen2, Encryption2.bytesToHex(e1), enc);
        eq("multi gen2=" + gen2, Encryption2.bytesToHex(e2), multiEnc);
        eq("dec1 gen2=" + gen2, Encryption2.bytesToHex(c.decrypt(e1)), plain);
        eq("dec2 gen2=" + gen2, Encryption2.bytesToHex(c.decrypt(e2)), multi);

        boolean replayRejected = false;
        try { c.decrypt(e1); } catch (SecurityException ex) { replayRejected = true; }
        if (!replayRejected) throw new AssertionError("Replay not rejected gen2=" + gen2);

        Encryption2 c2 = new Encryption2(gen2);
        c2.setAuth(auth);
        c2.setSnMode(true);
        c2.setKey(pwd, auth);
        byte[] bad = Encryption2.hexToBytes(enc);
        bad[7] ^= 1;
        boolean tamperRejected = false;
        try { c2.decrypt(bad); } catch (SecurityException ex) { tamperRejected = true; }
        if (!tamperRejected) throw new AssertionError("Tampered MAC not rejected gen2=" + gen2);
        if (c2.getLastRx() != -1) throw new AssertionError("lastRx mutated on failed MAC");
    }

    public static void main(String[] args) throws Exception {
        testGen(true,
                "5aa5003e045b00",
                "5aa500aac9c778000062ff0000",
                "5aa5023e16026e0300",
                "5aa5026a8e1f7a51ce808f068b0002",
                "5aa520043e5b01000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
                "5aa520ede325e06c50e51a624d1169cffb7afe741ab87fa8995b383de7dd336ab4817c1d85231e6dcf88340003");
        testGen(false,
                "5ab5003e045b00",
                "5ab500f7991b58000062ff0000",
                "5ab5023e16026e0300",
                "5ab5026a8e1f7a51ce199b982e0002",
                "5ab520043e5b01000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
                "5ab520ede325e06c50e51a624d1169cffb7afe741ab87fa8995b383de7dd336ab4817c1d85231e001d3ea10003");

        // Chained counter test
        Encryption2 ch = new Encryption2(true);
        byte[] auth = Encryption2.hexToBytes("00112233445566778899aabbccddeeff");
        byte[] pwd = Encryption2.hexToBytes("ffeeddccbbaa99887766554433221100");
        ch.setAuth(auth);
        ch.setSnMode(true);
        ch.setCounter(1);
        ch.setKey(pwd, auth);
        ch.decrypt(Encryption2.hexToBytes("5aa500d1d56f6f0aeaf2dd0007"));
        byte[] out = ch.encrypt(Encryption2.hexToBytes("5aa50e3e045d003143474243323531304330303030"));
        eq("chained", Encryption2.bytesToHex(out),
                "5aa50e4ca299a896d062d911fbf03e05b3bad8734862c67ce50008");

        // FrameBuffer fragmented + coalesced test
        FrameBuffer fb = new FrameBuffer();
        byte[] a = Encryption2.hexToBytes("5aa5026a8e1f7a51ce808f068b0002");
        byte[] b = Encryption2.hexToBytes("5aa500d1d56f6f0aeaf2dd0007");
        if (!fb.push(new byte[]{0, 5, 0x5A}).isEmpty()) throw new AssertionError("expected 0");
        byte[] mid = new byte[7];
        System.arraycopy(a, 1, mid, 0, 7);
        if (!fb.push(mid).isEmpty()) throw new AssertionError("expected 0");
        byte[] tail = new byte[(a.length - 8) + b.length];
        System.arraycopy(a, 8, tail, 0, a.length - 8);
        System.arraycopy(b, 0, tail, a.length - 8, b.length);
        List<byte[]> got = fb.push(tail);
        if (got.size() != 2) throw new AssertionError("expected 2 frames got " + got.size());
        eq("fb[0]", Encryption2.bytesToHex(got.get(0)), Encryption2.bytesToHex(a));
        eq("fb[1]", Encryption2.bytesToHex(got.get(1)), Encryption2.bytesToHex(b));

        System.out.println("CRYPTO TEST OK: Gen2, Gen3, replay, MAC tamper, chained counter, FrameBuffer all passed.");
    }
}
