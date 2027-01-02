package com.vanvatcorporation.doubleclips;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Frame buffers that currently hold a GPU frame (macOS: a retained CVPixelBuffer; Windows: an AVFrame with a Direct3D 11 texture, see
 * {@link WinVideo}) instead of pixels: the zero-copy decode
 * ({@link LibavFrameSource}) hands such frames around in the same ByteBuffers the rest of the code already passes, and the GPU
 * upload ({@code GlYuv}) asks here first. Each buffer owns the one reference it holds; whoever overwrites or drops the buffer
 * releases it ({@link #replace}). The YuvFrames.Info registered for the buffer still says the clip's size, orientation and matrix.
 */
final class GpuFrames {

    private GpuFrames() {}

    private static final Map<ByteBuffer, Long> HELD = Collections.synchronizedMap(new IdentityHashMap<>());
    private static volatile boolean enabled = true;

    /** The GPU frame {@code buffer} holds, or 0. */
    static long get(ByteBuffer buffer) {
        if (buffer == null) return 0;
        Long p = HELD.get(buffer);
        return p == null ? 0 : p;
    }

    /** {@code buffer} now holds the GPU frame {@code pixelBuffer} (already retained for it; 0 = pixels). What it held before is released. */
    static void replace(ByteBuffer buffer, long pixelBuffer) {
        Long old = pixelBuffer == 0 ? HELD.remove(buffer) : HELD.put(buffer, pixelBuffer);
        if (old != null && old != 0) release(old);
    }

    /** Can this process hand frames to OpenGL without a copy through system memory? */
    static boolean available() {
        return MacVideo.available() || WinVideo.active();
    }

    /** One more reference to a GPU frame; {@link #release} it once. */
    static long retain(long frame) {
        return MacVideo.available() ? MacVideo.retain(frame) : WinVideo.retain(frame);
    }

    static void release(long frame) {
        if (MacVideo.available()) MacVideo.release(frame);
        else WinVideo.release(frame);
    }

    /** False once the GPU refused an IOSurface: the decoders stop handing out GPU frames. */
    static boolean enabled() {
        return enabled;
    }

    static void disable(String why) {
        if (enabled) System.err.println("LOG Zero-copy video turned off: " + why);
        enabled = false;
    }
}
