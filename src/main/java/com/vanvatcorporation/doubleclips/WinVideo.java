package com.vanvatcorporation.doubleclips;

import org.bytedeco.ffmpeg.avutil.AVBufferRef;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.ffmpeg.avutil.AVHWDeviceContext;
import org.bytedeco.ffmpeg.avutil.AVHWFramesContext;
import org.bytedeco.javacpp.Pointer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.bytedeco.ffmpeg.global.avutil.*;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.GL_DEVICE_LUID_EXT;
import static org.lwjgl.opengl.GL33.*;
import static org.lwjgl.opengl.WGLNVDXInterop.*;

/**
 * The Windows counterpart of {@link MacVideo}: keeps the frames of an export in GPU memory from the decoder to the encoder, made
 * straight from Java (Direct3D 11 through the FFM API, no native code of our own).
 * <p>
 * Windows' hardware decoders and encoders work on NV12 / P010 Direct3D 11 textures, which OpenGL can't be relied on to read. So the two
 * planes of a frame go through a pair of plain one- and two-channel textures that both APIs share (WGL_NV_DX_interop2, which
 * NVIDIA, AMD and Intel drivers have): one small draw on the GPU per frame and direction, and nothing passes through system
 * memory. FFmpeg's decoders and encoder and this class all use ONE Direct3D device, the one of the graphics card OpenGL runs on.
 * <p>
 * A frame is handed around as the address of an AVFrame of its own ({@link #retain}), which keeps the decoder's texture from being
 * reused. Everything but {@link #retain}, {@link #release} and {@link #device} belongs to the thread of the GL context.
 * {@link #active()} is false until {@link #start} succeeded; the callers then take the CPU path.
 */
final class WinVideo {

    private WinVideo() {}

    // DXGI formats
    private static final int R8 = 61, RG8 = 49, R16 = 56, RG16 = 35, NV12 = 103;
    // D3D11 bind flags
    static final int BIND_SHADER_RESOURCE = 0x8, BIND_RENDER_TARGET = 0x20;
    private static final int DIMENSION_TEXTURE2DARRAY = 5, TRIANGLE_LIST = 4;

    private static final String SHADERS =
            "Texture2DArray<float4> src : register(t0);\n"
            + "float4 vs(uint i : SV_VertexID) : SV_Position { return float4(i == 2 ? 3 : -1, i == 1 ? 3 : -1, 0, 1); }\n"
            + "float4 ps(float4 p : SV_Position) : SV_Target { return src.Load(int4(p.xy, 0, 0)); }\n";

    private static volatile boolean active = false;
    private static AVBufferRef device;                 // FFmpeg's reference to the shared device
    private static MemorySegment d3d, context, vertexShader, pixelShader;
    private static long interop;                       // the wglDXOpenDeviceNV handle
    /** Shared planes of decoded frames by size and depth; the least recently used go past a few. */
    private static final LinkedHashMap<String, Planes> PLANES = new LinkedHashMap<>(8, 0.75f, true);
    private static final int MAX_PLANES = 6;

    static boolean active() {
        return active;
    }

    /** FFmpeg's reference to the shared device (the caller makes its own with av_buffer_ref). */
    static AVBufferRef device() {
        return device;
    }

    /**
     * Sets the bridge up for the GL context that is current on this thread and sends one small picture through it both ways: only a
     * driver that gives back the right pixels is used. Returns {@link #active()}; false on other systems.
     */
    static boolean start() {
        if (active) return true;
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                || "0".equals(System.getenv("DOUBLECLIPS_ZEROCOPY")) || !LibavFrameSource.available()) return false;
        try {
            if (!GL.getCapabilitiesWGL().WGL_NV_DX_interop2) throw new IllegalStateException("the driver has no WGL_NV_DX_interop2");
            openDevice();
            compileShaders();
            selfTest();
            active = true;
            System.err.println("LOG Zero-copy video: Direct3D 11 frames shared with OpenGL");
        } catch (Throwable t) {
            System.err.println("LOG Zero-copy video unavailable: " + t);
            stop();
        }
        return active;
    }

    /** Before the GL context goes. */
    static void stop() {
        active = false;
        for (Planes p : PLANES.values()) p.close();
        PLANES.clear();
        if (interop != 0) wglDXCloseDeviceNV(interop);
        interop = 0;
        release(vertexShader);
        release(pixelShader);
        vertexShader = pixelShader = null;
        d3d = context = null;                          // FFmpeg's device owns both
        if (device != null) av_buffer_unref(device);
        device = null;
    }

    // ---- set-up --------------------------------------------------------------------------------------

    /** The Direct3D device of the card OpenGL draws with: a laptop's other card can't share memory with it. */
    private static void openDevice() {
        long wanted = 0;
        if (GL.getCapabilities().GL_EXT_memory_object_win32) {
            ByteBuffer luid = MemoryUtil.memAlloc(8);
            org.lwjgl.opengl.EXTMemoryObject.glGetUnsignedBytevEXT(GL_DEVICE_LUID_EXT, luid);
            wanted = luid.getLong(0);
            MemoryUtil.memFree(luid);
        }
        for (int adapter = 0; adapter < 4; adapter++) {
            AVBufferRef ref = new AVBufferRef(null);
            if (av_hwdevice_ctx_create(ref, AV_HWDEVICE_TYPE_D3D11VA, String.valueOf(adapter), (org.bytedeco.ffmpeg.avutil.AVDictionary) null, 0) < 0) continue;
            MemorySegment hw = at(new AVHWDeviceContext(ref.data()).hwctx().address(), 16);     // AVD3D11VADeviceContext: device, context
            MemorySegment dev = hw.get(ADDRESS, 0);
            if (wanted == 0 || luidOf(dev) == wanted) {
                long handle = wglDXOpenDeviceNV(dev.address());
                if (handle != 0) {
                    device = ref;
                    d3d = dev;
                    context = hw.get(ADDRESS, 8);
                    interop = handle;
                    return;
                }
            }
            av_buffer_unref(ref);
        }
        throw new IllegalStateException("no Direct3D 11 device on the graphics card OpenGL uses");
    }

    private static long luidOf(MemorySegment dev) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment iid = arena.allocate(16);     // IID_IDXGIDevice {54ec77fa-1377-44e6-8c32-88fd5f44c84c}
            iid.copyFrom(MemorySegment.ofArray(new byte[]{(byte) 0xfa, 0x77, (byte) 0xec, 0x54, 0x77, 0x13, (byte) 0xe6, 0x44,
                    (byte) 0x8c, 0x32, (byte) 0x88, (byte) 0xfd, 0x5f, 0x44, (byte) 0xc8, 0x4c}));
            MemorySegment out = arena.allocate(ADDRESS), description = arena.allocate(304, 8);
            check((int) QUERY.invokeExact(method(dev, 0), dev, iid, out), "QueryInterface(IDXGIDevice)");
            MemorySegment dxgi = out.get(ADDRESS, 0);
            check((int) CALL_P.invokeExact(method(dxgi, 7), dxgi, out), "GetAdapter");
            MemorySegment adapter = out.get(ADDRESS, 0);
            check((int) CALL_P.invokeExact(method(adapter, 8), adapter, description), "GetDesc");
            release(adapter);
            release(dxgi);
            return description.get(JAVA_LONG, 296);     // DXGI_ADAPTER_DESC.AdapterLuid
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    private static void compileShaders() {
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup lib = SymbolLookup.libraryLookup("d3dcompiler_47.dll", Arena.global());      // part of Windows 10 and 11
            // HRESULT D3DCompile(src, size, name, defines, include, entry, target, flags1, flags2, ID3DBlob **code, ID3DBlob **errors)
            MethodHandle compile = LINKER.downcallHandle(lib.find("D3DCompile").orElseThrow(), FunctionDescriptor.of(JAVA_INT,
                    ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS));
            byte[] source = SHADERS.getBytes(StandardCharsets.US_ASCII);
            MemorySegment text = arena.allocate(source.length), out = arena.allocate(ADDRESS);
            text.copyFrom(MemorySegment.ofArray(source));
            for (int i = 0; i < 2; i++) {
                check((int) compile.invokeExact(text, (long) source.length, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL,
                        arena.allocateFrom(i == 0 ? "vs" : "ps"), arena.allocateFrom(i == 0 ? "vs_4_0" : "ps_4_0"), 0, 0, out, MemorySegment.NULL), "D3DCompile");
                MemorySegment blob = out.get(ADDRESS, 0);
                MemorySegment code = (MemorySegment) BLOB_POINTER.invokeExact(method(blob, 3), blob);
                long size = (long) BLOB_SIZE.invokeExact(method(blob, 4), blob);
                // CreateVertexShader / CreatePixelShader(code, size, linkage, out)
                check((int) CREATE_SHADER.invokeExact(method(d3d, i == 0 ? 12 : 15), d3d, code, size, MemorySegment.NULL, out), "create a shader");
                if (i == 0) vertexShader = out.get(ADDRESS, 0);
                else pixelShader = out.get(ADDRESS, 0);
                release(blob);
            }
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** GL colours -> shared planes -> an NV12 texture as the encoder gets it -> cleared shared planes -> read back with GL. */
    private static void selfTest() {
        final int size = 64;
        int oldFbo = glGetInteger(GL_FRAMEBUFFER_BINDING);
        float[] oldClear = new float[4];
        glGetFloatv(GL_COLOR_CLEAR_VALUE, oldClear);
        MemorySegment nv12 = null;
        Planes planes = new Planes(size, size, false);
        int fbo = glGenFramebuffers();
        ByteBuffer pixel = MemoryUtil.memAlloc(4);
        try {
            nv12 = texture(size, size, NV12);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            float[][] wanted = {{0.8f, 0f}, {0.2f, 0.6f}};
            for (int pass = 0; pass < 2; pass++) {
                planes.lock();
                for (int i = 0; i < 2; i++) {
                    planes.attach(i);
                    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("a shared texture can't be drawn into");
                    glClearColor(pass == 0 ? wanted[i][0] : 0f, pass == 0 ? wanted[i][1] : 0f, 0f, 1f);
                    glClear(GL_COLOR_BUFFER_BIT);
                }
                planes.unlock();
                if (pass == 0) draw(planes, nv12, 0, false);
            }
            draw(planes, nv12, 0, true);
            planes.lock();
            for (int i = 0; i < 2; i++) {
                planes.attach(i);
                glReadPixels(size / 2 >> i, size / 2 >> i, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
                for (int c = 0; c <= i; c++) {
                    if (Math.abs((pixel.get(c) & 0xFF) - wanted[i][c] * 255f) > 2f) {
                        throw new IllegalStateException("shared textures give back wrong pixels (plane " + i + ": " + (pixel.get(c) & 0xFF) + ")");
                    }
                }
            }
            planes.unlock();
            int error = glGetError();
            if (error != GL_NO_ERROR) throw new IllegalStateException("GL error " + error);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, oldFbo);
            glDeleteFramebuffers(fbo);
            glClearColor(oldClear[0], oldClear[1], oldClear[2], oldClear[3]);
            MemoryUtil.memFree(pixel);
            planes.close();
            release(nv12);
        }
    }

    // ---- frames --------------------------------------------------------------------------------------

    private static AVFrame frame(long at) {
        return new AVFrame(new Pointer() {{ address = at; }});
    }

    /** One more reference to the picture of {@code frame} (an AVFrame's address); the texture isn't copied. Any thread. */
    static long retain(long frame) {
        AVFrame copy = av_frame_clone(frame(frame));
        if (copy == null || copy.isNull()) throw new IllegalStateException("out of memory");
        return copy.address();
    }

    static void release(long frame) {
        if (frame != 0) av_frame_free(frame(frame));
    }

    /** Is this a decoded frame {@link #open} can take (a texture of the shared device the GPU may read, 4:2:0 in 8 or 10 bit)? */
    static boolean supported(AVFrame frame) {
        if (!active || frame.format() != AV_PIX_FMT_D3D11 || frame.hw_frames_ctx() == null) return false;
        AVHWFramesContext pool = new AVHWFramesContext(frame.hw_frames_ctx().data());
        return (pool.sw_format() == AV_PIX_FMT_NV12 || pool.sw_format() == AV_PIX_FMT_P010)
                && (bindFlags(pool, 0) & BIND_SHADER_RESOURCE) != 0;
    }

    /** Adds to the bind flags of the textures a frame pool makes (before av_hwframe_ctx_init) and returns them all. */
    static int bindFlags(AVHWFramesContext pool, int add) {
        MemorySegment hw = at(pool.hwctx().address(), 16);                  // AVD3D11VAFramesContext: texture, BindFlags, MiscFlags
        int flags = hw.get(JAVA_INT, 8) | add;
        if (add != 0) hw.set(JAVA_INT, 8, flags);
        return flags;
    }

    /** A decoded frame as two GL textures (GL_TEXTURE_RECTANGLE: Y, then CbCr), locked for GL until {@link Planes#unlock}. */
    static Planes open(long frameAddress) {
        AVFrame frame = frame(frameAddress);
        boolean tenBit = new AVHWFramesContext(frame.hw_frames_ctx().data()).sw_format() == AV_PIX_FMT_P010;
        int w = frame.width(), h = frame.height();
        String key = w + "x" + h + (tenBit ? "/10" : "");
        Planes planes = PLANES.get(key);
        if (planes == null) {
            planes = new Planes(w, h, tenBit);
            PLANES.put(key, planes);
            if (PLANES.size() > MAX_PLANES) {
                Iterator<Planes> oldest = PLANES.values().iterator();
                oldest.next().close();
                oldest.remove();
            }
        }
        planes.fullRange = frame.color_range() == AVCOL_RANGE_JPEG;
        draw(planes, MemorySegment.ofAddress(frame.data(0).address()), slice(frame), true);
        planes.lock();
        return planes;
    }

    /** Writes the planes (not locked) into the NV12 texture of an encoder's frame. The encoder waits for the GPU by itself. */
    static void write(Planes planes, long frameAddress) {
        AVFrame frame = frame(frameAddress);
        draw(planes, MemorySegment.ofAddress(frame.data(0).address()), slice(frame), false);
    }

    /** The index in the texture array is stored as the second "pointer" of the frame; the first slice is a null one. */
    private static int slice(AVFrame frame) {
        Pointer p = frame.data(1);
        return p == null ? 0 : (int) p.address();
    }

    /** The Y and CbCr planes of a 4:2:0 picture as two textures that Direct3D and OpenGL share. */
    static final class Planes {
        final int width, height;
        final boolean tenBit;
        boolean fullRange;
        final int[] textures = new int[2];                                  // GL
        private final MemorySegment[] shared = new MemorySegment[2], readable = new MemorySegment[2], drawable = new MemorySegment[2];
        private final PointerBuffer handles = MemoryUtil.memCallocPointer(2);
        private boolean locked;

        Planes(int width, int height, boolean tenBit) {
            this.width = width;
            this.height = height;
            this.tenBit = tenBit;
            try {
                for (int i = 0; i < 2; i++) {
                    shared[i] = texture(width(i), height(i), format(i));
                    readable[i] = view(shared[i], format(i), 0, true);
                    drawable[i] = view(shared[i], format(i), 0, false);
                    textures[i] = glGenTextures();
                    long handle = wglDXRegisterObjectNV(interop, shared[i].address(), textures[i], GL_TEXTURE_RECTANGLE, WGL_ACCESS_READ_WRITE_NV);
                    if (handle == 0) throw new IllegalStateException("the driver won't share a " + width(i) + "x" + height(i) + " texture");
                    handles.put(i, handle);
                }
                lock();
                int old = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
                for (int texture : textures) {
                    glBindTexture(GL_TEXTURE_RECTANGLE, texture);
                    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                }
                glBindTexture(GL_TEXTURE_RECTANGLE, old);
                unlock();
            } catch (RuntimeException e) {
                close();
                throw e;
            }
        }

        int width(int plane) { return plane == 0 ? width : (width + 1) / 2; }

        int height(int plane) { return plane == 0 ? height : (height + 1) / 2; }

        private int format(int plane) { return tenBit ? (plane == 0 ? R16 : RG16) : (plane == 0 ? R8 : RG8); }

        /** Makes a plane the colour attachment of the bound framebuffer (only while locked). */
        void attach(int plane) {
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_RECTANGLE, textures[plane], 0);
        }

        /** OpenGL may use the textures from here to {@link #unlock}; what Direct3D drew before is finished first. */
        void lock() {
            if (!wglDXLockObjectsNV(interop, handles)) throw new IllegalStateException("couldn't lock the shared textures");
            locked = true;
        }

        void unlock() {
            if (!locked) return;
            locked = false;
            if (!wglDXUnlockObjectsNV(interop, handles)) throw new IllegalStateException("couldn't unlock the shared textures");
        }

        void close() {
            if (locked) wglDXUnlockObjectsNV(interop, handles);
            locked = false;
            for (int i = 0; i < 2; i++) {
                if (handles.get(i) != 0) wglDXUnregisterObjectNV(interop, handles.get(i));
                if (textures[i] != 0) glDeleteTextures(textures[i]);
                WinVideo.release(readable[i]);
                WinVideo.release(drawable[i]);
                WinVideo.release(shared[i]);
            }
            MemoryUtil.memFree(handles);
        }
    }

    // ---- Direct3D ------------------------------------------------------------------------------------

    private static final Linker LINKER = Linker.nativeLinker();

    /** A COM method's handle: the first argument is the function (from {@link #method}), the second the object. */
    private static MethodHandle com(boolean returns, MemoryLayout... arguments) {
        MemoryLayout[] all = new MemoryLayout[arguments.length + 1];
        all[0] = ADDRESS;
        System.arraycopy(arguments, 0, all, 1, arguments.length);
        return LINKER.downcallHandle(returns ? FunctionDescriptor.of(JAVA_INT, all) : FunctionDescriptor.ofVoid(all));
    }

    private static final MethodHandle
            RELEASE = com(true),
            QUERY = com(true, ADDRESS, ADDRESS),
            CALL_P = com(true, ADDRESS),
            CREATE = com(true, ADDRESS, ADDRESS, ADDRESS),
            CREATE_SHADER = com(true, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS),
            BLOB_POINTER = LINKER.downcallHandle(FunctionDescriptor.of(ADDRESS, ADDRESS)),
            BLOB_SIZE = LINKER.downcallHandle(FunctionDescriptor.of(JAVA_LONG, ADDRESS)),
            SET_SHADER = com(false, ADDRESS, ADDRESS, JAVA_INT),
            SET_INT = com(false, JAVA_INT),
            SET_ARRAY = com(false, JAVA_INT, ADDRESS),
            SET_TARGETS = com(false, JAVA_INT, ADDRESS, ADDRESS),
            SET_RESOURCES = com(false, JAVA_INT, JAVA_INT, ADDRESS),
            DRAW = com(false, JAVA_INT, JAVA_INT);

    private static MemorySegment at(long address, long bytes) {
        return MemorySegment.ofAddress(address).reinterpret(bytes);
    }

    /** Function {@code index} of a COM object's table (its place in d3d11.h / dxgi.h, the inherited ones first). */
    private static MemorySegment method(MemorySegment object, int index) {
        long table = at(object.address(), 8).get(JAVA_LONG, 0);
        return MemorySegment.ofAddress(at(table, (index + 1) * 8L).getAtIndex(JAVA_LONG, index));
    }

    private static void check(int result, String what) {
        if (result < 0) throw new IllegalStateException(what + " failed (0x" + Integer.toHexString(result) + ")");
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException) return (RuntimeException) t;
        if (t instanceof Error) throw (Error) t;
        return new IllegalStateException(t);
    }

    private static void release(MemorySegment object) {
        if (object == null || object.address() == 0) return;
        try {
            int left = (int) RELEASE.invokeExact(method(object, 2), object);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    private static MemorySegment texture(int width, int height, int format) {
        try (Arena arena = Arena.ofConfined()) {
            // D3D11_TEXTURE2D_DESC: size, mip levels, array size, format, sample count + quality, usage, bind, CPU access, misc
            MemorySegment description = arena.allocateFrom(JAVA_INT, width, height, 1, 1, format, 1, 0, 0, BIND_SHADER_RESOURCE | BIND_RENDER_TARGET, 0, 0);
            MemorySegment out = arena.allocate(ADDRESS);
            check((int) CREATE.invokeExact(method(d3d, 5), d3d, description, MemorySegment.NULL, out), "CreateTexture2D");
            return out.get(ADDRESS, 0);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** One slice of a texture for the shader to read, or to draw into. For NV12 / P010 the format picks the plane. */
    private static MemorySegment view(MemorySegment texture, int format, int slice, boolean read) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment description = read
                    ? arena.allocateFrom(JAVA_INT, format, DIMENSION_TEXTURE2DARRAY, 0, 1, slice, 1)       // first mip, mips, first slice, slices
                    : arena.allocateFrom(JAVA_INT, format, DIMENSION_TEXTURE2DARRAY, 0, slice, 1);         // mip, first slice, slices
            MemorySegment out = arena.allocate(ADDRESS);
            check((int) CREATE.invokeExact(method(d3d, read ? 7 : 9), d3d, texture, description, out), read ? "CreateShaderResourceView" : "CreateRenderTargetView");
            return out.get(ADDRESS, 0);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * Copies both planes between {@code planes} and slice {@code slice} of the 4:2:0 {@code texture}, pixel for pixel. The views of
     * the texture live only for this draw: a cached one would keep a closed clip's textures in memory.
     */
    private static void draw(Planes planes, MemorySegment texture, int slice, boolean fromTexture) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment one = arena.allocate(ADDRESS), none = arena.allocate(ADDRESS);
            SET_SHADER.invokeExact(method(context, 11), context, vertexShader, MemorySegment.NULL, 0);
            SET_SHADER.invokeExact(method(context, 9), context, pixelShader, MemorySegment.NULL, 0);
            SET_INT.invokeExact(method(context, 24), context, TRIANGLE_LIST);
            for (int i = 0; i < 2; i++) {
                MemorySegment view = view(texture, planes.format(i), slice, fromTexture);
                try {
                    // D3D11_VIEWPORT: x, y, width, height, min and max depth
                    MemorySegment viewport = arena.allocateFrom(JAVA_FLOAT, 0f, 0f, planes.width(i), planes.height(i), 0f, 1f);
                    SET_ARRAY.invokeExact(method(context, 44), context, 1, viewport);
                    one.set(ADDRESS, 0, fromTexture ? planes.drawable[i] : view);
                    SET_TARGETS.invokeExact(method(context, 33), context, 1, one, MemorySegment.NULL);
                    one.set(ADDRESS, 0, fromTexture ? view : planes.readable[i]);
                    SET_RESOURCES.invokeExact(method(context, 8), context, 0, 1, one);
                    DRAW.invokeExact(method(context, 13), context, 3, 0);
                    SET_RESOURCES.invokeExact(method(context, 8), context, 0, 1, none);      // or the next draw into it is refused
                    SET_TARGETS.invokeExact(method(context, 33), context, 1, none, MemorySegment.NULL);
                } finally {
                    release(view);
                }
            }
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }
}
