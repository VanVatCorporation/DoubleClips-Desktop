package com.vanvatcorporation.doubleclips;

import org.bytedeco.ffmpeg.avcodec.AVCodec;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVCodecParameters;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avformat.AVStream;
import org.bytedeco.ffmpeg.avutil.AVBufferRef;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.ffmpeg.avutil.AVHWFramesContext;
import org.bytedeco.ffmpeg.swscale.SwsContext;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.DoublePointer;
import org.bytedeco.javacpp.IntPointer;
import org.bytedeco.javacpp.PointerPointer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Locale;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;
import static org.bytedeco.ffmpeg.global.avutil.*;
import static org.bytedeco.ffmpeg.global.swscale.*;

/**
 * One clip's decode, INSIDE the worker process (FFmpeg's libraries through JavaCPP) instead of an ffmpeg process piping raw frames:
 * no process to start for every open / seek, and no pipe for every frame. {@link OpenGLFrameIO.ClipFrameSource} uses it when the
 * libraries are there and falls back to the ffmpeg process otherwise.
 * <p>
 * It hands out the SAME frame grid the ffmpeg command made ({@code fps=<source fps>:round=down} after half a millisecond added to
 * every timestamp): grid slot k holds the latest decoded frame whose time is at or before k / fps, so a gap in a variable-frame-rate
 * file repeats the frame before it. One difference, on purpose: after a seek, ffmpeg's fps filter started its grid at the first frame
 * it got, which put every later frame of a variable-frame-rate file early by the length of any gap just after the seek point. Here
 * the grid is always the file's own timeline.
 * <p>
 * Frames come out at the clip's size, as yuv420p (limited range, the source's matrix) or RGBA, exactly the layouts the pipe gave.
 * <p>
 * A file with a rotation tag (portrait phone videos) is decoded as stored: for yuv420p the frames say so ({@link #yuvInfo}) and the
 * GPU turns them upright for free while converting them; RGBA frames are turned here on the CPU (rare: 4:2:0 is what phones record).
 * <p>
 * Decoding runs on a thread of its own, a few frames ahead of the renderer (the ffmpeg process used to do that for free).
 * <p>
 * Zero copy (macOS): a VideoToolbox frame is a CVPixelBuffer in GPU memory. Instead of downloading and scaling it, the buffer is
 * retained and handed over as it is (see {@link GpuFrames}); the GPU reads it through its IOSurface and scales, converts and turns
 * it upright in one pass ({@code GlYuv}). Windows exports do the same with Direct3D 11 frames ({@link WinVideo}). Not for clips whose frames are read on the CPU too (optical flow / motion blur look for
 * scene cuts in the pixels: {@link #setCpuOnly}).
 */
final class LibavFrameSource {

    private static volatile Boolean available;

    /** Are FFmpeg's libraries usable in this process? (Set DOUBLECLIPS_LIBAV=0 to always use the ffmpeg process.) */
    static boolean available() {
        Boolean known = available;
        if (known != null) return known;
        synchronized (LibavFrameSource.class) {
            if (available != null) return available;
            boolean ok = false;
            if (!"0".equals(System.getenv("DOUBLECLIPS_LIBAV"))) {
                try {
                    int version = avcodec_version();
                    ok = version > 0;
                    System.err.println("LOG Decoding in-process with libavcodec " + (version >> 16) + "." + ((version >> 8) & 0xFF));
                } catch (Throwable t) {          // no JavaCPP / no natives for this platform: the ffmpeg process does it
                    System.err.println("LOG In-process decoding unavailable, using the ffmpeg process: " + t);
                }
            }
            available = ok;
            return ok;
        }
    }

    /** The clip's (upright) size, and the size the frames are scaled to as stored (swapped for a 90 / 270 degree rotation). */
    private final int outWidth, outHeight;
    private int width, height;
    /** Oriented pixel -> stored pixel, see YuvFrames.Info.transform. */
    private int[] transform = YuvFrames.IDENTITY;
    private final boolean yuvOut;
    private final double fps;
    private final AVFormatContext format;
    private final AVCodecContext codec;
    private final int streamIndex;
    private final double timeBase;          // seconds per stream tick
    private final double streamStart;       // seconds
    private final AVPacket packet;
    private final AVFrame decoded, software;
    private AVBufferRef hwDevice;
    private SwsContext sws;
    private int swsW = -1, swsH = -1, swsFormat = -1, swsRange = -1, swsSpace = -1;
    private final StringBuilder errors = new StringBuilder();

    // the grid
    private long slot;                       // absolute slot of the frame last handed out
    private final AVFrame candidate;         // the latest frame due for the slot being filled
    private boolean aheadValid = false;      // `decoded` holds the next frame, not handed out yet
    private long aheadSlot;
    private boolean aheadShown = false;      // ... but it already stood in for the slots before it (the stream started before it)
    private boolean demuxEnded = false, decoderEnded = false;
    private boolean started = false;

    // a planned stream (the export): only the slots that will be shown are made, see plan()
    private volatile boolean planned = false;
    private final java.util.concurrent.BlockingQueue<Long> plan = new java.util.concurrent.LinkedBlockingQueue<>();
    private long lastPlanned;                // guarded by plan
    private long lastTarget;                 // the last slot of a step (decode thread)
    private boolean soughtOnce = false;      // some formats (mkv) only read their keyframe index at the first seek
    private boolean mustSeek = false;        // the decoder was drained after a single keyframe: it can't simply go on
    private long demuxedTo = Long.MIN_VALUE; // timestamp of the last packet of our stream that was read
    private long wholeFrom = Long.MIN_VALUE; // packets before this timestamp only matter as references

    /**
     * @param baseFrame the first grid slot {@link #nextSlot} fills (the decode is sought to just before it)
     * @param hwaccel   hardware decoding (VideoToolbox / D3D11VA / VAAPI), downloaded for the scaler; software if unavailable
     */
    LibavFrameSource(String path, int width, int height, boolean yuvOut, double fps, long baseFrame, boolean hwaccel) throws IOException {
        this.outWidth = width;
        this.outHeight = height;
        this.yuvOut = yuvOut;
        this.fps = fps;
        this.slot = baseFrame - 1;
        this.lastPlanned = baseFrame - 1;
        this.lastTarget = baseFrame - 1;

        AVFormatContext fmt = new AVFormatContext(null);
        check(avformat_open_input(fmt, path, (org.bytedeco.ffmpeg.avformat.AVInputFormat) null, (org.bytedeco.ffmpeg.avutil.AVDictionary) null), "open " + path);
        this.format = fmt;
        AVCodecContext ctx = null;
        try {
            check(avformat_find_stream_info(fmt, (PointerPointer<?>) null), "read stream info");
            int index = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, (PointerPointer<?>) null, 0);
            check(index, "find a video stream");
            this.streamIndex = index;
            for (int i = 0; i < fmt.nb_streams(); i++) if (i != index) fmt.streams(i).discard(AVDISCARD_ALL);   // no sound read here
            AVStream stream = fmt.streams(index);
            this.timeBase = av_q2d(stream.time_base());
            this.streamStart = stream.start_time() == AV_NOPTS_VALUE ? 0.0 : stream.start_time() * timeBase;
            AVCodecParameters par = stream.codecpar();
            readOrientation(par);
            AVCodec decoder = avcodec_find_decoder(par.codec_id());
            if (decoder == null) throw new IOException("no decoder for this video");
            ctx = avcodec_alloc_context3(decoder);
            check(avcodec_parameters_to_context(ctx, par), "set up the decoder");
            ctx.thread_count(0);
            if (hwaccel) attachHardware(ctx);
            check(avcodec_open2(ctx, decoder, (org.bytedeco.ffmpeg.avutil.AVDictionary) null), "open the decoder");
            this.codec = ctx;
            if (baseFrame > 0) {
                double seconds = (baseFrame - 0.5) / fps + streamStart;
                av_seek_frame(fmt, index, (long) Math.floor(seconds / timeBase), AVSEEK_FLAG_BACKWARD);
                avcodec_flush_buffers(ctx);
            }
        } catch (IOException | RuntimeException e) {
            if (ctx != null) avcodec_free_context(ctx);
            avformat_close_input(fmt);
            throw e;
        }
        this.packet = av_packet_alloc();
        this.decoded = av_frame_alloc();
        this.software = av_frame_alloc();
        this.candidate = av_frame_alloc();
        this.frameBytes = yuvOut ? YuvFrames.frameBytes(width, height) : width * height * 4;
        if (!yuvOut && transform != YuvFrames.IDENTITY) rotateScratch = java.nio.ByteBuffer.allocateDirect(frameBytes).order(java.nio.ByteOrder.nativeOrder());
        for (int i = 0; i < POOL; i++) free.add(java.nio.ByteBuffer.allocateDirect(frameBytes).order(java.nio.ByteOrder.nativeOrder()));
        producer = new Thread(this::produce, "libav-decode " + new java.io.File(path).getName());
        producer.setDaemon(true);
        // started by the first nextSlot(), so setCpuOnly() can still come first
    }

    private volatile boolean cpuOnly = false;
    private volatile boolean gpuMode = false;

    /** The frames must be pixels (they are read on the CPU too): no zero copy for this stream. Call before the first frame. */
    void setCpuOnly() {
        cpuOnly = true;
    }

    /** Lets go of the GPU frame {@code buffer} holds, if any (the owner drops the buffer). */
    static void releaseFrame(ByteBuffer buffer) {
        if (buffer != null && GpuFrames.get(buffer) != 0) GpuFrames.replace(buffer, 0);
    }

    /** What the yuv420p frames of this stream are: stored size, upright size, matrix and the turn that makes them upright. */
    YuvFrames.Info yuvInfo(YuvFrames.Matrix matrix) {
        return new YuvFrames.Info(width, height, outWidth, outHeight, matrix, transform);
    }

    // ---- rotation tag -------------------------------------------------------------------------------

    /**
     * The display matrix of the stream, read the way ffmpeg's command line applies it (fftools autorotate, FFmpeg 7.1): 90 / 180 /
     * 270 degrees, with the mirrored variants. Sets the stored size the frames are scaled to and the oriented -> stored mapping.
     */
    private void readOrientation(AVCodecParameters par) {
        width = outWidth;
        height = outHeight;
        org.bytedeco.ffmpeg.avcodec.AVPacketSideData side =
                av_packet_side_data_get(par.coded_side_data(), par.nb_coded_side_data(), AV_PKT_DATA_DISPLAYMATRIX);
        if (side == null || side.isNull() || side.data() == null || side.size() < 36) return;
        IntPointer m = new IntPointer(side.data());
        int[] dm = new int[9];
        m.get(dm);
        double theta = -Math.round(av_display_rotation_get(dm));
        theta -= 360 * Math.floor(theta / 360 + 0.9 / 360);
        transform = orientation(theta, dm);
        if (transform[0] == 0) {             // a quarter turn: stored with the sides swapped
            width = outHeight;
            height = outWidth;
        }
        int sw = width - 1, sh = height - 1;
        // the offsets were written with sw / sh standing for "stored width - 1" / "stored height - 1"
        transform = new int[]{transform[0], transform[1], transform[2] == 1 ? sw : transform[2] == 2 ? sh : 0,
                transform[3], transform[4], transform[5] == 1 ? sw : transform[5] == 2 ? sh : 0};
    }

    /**
     * Oriented -> stored mapping for rotation {@code theta} (degrees, ffmpeg's get_rotation) and the matrix; offsets are codes: 1 =
     * stored width - 1, 2 = stored height - 1. Same choices as ffmpeg's command line (transpose clock / cclock / *_flip, hflip, vflip).
     */
    static int[] orientation(double theta, int[] dm) {
        if (Math.abs(theta - 90) < 1.0) {
            return dm[3] > 0 ? new int[]{0, 1, 0, 1, 0, 0}          // transpose cclock_flip: (x, y) <- (y, x)
                             : new int[]{0, 1, 0, -1, 0, 2};        // transpose clock: (x, y) <- (y, h - 1 - x)
        }
        if (Math.abs(theta - 270) < 1.0) {
            return dm[3] < 0 ? new int[]{0, -1, 1, -1, 0, 2}        // transpose clock_flip: (x, y) <- (w - 1 - y, h - 1 - x)
                             : new int[]{0, -1, 1, 1, 0, 0};        // transpose cclock: (x, y) <- (w - 1 - y, x)
        }
        boolean h = false, v = false;
        if (Math.abs(theta - 180) < 1.0) {
            h = dm[0] < 0;
            v = dm[4] < 0;
        } else if (Math.abs(theta) < 1.0) {
            v = dm[4] < 0;
        }
        if (!h && !v) return YuvFrames.IDENTITY;
        return new int[]{h ? -1 : 1, 0, h ? 1 : 0, 0, v ? -1 : 1, v ? 2 : 0};
    }

    private void attachHardware(AVCodecContext ctx) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        int type = os.contains("mac") ? AV_HWDEVICE_TYPE_VIDEOTOOLBOX
                : os.contains("win") ? AV_HWDEVICE_TYPE_D3D11VA : AV_HWDEVICE_TYPE_VAAPI;
        if (WinVideo.active()) {                          // the device OpenGL shares textures with
            hwDevice = av_buffer_ref(WinVideo.device());
            ctx.hw_device_ctx(av_buffer_ref(hwDevice));
            ctx.extra_hw_frames(GPU_FRAMES_HELD);
            ctx.get_format(readableFrames);
            return;
        }
        AVBufferRef device = new AVBufferRef(null);
        if (av_hwdevice_ctx_create(device, type, (String) null, (org.bytedeco.ffmpeg.avutil.AVDictionary) null, 0) >= 0) {
            hwDevice = device;
            ctx.hw_device_ctx(av_buffer_ref(device));     // the decoder picks the hardware format by itself when it can
        }
    }

    /** Frames of the decoder's (fixed) pool that are out of its hands at once: READY_GPU + the two of the renderer + three in produceSlot. */
    private static final int READY_GPU = 3, GPU_FRAMES_HELD = READY_GPU + 5;

    /**
     * Windows: the decoder's textures are made so that the GPU's shaders can read them too, which FFmpeg doesn't do by itself.
     * Whenever that isn't possible FFmpeg chooses as usual, and the frames are downloaded.
     */
    private final AVCodecContext.Get_format_AVCodecContext_IntPointer readableFrames = new AVCodecContext.Get_format_AVCodecContext_IntPointer() {
        @Override
        public int call(AVCodecContext ctx, IntPointer formats) {
            try {
                for (int i = 0; formats.get(i) != AV_PIX_FMT_NONE; i++) {
                    if (formats.get(i) != AV_PIX_FMT_D3D11) continue;
                    AVBufferRef frames = new AVBufferRef(null);
                    if (avcodec_get_hw_frames_parameters(ctx, hwDevice, AV_PIX_FMT_D3D11, frames) < 0) break;
                    AVHWFramesContext pool = new AVHWFramesContext(frames.data());
                    if (pool.initial_pool_size() > 0) pool.initial_pool_size(pool.initial_pool_size() + 3);     // as FFmpeg does for its own
                    WinVideo.bindFlags(pool, WinVideo.BIND_SHADER_RESOURCE);
                    if (av_hwframe_ctx_init(frames) < 0) {
                        av_buffer_unref(frames);
                        break;
                    }
                    if (ctx.hw_frames_ctx() != null) av_buffer_unref(ctx.hw_frames_ctx());
                    ctx.hw_frames_ctx(frames);
                    return AV_PIX_FMT_D3D11;
                }
            } catch (RuntimeException e) {
                error("GPU frames: " + e);
            }
            return avcodec_default_get_format(ctx, formats);
        }
    };

    private static void check(int result, String what) throws IOException {
        if (result < 0) throw new IOException("Couldn't " + what + ": " + describe(result));
    }

    private static String describe(int error) {
        BytePointer text = new BytePointer(256);
        av_strerror(error, text, 256);
        String s = text.getString();
        text.close();
        return s;
    }

    synchronized String errorTail() {
        return errors.toString().trim();
    }

    private synchronized void error(String message) {
        if (errors.length() < 2000) errors.append(message).append('\n');
    }

    // ---- decoding ------------------------------------------------------------------------------------

    /** Decodes the next frame into {@code decoded}; false at the end of the file. */
    private boolean decodeNext() {
        while (!decoderEnded) {
            int r = avcodec_receive_frame(codec, decoded);
            if (r >= 0) return true;
            if (r == AVERROR_EOF()) { decoderEnded = true; return false; }
            if (r != AVERROR_EAGAIN()) { error("decode: " + describe(r)); decoderEnded = true; return false; }
            if (demuxEnded) { decoderEnded = true; return false; }
            // feed the next packet of our stream
            while (true) {
                int read = av_read_frame(format, packet);
                if (read < 0) {
                    demuxEnded = true;
                    avcodec_send_packet(codec, (AVPacket) null);    // drain what the decoder still holds
                    break;
                }
                boolean ours = packet.stream_index() == streamIndex;
                if (ours) {
                    long at = timestampOf(packet);
                    if (at != AV_NOPTS_VALUE) {
                        demuxedTo = Math.max(demuxedTo, at);
                        // On the way to a slot further on, frames nothing else is built from are not decoded at all.
                        codec.skip_frame(at < wholeFrom ? AVDISCARD_NONREF : AVDISCARD_DEFAULT);
                    }
                }
                int sent = ours ? avcodec_send_packet(codec, packet) : 0;
                av_packet_unref(packet);
                if (ours) {
                    if (sent < 0 && sent != AVERROR_EAGAIN()) error("decode: " + describe(sent));
                    break;
                }
            }
        }
        return false;
    }

    private static long timestampOf(AVPacket p) {
        return p.pts() != AV_NOPTS_VALUE ? p.pts() : p.dts();
    }

    // ---- jumping ahead (a planned stream) -------------------------------------------------------------

    /** From this many slots on, a jump looks for a keyframe to continue from instead of decoding every frame up to the slot. */
    private static final long JUMP_SLOTS = 8;
    private static final int[] SEEK_BACK_SECONDS = {3, 11, 31};

    /** Steps of this many slots and more may show a keyframe close by instead of the exact slot (a step is a whole number, hence the - 1). */
    private double nearKeyframeFrom = Double.POSITIVE_INFINITY;

    /** {@code seconds}: how far one output frame has to move on for that, {@link FastSpeedup#minStep}. */
    void setNearKeyframeFrom(double seconds) {
        nearKeyframeFrom = seconds * fps;
    }

    /** The stream makes only the slots given to {@link #plan}, jumping over the others. Call before the first frame. */
    void setPlanned() {
        planned = true;
    }

    /** One more slot that will be asked for (any thread; slots at or before one already planned are ignored). */
    void plan(long wantedSlot) {
        synchronized (plan) {
            if (wantedSlot <= lastPlanned) return;
            lastPlanned = wantedSlot;
            plan.add(wantedSlot);
        }
    }

    private long ticksOf(double slotPosition) {
        return (long) Math.floor((slotPosition / fps + streamStart) / timeBase);
    }

    /** Timestamp of the last (backward) / first keyframe the file's index has at or before / after {@code ticks}. */
    private long keyframe(long ticks, boolean backward) {
        org.bytedeco.ffmpeg.avformat.AVIndexEntry e = avformat_index_get_entry_from_timestamp(
                format.streams(streamIndex), ticks, backward ? AVSEEK_FLAG_BACKWARD : 0);
        return e == null || e.isNull() ? AV_NOPTS_VALUE : e.timestamp();
    }

    private void seek(long ticks) {
        av_seek_frame(format, streamIndex, ticks, AVSEEK_FLAG_BACKWARD);
        avcodec_flush_buffers(codec);
        av_frame_unref(decoded);
        aheadValid = aheadShown = false;
        demuxEnded = decoderEnded = mustSeek = false;
        soughtOnce = sought = true;
        demuxedTo = Long.MIN_VALUE;
    }

    /**
     * The longest stretch without a keyframe between two times of a video, in seconds, read from the file's own index (nothing is
     * decoded). Infinity when that can't be told: no index, no such file, or the libraries are not there.
     */
    static double longestKeyframeGap(String path, double fromSec, double toSec) {
        if (!(toSec > fromSec) || path == null || !new java.io.File(path).isFile()) return Double.POSITIVE_INFINITY;
        try {
            AVFormatContext fmt = new AVFormatContext(null);
            if (avformat_open_input(fmt, path, (org.bytedeco.ffmpeg.avformat.AVInputFormat) null, (org.bytedeco.ffmpeg.avutil.AVDictionary) null) < 0)
                return Double.POSITIVE_INFINITY;
            try {
                if (avformat_find_stream_info(fmt, (PointerPointer<?>) null) < 0) return Double.POSITIVE_INFINITY;
                int index = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, (PointerPointer<?>) null, 0);
                if (index < 0) return Double.POSITIVE_INFINITY;
                AVStream stream = fmt.streams(index);
                double tb = av_q2d(stream.time_base());
                double start = stream.start_time() == AV_NOPTS_VALUE ? 0.0 : stream.start_time() * tb;
                av_seek_frame(fmt, index, Math.round((start + fromSec) / tb), AVSEEK_FLAG_BACKWARD);   // an mkv reads its index on the first seek
                double last = fromSec, longest = 0;
                int n = avformat_index_get_entries_count(stream), keys = 0;
                for (int i = 0; i < n; i++) {
                    org.bytedeco.ffmpeg.avformat.AVIndexEntry e = avformat_index_get_entry(stream, i);
                    if (e == null || e.isNull() || (e.flags() & 1) == 0) continue;          // 1 = AVINDEX_KEYFRAME (not in the bindings)
                    double t = e.timestamp() * tb - start;
                    if (t <= fromSec) continue;
                    if (t >= toSec) break;
                    longest = Math.max(longest, t - last);
                    last = t;
                    keys++;
                }
                return keys == 0 ? Double.POSITIVE_INFINITY : Math.max(longest, toSec - last);
            } finally {
                avformat_close_input(fmt);
            }
        } catch (Throwable t) {
            return Double.POSITIVE_INFINITY;
        }
    }

    /**
     * Puts the decoder just before slot {@code k}, which is further on than the next one. A fast clip shows one source frame in
     * many (at 480x one every 16 seconds), so what lies between is sought over when the file has a keyframe there. Returns the
     * picture itself when a keyframe close enough to {@code k} stands in for it, else null (the caller decodes up to {@code k}).
     */
    private Object jumpTo(long k) throws InterruptedException {
        long step = k - lastTarget;
        long from = aheadValid ? Math.max(slot, aheadSlot) : slot;
        if (!mustSeek && k - from < JUMP_SLOTS) return null;
        if (!soughtOnce && k - from >= fps) seek(ticksOf(k));          // (reads the index of a format that has it elsewhere)
        long target = ticksOf(k + 0.5);
        long before = keyframe(target, true), after = keyframe(target, false);

        // A clip at the "Fast speedup" setting or above (FastSpeedup): a keyframe within a quarter of a step is a quarter of an output frame off at
        // most, which can't be seen, and it is the only frame that has to be decoded.
        if (!cpuOnly && step > nearKeyframeFrom - 1) {                             // (cpuOnly: the frame just before is needed too)
            long near = before;
            if (near == AV_NOPTS_VALUE || after != AV_NOPTS_VALUE && after - target < target - near) near = after;
            if (near != AV_NOPTS_VALUE && Math.abs(near - target) * timeBase * fps <= step / 4.0 && near != shownKey) {
                Object picture = keyframePicture(near, target, step / 4.0);
                if (picture != null) return picture;
            }
        }

        // Exactly slot k: from the last keyframe before it, unless the decoder is past that one already.
        long safe = ticksOf(k - 4);                                    // (some indexes hold decode times, a few frames early)
        boolean indexGoesOn = after != AV_NOPTS_VALUE;
        long key = keyframe(safe, true);
        boolean keyAhead = key != AV_NOPTS_VALUE && key > demuxedTo;
        boolean unknown = !indexGoesOn && k - from >= 5 * fps;          // no index to ask: seek over a long way only
        if (mustSeek || keyAhead || unknown) seek(safe);
        return null;
    }

    /** The keyframe shown last on its own: not shown twice running. */
    private long shownKey = Long.MIN_VALUE;
    private boolean sought = false;          // the jump just made went through a seek

    /**
     * Decodes the one keyframe the index has at {@code ticks}, nothing else; null when that didn't give a picture, or the seek
     * landed on another one (further than {@code slots} from {@code target}): an mp4's index holds decode times but is sought by
     * presentation time, so the seek aims a few frames later and the packet's own time is what counts.
     */
    private Object keyframePicture(long ticks, long target, double slots) throws InterruptedException {
        seek(ticks + (long) Math.ceil(4 / fps / timeBase));
        boolean sent = false;
        while (!sent && av_read_frame(format, packet) >= 0) {
            if (packet.stream_index() == streamIndex && (packet.flags() & AV_PKT_FLAG_KEY) != 0) {
                long at = timestampOf(packet);
                if (at != AV_NOPTS_VALUE && Math.abs(at - target) * timeBase * fps > slots + 1) {
                    av_packet_unref(packet);
                    break;
                }
                codec.skip_frame(AVDISCARD_DEFAULT);
                sent = avcodec_send_packet(codec, packet) >= 0;
                av_packet_unref(packet);
                break;
            }
            av_packet_unref(packet);
        }
        mustSeek = true;                                                // the decoder is drained here: whatever comes next seeks
        if (!sent) return null;
        avcodec_send_packet(codec, (AVPacket) null);
        if (avcodec_receive_frame(codec, decoded) < 0) return null;
        Object picture = convertInto(decoded);
        av_frame_unref(decoded);
        if (picture != null) shownKey = ticks;
        return picture;
    }

    private long slotOf(AVFrame frame) {
        long pts = frame.best_effort_timestamp();
        if (pts == AV_NOPTS_VALUE) pts = frame.pts();
        double t = pts == AV_NOPTS_VALUE ? (slot + 1) / fps : pts * timeBase - streamStart;
        return (long) Math.floor((t + 0.0005) * fps + 1e-9);
    }

    /** Makes `decoded` hold the next frame (with its slot), when there is one. */
    private void pullAhead() {
        av_frame_unref(decoded);
        aheadValid = decodeNext();
        aheadShown = false;
        if (aheadValid) aheadSlot = slotOf(decoded);
    }

    /**
     * The picture of grid slot {@code k} (the next one, or further on in a planned stream): {@link #REPEAT} when no new
     * frame is due (the previous slot's picture stays), {@link #END} at the end of the file.
     */
    private Object produceSlot(long k) throws InterruptedException {
        boolean jumps = planned && (mustSeek || k > slot + 1);
        sought = false;
        if (jumps) {
            Object keyframe = jumpTo(k);
            lastTarget = k;
            if (keyframe != null) {
                slot = k;
                started = hasPicture = true;
                return keyframe;
            }
            // Until shortly before k only the reference frames are decoded (a quarter of a second is left for uneven timestamps).
            wholeFrom = ticksOf(k - Math.max(4, fps / 4));
        }
        lastTarget = k;
        if (!started || jumps && !aheadValid && !decoderEnded) {
            boolean placed = started ? sought : k > 0;                  // the decoder was sought to somewhere before k
            started = true;
            pullAhead();
            // A format without an index (.ts) is sought to any packet, and decoding then only starts at the next keyframe, which can
            // be seconds past k: go further back until it starts before k.
            for (int back = 0; placed && aheadValid && aheadSlot > k && back < SEEK_BACK_SECONDS.length; back++) {
                double earlier = k - SEEK_BACK_SECONDS[back] * fps;
                seek(ticksOf(Math.max(0, earlier)));
                // the very start: by position, a search by time lands just after the first keyframe of a .ts
                if (earlier <= 0 && (format.iformat().flags() & AVFMT_NO_BYTE_SEEK) == 0) av_seek_frame(format, -1, 0, AVSEEK_FLAG_BYTE);
                pullAhead();
                if (earlier <= 0) break;
            }
        }
        // Every decoded frame at or before slot k is passed; the latest of them is the picture. Only that one is scaled.
        boolean due = false, dueShown = false;
        while (aheadValid && aheadSlot <= k) {
            av_frame_unref(candidate);
            av_frame_move_ref(candidate, decoded);
            due = true;
            dueShown = aheadShown;
            pullAhead();
        }
        Object token;
        if (due) {
            token = dueShown ? REPEAT : convertInto(candidate);
            av_frame_unref(candidate);
        } else if (slot < 0 || !hasPicture || sought) {
            // nothing at or before the first slot (the file starts later): its first frame stands in until its own slot comes
            if (!aheadValid) return END;
            token = convertInto(decoded);
            aheadShown = true;
        } else if (!aheadValid) {
            return END;                                         // end of the file
        } else {
            token = REPEAT;                                     // a gap in the timestamps: the frame before it repeats
        }
        // a frame that couldn't be scaled repeats the one before rather than showing garbage
        if (token == null) token = REPEAT;
        slot = k;
        hasPicture = true;
        return token;
    }

    /**
     * The picture of `frame` for the renderer: a retained GPU frame (a Long, see GpuFrames) in zero-copy mode, otherwise a pool buffer holding
     * it scaled; null when it couldn't be made (the buffer goes back).
     */
    private Object convertInto(AVFrame frame) throws InterruptedException {
        if (gpuMode && GpuFrames.enabled() && frame.hw_frames_ctx() != null && frame.format() == AV_PIX_FMT_VIDEOTOOLBOX) {
            long pixelBuffer = frame.data(3).address();
            if (pixelBuffer != 0 && MacVideo.supported(MacVideo.pixelFormat(pixelBuffer))) {
                GpuProfile.DECODE_ZERO_COPY.incrementAndGet();
                return MacVideo.retain(pixelBuffer);
            }
        }
        if (gpuMode && GpuFrames.enabled() && WinVideo.supported(frame)) {
            GpuProfile.DECODE_ZERO_COPY.incrementAndGet();
            return WinVideo.retain(frame.address());
        }
        ByteBuffer target = free.take();
        if (convert(frame, target)) return target;
        free.add(target);
        return null;
    }

    // ---- the decode thread and the renderer's side ---------------------------------------------------

    private static final Object REPEAT = new Object(), END = new Object();
    private static final int POOL = 3;
    private final int frameBytes;

    // ---- what a file is, without an ffmpeg process ----------------------------------------------------

    /** Frame rate, pixel format and colour space of a file's video stream (what the ffmpeg banner used to be read for). */
    static final class Probe {
        final double fps;            // 0 when unknown
        final String pixelFormat;    // "yuv420p", "yuv420p10le"... ("" when unknown)
        final String colorSpace;     // "bt709", "bt2020nc"... (null when unspecified)

        Probe(double fps, String pixelFormat, String colorSpace) {
            this.fps = fps;
            this.pixelFormat = pixelFormat;
            this.colorSpace = colorSpace;
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Probe> PROBES = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Reads the file's header with the libraries (one open, no process; cached per file). Same values the ffmpeg banner showed:
     * the average frame rate ("fps"), else the real base rate ("tbr"). Null when it can't be read (the caller asks ffmpeg).
     */
    static Probe probe(String path) {
        java.io.File f = new java.io.File(path);
        String key = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
        Probe cached = PROBES.get(key);
        if (cached != null) return cached;
        AVFormatContext fmt = new AVFormatContext(null);
        if (avformat_open_input(fmt, path, (org.bytedeco.ffmpeg.avformat.AVInputFormat) null, (org.bytedeco.ffmpeg.avutil.AVDictionary) null) < 0) return null;
        try {
            if (avformat_find_stream_info(fmt, (PointerPointer<?>) null) < 0) return null;
            int index = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, (PointerPointer<?>) null, 0);
            if (index < 0) return null;
            AVStream stream = fmt.streams(index);
            double fps = 0;
            org.bytedeco.ffmpeg.avutil.AVRational avg = stream.avg_frame_rate(), real = stream.r_frame_rate();
            if (avg != null && avg.num() > 0 && avg.den() > 0) fps = av_q2d(avg);
            if ((fps <= 0.5 || fps >= 1000) && real != null && real.num() > 0 && real.den() > 0) fps = av_q2d(real);
            if (fps <= 0.5 || fps >= 1000) fps = 0;
            AVCodecParameters par = stream.codecpar();
            BytePointer name = av_get_pix_fmt_name(par.format());
            String pixelFormat = name == null || name.isNull() ? "" : name.getString();
            int space = par.color_space();
            String colorSpace = null;
            if (space != AVCOL_SPC_UNSPECIFIED && space != AVCOL_SPC_RESERVED) {
                BytePointer n = av_color_space_name(space);
                if (n != null && !n.isNull()) colorSpace = n.getString();
            }
            Probe result = new Probe(fps, pixelFormat, colorSpace);
            PROBES.put(key, result);
            return result;
        } finally {
            avformat_close_input(fmt);
        }
    }
    private final java.util.concurrent.BlockingQueue<ByteBuffer> free = new java.util.concurrent.LinkedBlockingQueue<>();
    private final java.util.concurrent.BlockingQueue<Object> ready = new java.util.concurrent.ArrayBlockingQueue<>(WinVideo.active() ? READY_GPU : POOL + 2);
    private final Thread producer;
    private volatile boolean stopping = false;
    private ByteBuffer rotateScratch;

    private void produce() {
        try {
            while (!stopping) {
                long k = planned ? plan.take() : slot + 1;
                Object token = produceSlot(k);
                ready.put(token);
                readySlots.add(k);
                if (token == END) return;
            }
        } catch (InterruptedException ignored) {
            // closing
        } catch (RuntimeException | Error e) {
            error("decoder stopped: " + e);
            ready.offer(END);
        }
    }

    /**
     * Fills {@code next} with the picture of the next grid slot; {@code current} holds the previous slot's picture (repeated when no
     * new frame is due). False at the end of the file, with nothing written (the caller holds its last frame).
     */
    boolean nextSlot(ByteBuffer next, ByteBuffer current) {
        start();
        Object token;
        long waitStart = System.nanoTime();
        try {
            token = ready.take();
            WAIT_NANOS.addAndGet(System.nanoTime() - waitStart);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (token == END) {
            ready.offer(END);                                   // stays at the end
            return false;
        }
        try {
            handedOut = readySlots.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (token == REPEAT) {
            long held = GpuFrames.get(current);
            if (held != 0) GpuFrames.replace(next, GpuFrames.retain(held));      // the same GPU frame again
            else {
                releaseFrame(next);
                copy(current, next);
            }
        } else if (token instanceof Long) {
            GpuFrames.replace(next, (Long) token);                              // the buffer takes over the reference
        } else {
            ByteBuffer frame = (ByteBuffer) token;
            releaseFrame(next);
            copy(frame, next);
            free.add(frame);
        }
        return true;
    }

    /** The grid slot of every picture in {@code ready}, in the same order. */
    private final java.util.concurrent.BlockingQueue<Long> readySlots = new java.util.concurrent.LinkedBlockingQueue<>();
    private long handedOut = -1;

    /** The absolute grid slot {@link #nextSlot} filled last. */
    long lastSlot() {
        return handedOut;
    }

    private volatile boolean producerStarted = false;

    /** Starts the decode thread (a few frames ahead): the first nextSlot() does it, or a pre-open (the export) does it earlier. */
    synchronized void start() {
        if (producerStarted) return;
        producerStarted = true;
        gpuMode = !cpuOnly && yuvOut && hwDevice != null && GpuFrames.available() && GpuFrames.enabled();
        // Say once per clip how it decodes, and why not zero-copy when it isn't.
        String why = gpuMode ? "zero-copy (" + (MacVideo.available() ? "VideoToolbox" : "Direct3D 11") + " frames read by the GPU)"
                : hwDevice == null ? "copy: no hardware decoder could be opened"
                : cpuOnly ? "copy: optical flow / motion blur reads the frames on the CPU"
                : !yuvOut ? "copy: not a 4:2:0 source"
                : !GpuFrames.available() ? "copy: no zero-copy on this system"
                : "copy: zero-copy was turned off";
        System.err.println("LOG Decoding " + producer.getName().substring("libav-decode ".length()) + ": " + why);
        producer.start();
    }

    /** Time the renderer spent waiting for decoded frames (all streams), for the export's timing report. */
    static final java.util.concurrent.atomic.AtomicLong WAIT_NANOS = new java.util.concurrent.atomic.AtomicLong();

    private boolean hasPicture = false;

    private static boolean copy(ByteBuffer from, ByteBuffer to) {
        ByteBuffer src = from.duplicate();
        src.clear();
        to.clear();
        to.put(src);
        to.clear();
        return true;
    }

    // ---- scaling to the clip's size -----------------------------------------------------------------

    /** {@code source} scaled into {@code out} (yuv420p planes or RGBA, top row first, no padding). */
    private boolean convert(AVFrame source, ByteBuffer out) {
        AVFrame frame = source;
        if (source.hw_frames_ctx() != null) {             // a hardware frame: download it for the scaler
            av_frame_unref(software);
            long downloadStart = System.nanoTime();
            if (av_hwframe_transfer_data(software, source, 0) < 0) {
                error("couldn't download a hardware frame");
                return false;
            }
            GpuProfile.DECODE_DOWNLOADED.incrementAndGet();
            GpuProfile.DECODE_DOWNLOAD_NANOS.addAndGet(System.nanoTime() - downloadStart);
            av_frame_copy_props(software, source);
            frame = software;
        }
        if (source.hw_frames_ctx() == null) GpuProfile.DECODE_SOFTWARE.incrementAndGet();
        int srcFormat = frame.format();
        boolean fullRange = frame.color_range() == AVCOL_RANGE_JPEG;
        int space = frame.colorspace();
        if (sws == null || swsW != frame.width() || swsH != frame.height() || swsFormat != srcFormat
                || swsRange != (fullRange ? 1 : 0) || swsSpace != space) {
            sws = sws_getCachedContext(sws, frame.width(), frame.height(), srcFormat, width, height,
                    yuvOut ? AV_PIX_FMT_YUV420P : AV_PIX_FMT_RGBA, SWS_BICUBIC, (org.bytedeco.ffmpeg.swscale.SwsFilter) null, (org.bytedeco.ffmpeg.swscale.SwsFilter) null, (DoublePointer) null);
            if (sws == null) {
                error("no scaler for this picture format");
                return false;
            }
            // The source's own matrix and range, like ffmpeg's scale filter: yuv420p out keeps the matrix and goes to limited range,
            // RGBA out converts with the matrix the file is tagged with (BT.601 when untagged).
            int matrix = space == AVCOL_SPC_BT709 ? SWS_CS_ITU709
                    : (space == AVCOL_SPC_BT2020_NCL || space == AVCOL_SPC_BT2020_CL) ? SWS_CS_BT2020 : SWS_CS_DEFAULT;
            IntPointer coefficients = sws_getCoefficients(matrix);
            sws_setColorspaceDetails(sws, coefficients, fullRange ? 1 : 0, coefficients, yuvOut ? 0 : 1, 0, 1 << 16, 1 << 16);
            swsW = frame.width();
            swsH = frame.height();
            swsFormat = srcFormat;
            swsRange = fullRange ? 1 : 0;
            swsSpace = space;
        }
        ByteBuffer scaledInto = out;
        if (!yuvOut && rotateScratch != null) scaledInto = rotateScratch;   // RGBA of a rotated file: scaled, then turned below
        PointerPointer<BytePointer> dst;
        IntPointer strides;
        if (yuvOut) {
            int cw = (width + 1) / 2, ch = (height + 1) / 2;
            dst = new PointerPointer<>(plane(out, 0), plane(out, width * height), plane(out, width * height + cw * ch), null);
            strides = new IntPointer(width, cw, cw, 0);
        } else {
            dst = new PointerPointer<>(plane(scaledInto, 0), null, null, null);
            strides = new IntPointer(width * 4, 0, 0, 0);
        }
        int rows = sws_scale(sws, frame.data(), frame.linesize(), 0, frame.height(), dst, strides);
        dst.close();
        strides.close();
        if (frame == software) av_frame_unref(software);
        if (rows <= 0) {
            error("scaling failed");
            return false;
        }
        if (scaledInto != out) turnUpright(scaledInto, out);
        return true;
    }

    /** RGBA as stored -> RGBA upright (only for an RGBA stream of a rotated file). */
    private void turnUpright(ByteBuffer stored, ByteBuffer upright) {
        java.nio.IntBuffer src = stored.duplicate().order(java.nio.ByteOrder.nativeOrder()).clear().asIntBuffer();
        java.nio.IntBuffer dst = upright.duplicate().order(java.nio.ByteOrder.nativeOrder()).clear().asIntBuffer();
        int[] t = transform;
        for (int y = 0; y < outHeight; y++) {
            for (int x = 0; x < outWidth; x++) {
                int sx = t[0] * x + t[1] * y + t[2], sy = t[3] * x + t[4] * y + t[5];
                dst.put(y * outWidth + x, src.get(sy * width + sx));
            }
        }
    }

    private static BytePointer plane(ByteBuffer buffer, int offset) {
        ByteBuffer view = buffer.duplicate();
        view.clear().position(offset);
        return new BytePointer(view.slice());
    }

    private boolean closed = false;

    void close() {
        if (closed) return;
        closed = true;
        // The decode thread must be out of the libraries before they are freed.
        stopping = true;
        if (producerStarted) {
            producer.interrupt();
            try {
                producer.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (producer.isAlive()) {
                error("decode thread didn't stop; its decoder is left open");
                return;                                         // leaking is better than freeing what a thread still uses
            }
        }
        for (Object token; (token = ready.poll()) != null; ) {
            if (token instanceof Long) GpuFrames.release((Long) token);   // GPU frames decoded ahead that nobody took
        }
        av_frame_free(candidate);
        av_frame_free(decoded);
        av_frame_free(software);
        av_packet_free(packet);
        avcodec_free_context(codec);
        avformat_close_input(format);
        if (hwDevice != null) av_buffer_unref(hwDevice);
        if (sws != null) sws_freeContext(sws);
    }
}
