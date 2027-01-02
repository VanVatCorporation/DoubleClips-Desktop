package com.vanvatcorporation.doubleclips;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avutil.*;
import static org.lwjgl.opengl.GL33.*;

/**
 * Z0 of the zero-copy plan: says what this machine can do and which path every frame really took, so a change to the GPU
 * pipeline is judged by numbers and not by feel. Nothing here changes behaviour.
 * <ul>
 *   <li>{@link #probe}: one report per process (preview worker, export worker) of the GL driver, the zero-copy switches, the
 *       hardware decoders libav can open and the hardware encoders this FFmpeg build has. Call it right after the GL context
 *       is current. Safe on any OS; every lookup is guarded, a failed one is just reported as missing.</li>
 *   <li>{@link #window}: the decoded frames since the last call, split by path - handed to the GPU without a copy (macOS
 *       VideoToolbox / IOSurface, Windows exports with Direct3D 11), downloaded from a hardware decoder (the slow, CPU round trip), or decoded in software. Appended to the periodic timing lines of the preview and the export.</li>
 * </ul>
 */
final class GpuProfile {

    private GpuProfile() {}

    /** Frames that went from the decoder to a GL texture without leaving GPU memory. */
    static final AtomicLong DECODE_ZERO_COPY = new AtomicLong();
    /** Frames decoded by a hardware decoder and then downloaded to system memory for the scaler. */
    static final AtomicLong DECODE_DOWNLOADED = new AtomicLong();
    /** Time spent in those downloads. */
    static final AtomicLong DECODE_DOWNLOAD_NANOS = new AtomicLong();
    /** Frames decoded in software. */
    static final AtomicLong DECODE_SOFTWARE = new AtomicLong();

    private static long lastZero, lastDownloaded, lastDownloadNanos, lastSoftware;

    /** What the frames since the previous call took, for a timing line: "decode: 120 zero-copy, 0 downloaded (0.00 ms each), 0 software". */
    static synchronized String window() {
        long zero = DECODE_ZERO_COPY.get(), down = DECODE_DOWNLOADED.get(), nanos = DECODE_DOWNLOAD_NANOS.get(), soft = DECODE_SOFTWARE.get();
        long dz = zero - lastZero, dd = down - lastDownloaded, dn = nanos - lastDownloadNanos, ds = soft - lastSoftware;
        lastZero = zero;
        lastDownloaded = down;
        lastDownloadNanos = nanos;
        lastSoftware = soft;
        return String.format(Locale.US, "decode: %d zero-copy, %d downloaded (%.2f ms each), %d software",
                dz, dd, dd == 0 ? 0.0 : dn / 1e6 / dd, ds);
    }

    private static boolean probed;

    /** The one-time report. {@code who}: "preview" / "export". Needs the GL context to be current on this thread. */
    static synchronized void probe(String who) {
        if (probed) return;
        probed = true;
        StringBuilder sb = new StringBuilder("GPU probe (" + who + "): ");
        sb.append(System.getProperty("os.name", "?")).append(' ').append(System.getProperty("os.arch", "?"))
                .append(", Java ").append(System.getProperty("java.version", "?"));
        try {
            sb.append("; GL ").append(glGetString(GL_VERSION)).append(" | ").append(glGetString(GL_VENDOR))
                    .append(" | ").append(glGetString(GL_RENDERER));
        } catch (Throwable t) {
            sb.append("; GL unknown (").append(t).append(')');
        }
        try {
            sb.append("; libav ").append(LibavFrameSource.available() ? "yes" : "no");
        } catch (Throwable t) {
            sb.append("; libav no");
        }
        try {
            sb.append("; zero-copy calls ").append(MacVideo.available() ? "macOS" : WinVideo.active() ? "Direct3D 11" : "no")
                    .append(", GPU frames ").append(GpuFrames.enabled() ? "on" : "off");
        } catch (Throwable t) {
            sb.append("; zero-copy calls no");
        }
        sb.append("; switches ZEROCOPY=").append(env("DOUBLECLIPS_ZEROCOPY"))
                .append(" ZEROCOPY_ENCODE=").append(env("DOUBLECLIPS_ZEROCOPY_ENCODE"))
                .append(" LIBAV=").append(env("DOUBLECLIPS_LIBAV"))
                .append(" LIBAV_ENCODE=").append(env("DOUBLECLIPS_LIBAV_ENCODE"));
        try {
            StringBuilder dev = new StringBuilder();
            int type = AV_HWDEVICE_TYPE_NONE;
            while ((type = av_hwdevice_iterate_types(type)) != AV_HWDEVICE_TYPE_NONE) {
                if (dev.length() > 0) dev.append(", ");
                dev.append(av_hwdevice_get_type_name(type).getString());
            }
            sb.append("; hw device types ").append(dev.length() == 0 ? "none" : dev);
        } catch (Throwable t) {
            sb.append("; hw device types unknown");
        }
        try {
            String[] names = {"h264_videotoolbox", "hevc_videotoolbox", "h264_nvenc", "hevc_nvenc", "h264_qsv", "hevc_qsv",
                    "h264_amf", "hevc_amf", "h264_mf", "hevc_mf", "h264_vaapi", "hevc_vaapi", "libx264"};
            StringBuilder enc = new StringBuilder();
            for (String n : names) {
                org.bytedeco.ffmpeg.avcodec.AVCodec c = avcodec_find_encoder_by_name(n);
                if (c != null && !c.isNull()) {
                    if (enc.length() > 0) enc.append(", ");
                    enc.append(n);
                }
            }
            sb.append("; encoders ").append(enc.length() == 0 ? "none" : enc);
        } catch (Throwable t) {
            sb.append("; encoders unknown");
        }
        System.err.println("LOG " + sb);
        System.err.flush();
    }

    private static String env(String name) {
        String v = System.getenv(name);
        return v == null ? "default" : v;
    }
}
