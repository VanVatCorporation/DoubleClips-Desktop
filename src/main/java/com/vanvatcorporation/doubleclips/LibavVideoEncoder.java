package com.vanvatcorporation.doubleclips;

import org.bytedeco.ffmpeg.avcodec.AVCodec;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avformat.AVIOContext;
import org.bytedeco.ffmpeg.avformat.AVStream;
import org.bytedeco.ffmpeg.avutil.AVBufferRef;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.ffmpeg.avutil.AVHWFramesContext;
import org.bytedeco.javacpp.BytePointer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;
import static org.bytedeco.ffmpeg.global.avutil.*;

/**
 * The export's video encoder INSIDE the worker (FFmpeg's libraries through JavaCPP) instead of an ffmpeg process fed through a
 * pipe: no process, no pipe, no extra copy. Hardware encoders only (VideoToolbox, NVENC, Quick Sync, AMF, VAAPI): the libraries
 * we ship are the LGPL build, without libx264, so a software export keeps the ffmpeg process.
 * <p>
 * Two ways in:
 * <ul>
 *   <li>frames: NV12 buffers read back from the GPU ({@link OpenGLFrameIO.VideoSink}, the same acquire / fill / submit as the pipe);</li>
 *   <li>surfaces (zero copy): VideoToolbox pixel buffers (macOS) or Direct3D 11 textures (Windows, NVENC) the GPU has drawn the canvas
 *       into ({@link #nextSurface}); nothing is read back at all.</li>
 * </ul>
 * Same encoder settings as the ffmpeg command it replaces (codec, bitrate, BT.709 limited range tags, the codec's own defaults
 * for everything else), into the same video-only .mp4 that the audio is muxed onto afterwards.
 */
final class LibavVideoEncoder implements OpenGLFrameIO.VideoSink {

    private static final Pattern CODEC = Pattern.compile("-c:v\\s+(\\S+)");
    private static final Pattern BITRATE = Pattern.compile("-b:v\\s+(\\d+(?:\\.\\d+)?)([kKmM]?)");

    /**
     * Opens the in-process encoder for this export, or returns null when it can't be (the caller keeps the ffmpeg process):
     * libraries missing, a software codec (libx264), or the hardware encoder refusing to open. {@code surfaces}: take
     * buffers in GPU memory instead of NV12 bytes (zero copy).
     */
    static LibavVideoEncoder open(String path, int width, int height, int fps, String encoderArgs, boolean surfaces) {
        if ("0".equals(System.getenv("DOUBLECLIPS_LIBAV_ENCODE")) || !LibavFrameSource.available()) return null;
        Matcher c = CODEC.matcher(encoderArgs);
        if (!c.find()) return null;
        String codec = c.group(1);
        if (!codec.startsWith("h264_") && !codec.startsWith("hevc_")) return null;     // software encoders aren't in this build
        if (surfaces && WinVideo.active() && !codec.endsWith("_nvenc")) return null;     // the others don't take Direct3D 11 textures in this build
        long bitrate = 0;
        Matcher b = BITRATE.matcher(encoderArgs);
        if (b.find()) {
            double v = Double.parseDouble(b.group(1));
            String unit = b.group(2).toLowerCase(Locale.ROOT);
            bitrate = (long) (v * (unit.equals("m") ? 1_000_000 : unit.equals("k") ? 1_000 : 1));
        }
        try {
            return new LibavVideoEncoder(path, width, height, fps, codec, bitrate, surfaces);
        } catch (IOException | RuntimeException e) {
            System.err.println("LOG In-process encoder " + codec + " unavailable" + (surfaces ? " (zero copy)" : "") + ": " + e.getMessage());
            return null;
        }
    }

    private final int width, height;
    private final String codecName;
    private final boolean surfaces;
    private AVFormatContext format;
    private AVCodecContext codec;
    private AVStream stream;
    private final AVPacket packet = av_packet_alloc();
    private AVBufferRef device, frames;
    private long pts = 0;
    private final StringBuilder errors = new StringBuilder();

    private LibavVideoEncoder(String path, int width, int height, int fps, String codecName, long bitrate, boolean surfaces) throws IOException {
        this.width = width;
        this.height = height;
        this.codecName = codecName;
        this.surfaces = surfaces;
        try {
            AVCodec encoder = avcodec_find_encoder_by_name(codecName);
            if (encoder == null || encoder.isNull()) throw new IOException("this build has no " + codecName);
            AVFormatContext fmt = new AVFormatContext(null);
            check(avformat_alloc_output_context2(fmt, null, (String) null, path), "set up " + path);
            format = fmt;
            codec = avcodec_alloc_context3(encoder);
            codec.width(width).height(height)
                    .time_base(av_make_q(1, fps)).framerate(av_make_q(fps, 1))
                    .color_range(AVCOL_RANGE_MPEG).colorspace(AVCOL_SPC_BT709)
                    .color_primaries(AVCOL_PRI_BT709).color_trc(AVCOL_TRC_BT709);
            if (bitrate > 0) codec.bit_rate(bitrate);
            if ((format.oformat().flags() & AVFMT_GLOBALHEADER) != 0) codec.flags(codec.flags() | AV_CODEC_FLAG_GLOBAL_HEADER);
            if (surfaces && WinVideo.active()) {
                // the same with Direct3D 11: NV12 textures on the device OpenGL shares with, the shader draws into them
                frames = av_hwframe_ctx_alloc(WinVideo.device());
                if (frames == null || frames.isNull()) throw new IOException("no Direct3D 11 frame pool");
                AVHWFramesContext pool = new AVHWFramesContext(frames.data());
                pool.format(AV_PIX_FMT_D3D11).sw_format(AV_PIX_FMT_NV12).width(width).height(height);
                WinVideo.bindFlags(pool, WinVideo.BIND_RENDER_TARGET);
                check(av_hwframe_ctx_init(frames), "set up the Direct3D 11 frame pool");
                codec.pix_fmt(AV_PIX_FMT_D3D11).hw_frames_ctx(av_buffer_ref(frames));
            } else if (surfaces) {
                // VideoToolbox pixel buffers from a pool the encoder knows: the GPU draws into them, the encoder takes them as they are
                device = new AVBufferRef(null);
                check(av_hwdevice_ctx_create(device, AV_HWDEVICE_TYPE_VIDEOTOOLBOX, (String) null, (org.bytedeco.ffmpeg.avutil.AVDictionary) null, 0), "open VideoToolbox");
                frames = av_hwframe_ctx_alloc(device);
                if (frames == null || frames.isNull()) throw new IOException("no VideoToolbox frame pool");
                AVHWFramesContext pool = new AVHWFramesContext(frames.data());
                pool.format(AV_PIX_FMT_VIDEOTOOLBOX).sw_format(AV_PIX_FMT_NV12).width(width).height(height);
                check(av_hwframe_ctx_init(frames), "set up the VideoToolbox frame pool");
                codec.pix_fmt(AV_PIX_FMT_VIDEOTOOLBOX).hw_frames_ctx(av_buffer_ref(frames));
            } else {
                codec.pix_fmt(AV_PIX_FMT_NV12);
            }
            check(avcodec_open2(codec, encoder, (org.bytedeco.ffmpeg.avutil.AVDictionary) null), "open " + codecName);
            stream = avformat_new_stream(format, null);
            if (stream == null || stream.isNull()) throw new IOException("couldn't add the video stream");
            check(avcodec_parameters_from_context(stream.codecpar(), codec), "describe the video stream");
            stream.time_base(codec.time_base());
            AVIOContext io = new AVIOContext(null);
            check(avio_open(io, path, AVIO_FLAG_WRITE), "create " + path);
            format.pb(io);
            check(avformat_write_header(format, (org.bytedeco.ffmpeg.avutil.AVDictionary) null), "write the file header");
        } catch (IOException | RuntimeException e) {
            release();
            throw e;
        }
        System.err.println("LOG Encoding in-process with " + codecName + (surfaces ? " (zero copy: the GPU draws into the encoder's buffers)" : " (NV12 read back from the GPU)"));
    }

    boolean takesSurfaces() {
        return surfaces;
    }

    private static void check(int result, String what) throws IOException {
        if (result < 0) {
            BytePointer text = new BytePointer(256);
            av_strerror(result, text, 256);
            String s = text.getString();
            text.close();
            throw new IOException("Couldn't " + what + ": " + s);
        }
    }

    // ---- encoding (on the writer thread) ------------------------------------------------------------

    /** Sends one frame (null = the end) and writes every packet that comes out. */
    private void encode(AVFrame frame) throws IOException {
        if (frame != null) frame.pts(pts++);
        while (true) {
            int sent = avcodec_send_frame(codec, frame);
            boolean again = sent == AVERROR_EAGAIN();
            if (sent < 0 && !again) check(sent, "encode a frame");
            while (true) {
                int r = avcodec_receive_packet(codec, packet);
                if (r == AVERROR_EAGAIN() || r == AVERROR_EOF()) break;
                check(r, "get an encoded frame");
                // Every frame lasts one tick. VideoToolbox doesn't say so, and the .mp4 then gives the last frame no length: players skip it.
                if (packet.duration() <= 0) packet.duration(1);
                av_packet_rescale_ts(packet, codec.time_base(), stream.time_base());
                packet.stream_index(stream.index());
                check(av_interleaved_write_frame(format, packet), "write the file");
            }
            if (!again) return;                   // sent: done; refused because the output was full: drained, send again
        }
    }

    // ---- NV12 frames (VideoSink) ----------------------------------------------------------------------

    private static final Object END = new Object();
    private final BlockingQueue<ByteBuffer> freeFrames = new LinkedBlockingQueue<>();
    private final BlockingQueue<Object> queued = new LinkedBlockingQueue<>();
    private final Map<ByteBuffer, AVFrame> wrappers = new IdentityHashMap<>();
    private Thread writer;
    private volatile Throwable failure;
    private volatile long encoded;

    @Override
    public void startAsync(int frameBytes, int buffers) {
        if (!surfaces) {
            for (int i = 0; i < buffers; i++) {
                ByteBuffer b = ByteBuffer.allocateDirect(frameBytes).order(ByteOrder.nativeOrder());
                wrappers.put(b, wrap(b));
                freeFrames.add(b);
            }
        }
        writer = new Thread(this::write, "encoder-writer (in-process)");
        writer.setDaemon(true);
        writer.start();
    }

    /** An AVFrame whose planes are the buffer's own memory (NV12: Y, then Cb Cr interleaved; no padding). */
    private AVFrame wrap(ByteBuffer buffer) {
        AVFrame f = av_frame_alloc();
        f.format(AV_PIX_FMT_NV12).width(width).height(height);
        f.color_range(AVCOL_RANGE_MPEG).colorspace(AVCOL_SPC_BT709);
        ByteBuffer y = buffer.duplicate().clear().position(0).slice();
        ByteBuffer uv = buffer.duplicate().clear().position(width * height).slice();
        f.data(0, new BytePointer(y)).linesize(0, width);
        f.data(1, new BytePointer(uv)).linesize(1, ((width + 1) / 2) * 2);
        return f;
    }

    private void write() {
        try {
            while (true) {
                Object item = queued.take();
                if (item == END) {
                    encode(null);
                    return;
                }
                if (item instanceof ByteBuffer) {
                    ByteBuffer buffer = (ByteBuffer) item;
                    try {
                        encode(wrappers.get(buffer));      // the encoder copies a frame it doesn't own: the buffer is free again
                    } finally {
                        freeFrames.add(buffer);
                    }
                } else {
                    Surface surface = (Surface) item;
                    try {
                        encode(surface.frame);              // the encoder keeps its own reference to the pixel buffer
                    } finally {
                        av_frame_free(surface.frame);
                        surfaceSlots.release();
                    }
                }
                encoded++;
            }
        } catch (InterruptedException ignored) {
            // aborted
        } catch (IOException | RuntimeException e) {
            failure = e;
            freeFrames.add(ByteBuffer.allocate(0));        // wakes a waiting acquire()
            surfaceSlots.release(100);                     // ... or nextSurface()
        }
    }

    private void throwIfFailed() throws IOException {
        Throwable t = failure;
        if (t != null) throw new IOException("In-process encoder (" + codecName + ") stopped at frame " + encoded + ": " + t.getMessage(), t);
    }

    @Override
    public ByteBuffer acquire() throws IOException, InterruptedException {
        throwIfFailed();
        ByteBuffer b = freeFrames.take();
        throwIfFailed();
        return b;
    }

    @Override
    public void submit(ByteBuffer frame) throws IOException {
        throwIfFailed();
        queued.add(frame);
    }

    // ---- surfaces (zero copy) ------------------------------------------------------------------

    /** A pixel buffer from the encoder's pool, for the GPU to draw one frame into. */
    static final class Surface {
        final AVFrame frame;
        /** What {@link GlYuv.SurfaceWriter#render} draws into: the IOSurface (macOS) or the AVFrame's address (Windows). */
        final long target;

        Surface(AVFrame frame, long target) {
            this.frame = frame;
            this.target = target;
        }
    }

    /** At most this many surfaces wait for the encoder: a slow encoder makes the loop wait instead of piling up buffers. */
    private final java.util.concurrent.Semaphore surfaceSlots = new java.util.concurrent.Semaphore(6);

    /** The next buffer to draw into; waits while the encoder is behind. */
    Surface nextSurface() throws IOException, InterruptedException {
        throwIfFailed();
        surfaceSlots.acquire();
        throwIfFailed();
        AVFrame f = av_frame_alloc();
        check(av_hwframe_get_buffer(frames, f, 0), "get an encoder buffer");
        if (WinVideo.active()) {
            f.color_range(AVCOL_RANGE_MPEG).colorspace(AVCOL_SPC_BT709);
            return new Surface(f, f.address());
        }
        long pixelBuffer = f.data(3).address();
        long surface = pixelBuffer == 0 ? 0 : MacVideo.ioSurface(pixelBuffer);
        if (surface == 0) {
            av_frame_free(f);
            surfaceSlots.release();
            throw new IOException("the encoder's buffers have no IOSurface");
        }
        f.color_range(AVCOL_RANGE_MPEG).colorspace(AVCOL_SPC_BT709);
        return new Surface(f, surface);
    }

    /** Hands a surface the GPU has FINISHED drawing into to the encoder. */
    void submitSurface(Surface surface) throws IOException {
        throwIfFailed();
        queued.add(surface);
    }

    /** Drops a surface that won't be encoded (a failure path, or the set-up check). */
    void discard(Surface surface) {
        av_frame_free(surface.frame);
        surfaceSlots.release();
    }

    // ---- the end ------------------------------------------------------------------------------------

    @Override
    public void finish() throws IOException, InterruptedException {
        try {
            if (writer != null) {
                queued.add(END);
                writer.join();
            }
            throwIfFailed();
            check(av_write_trailer(format), "finish the file");
        } finally {
            release();
        }
    }

    @Override
    public void abort() {
        if (writer != null) {
            writer.interrupt();
            try {
                writer.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (writer == null || !writer.isAlive()) release();
    }

    @Override
    public String errorTail() {
        Throwable t = failure;
        return t == null ? errors.toString() : t.getMessage();
    }

    private boolean released = false;

    private void release() {
        if (released) return;
        released = true;
        for (Object item; (item = queued.poll()) != null; ) if (item instanceof Surface) av_frame_free(((Surface) item).frame);
        for (AVFrame f : wrappers.values()) av_frame_free(f);
        wrappers.clear();
        av_packet_free(packet);
        if (codec != null) avcodec_free_context(codec);
        if (format != null) {
            if (format.pb() != null && !format.pb().isNull()) avio_closep(format.pb());
            avformat_free_context(format);
        }
        if (frames != null) av_buffer_unref(frames);
        if (device != null) av_buffer_unref(device);
    }
}
