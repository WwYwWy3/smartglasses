package dev.framebridge.glasses;

import java.nio.ByteBuffer;

// Plane order in Android YUV_420_888 is Y, U, V. JPEG encoder input NV21 is Y, VU.
public final class Yuv {
    private Yuv() {}
    static void copy(ByteBuffer in, int row, int pixel, int w, int h, byte[] out, int at, int step,
                     byte[] scratch) {
        int first = in.position();
        for (int y = 0; y < h; y++) {
            int offset = first + row * y;
            if (pixel == 1 && step == 1) {
                in.position(offset);
                in.get(out, at, w);
                at += w;
            } else {
                // Do one bulk read per row, including only the valid portion of the last row.
                in.position(offset);
                in.get(scratch, 0, (w - 1) * pixel + 1);
                for (int x = 0; x < w; x++, at += step) out[at] = scratch[x * pixel];
            }
        }
    }
}
