package dev.openf3.app.proto;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reassembles complete 0x5A 0xA5/0xB5 frames from fragmented or coalesced BLE notifications.
 */
public final class FrameBuffer {
    private byte[] buffer = new byte[0];

    public synchronized void clear() {
        buffer = new byte[0];
    }

    public synchronized List<byte[]> push(byte[] chunk) {
        List<byte[]> frames = new ArrayList<>();
        if (chunk == null || chunk.length == 0) {
            return frames;
        }
        byte[] merged = new byte[buffer.length + chunk.length];
        System.arraycopy(buffer, 0, merged, 0, buffer.length);
        System.arraycopy(chunk, 0, merged, buffer.length, chunk.length);
        buffer = merged;

        while (buffer.length > 0) {
            int pos = -1;
            for (int i = 0; i < buffer.length - 1; i++) {
                if (buffer[i] == 0x5A && (buffer[i + 1] == (byte) 0xA5 || buffer[i + 1] == (byte) 0xB5)) {
                    pos = i;
                    break;
                }
            }
            if (pos < 0) {
                buffer = (buffer[buffer.length - 1] == 0x5A) ? new byte[]{0x5A} : new byte[0];
                break;
            }
            if (pos > 0) {
                buffer = Arrays.copyOfRange(buffer, pos, buffer.length);
            }
            if (buffer.length < 3) {
                break;
            }
            int total = (buffer[2] & 0xFF) + 13;
            if (buffer.length < total) {
                break;
            }
            frames.add(Arrays.copyOf(buffer, total));
            buffer = Arrays.copyOfRange(buffer, total, buffer.length);
        }
        return frames;
    }
}
