package com.vanvatcorporation.doubleclips;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL33.*;

/**
 * The GPU half of {@link YuvFrames}: YUV 4:2:0 frames become RGBA textures on the GPU, and the finished canvas becomes YUV 4:2:0
 * on the GPU before it is read back for the encoder. Both used to be done per pixel on the CPU by ffmpeg (and the canvas had to be
 * flipped by ffmpeg too). Must only be used on the thread that owns the current GL context (one per worker process).
 */
final class GlYuv {

    private GlYuv() {}

    private static final String VERTEX =
            "#version 330 core\n" +
            "void main() {\n" +
            "    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);\n" +   // one triangle over the target
            "    gl_Position = vec4(p, 0.0, 1.0);\n" +
            "}\n";

    /** YUV 4:2:0 limited range -> RGB, the same formula ffmpeg's swscale uses (Kr / Kb of the source's matrix). */
    private static final String TO_RGB =
            "#version 330 core\n" +
            "uniform sampler2D uY, uU, uV;\n" +
            "uniform vec2 uK;\n" +             // Kr, Kb
            "uniform ivec3 uTx, uTy;\n" +      // oriented pixel -> stored pixel (YuvFrames.Info.transform)
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "    ivec2 o = ivec2(gl_FragCoord.xy);\n" +
            "    ivec2 p = ivec2(uTx.x * o.x + uTx.y * o.y + uTx.z, uTy.x * o.x + uTy.y * o.y + uTy.z);\n" +
            "    ivec2 c = p / 2;\n" +              // each chroma sample covers its 2 x 2 pixels, as ffmpeg's yuv420p -> rgba does
            "    float y = (texelFetch(uY, p, 0).r * 255.0 - 16.0) / 219.0;\n" +
            "    float cb = (texelFetch(uU, c, 0).r * 255.0 - 128.0) / 224.0;\n" +
            "    float cr = (texelFetch(uV, c, 0).r * 255.0 - 128.0) / 224.0;\n" +
            "    float kr = uK.x, kb = uK.y, kg = 1.0 - kr - kb;\n" +
            "    float r = y + 2.0 * (1.0 - kr) * cr;\n" +
            "    float b = y + 2.0 * (1.0 - kb) * cb;\n" +
            "    float g = (y - kr * r - kb * b) / kg;\n" +
            "    fragColor = vec4(clamp(vec3(r, g, b), 0.0, 1.0), 1.0);\n" +
            "}\n";

    /**
     * Zero copy (macOS): the two planes of a VideoToolbox frame (IOSurface, Y then interleaved CbCr, 8 or 10 bit) straight from GPU
     * memory, scaled to the clip's size, converted and turned upright in one pass. Shrinking takes up to 4 x 4 bilinear taps per
     * pixel (a 4K frame drawn at 1080p averages its pixels instead of skipping them).
     */
    private static final String SURFACE_TO_RGB =
            "#version 330 core\n" +
            "uniform sampler2DRect uY, uUV;\n" +
            "uniform vec2 uSrc;\n" +          // luma size of the surface
            "uniform vec2 uOut;\n" +          // the clip's (upright) size
            "uniform vec3 uNx, uNy;\n" +      // upright 0..1 -> stored 0..1
            "uniform vec4 uLevels;\n" +       // code scale, Y offset, Y range, C offset
            "uniform float uCRange;\n" +
            "uniform vec2 uK;\n" +            // Kr, Kb
            "uniform int uTaps;\n" +
            "uniform bool uExactChroma;\n" +  // unscaled: each pixel takes the chroma sample it was stored with
            "out vec4 fragColor;\n" +
            "vec3 rgbAt(vec2 n) {\n" +
            "    vec2 s = vec2(dot(vec3(n, 1.0), uNx), dot(vec3(n, 1.0), uNy)) * uSrc;\n" +
            "    float y = (texture(uY, s).r * uLevels.x - uLevels.y) / uLevels.z;\n" +
            // a chroma sample is centred on its 2 x 2 pixels, as ffmpeg's own conversion places it
            "    vec2 c = (texture(uUV, uExactChroma ? floor(s * 0.5) + 0.5 : s * 0.5).rg * uLevels.x - uLevels.w) / uCRange;\n" +
            "    float kr = uK.x, kb = uK.y, kg = 1.0 - kr - kb;\n" +
            "    float r = y + 2.0 * (1.0 - kr) * c.y;\n" +
            "    float b = y + 2.0 * (1.0 - kb) * c.x;\n" +
            "    float g = (y - kr * r - kb * b) / kg;\n" +
            "    return vec3(r, g, b);\n" +
            "}\n" +
            "void main() {\n" +
            "    vec3 sum = vec3(0.0);\n" +
            "    vec2 base = floor(gl_FragCoord.xy);\n" +
            "    for (int j = 0; j < uTaps; j++)\n" +
            "        for (int i = 0; i < uTaps; i++)\n" +
            "            sum += clamp(rgbAt((base + (vec2(i, j) + 0.5) / float(uTaps)) / uOut), 0.0, 1.0);\n" +
            "    fragColor = vec4(sum / float(uTaps * uTaps), 1.0);\n" +
            "}\n";

    /**
     * Canvas -> one plane of YUV 4:2:0, BT.709 limited range, top row first (the canvas texture is bottom-up, glReadPixels reads
     * bottom-up: the flip happens here). A chroma sample is the average of its 2 x 2 pixels (one bilinear tap on their shared corner).
     */
    private static final String TO_YUV =
            "#version 330 core\n" +
            "uniform sampler2D uSrc;\n" +
            "uniform vec2 uSrcSize;\n" +
            "uniform int uPlane;\n" +          // 0 = Y, 1 = U (Cb), 2 = V (Cr), 3 = U and V together (NV12's second plane)
            "out vec4 fragColor;\n" +
            "const vec3 K = vec3(0.2126, 0.7152, 0.0722);\n" +
            "void main() {\n" +
            "    vec2 p = uPlane == 0 ? gl_FragCoord.xy : floor(gl_FragCoord.xy) * 2.0 + 1.0;\n" +
            "    vec2 src = vec2(p.x, uSrcSize.y - p.y) / uSrcSize;\n" +
            "    vec3 rgb = clamp(texture(uSrc, src).rgb, 0.0, 1.0);\n" +
            "    float y = dot(rgb, K);\n" +
            "    float cb = 128.0 + 224.0 * (rgb.b - y) / 1.8556;\n" +
            "    float cr = 128.0 + 224.0 * (rgb.r - y) / 1.5748;\n" +
            "    if (uPlane == 0) fragColor = vec4((16.0 + 219.0 * y) / 255.0, 0.0, 0.0, 1.0);\n" +
            "    else if (uPlane == 1) fragColor = vec4(cb / 255.0, 0.0, 0.0, 1.0);\n" +
            "    else if (uPlane == 2) fragColor = vec4(cr / 255.0, 0.0, 0.0, 1.0);\n" +
            "    else fragColor = vec4(cb / 255.0, cr / 255.0, 0.0, 1.0);\n" +
            "}\n";

    // ---- shared GL objects (one context per process) ------------------------------------------------

    private static int toRgbProgram = 0, uY, uU, uV, uK, uTx, uTy;
    private static int toYuvProgram = 0, uSrc, uSrcSize, uPlane;
    private static int surfaceProgram = 0, suY, suUV, suSrc, suOut, suNx, suNy, suLevels, suCRange, suK, suTaps, suExactChroma;
    private static int surfaceY = 0, surfaceUV = 0;
    private static int emptyVao = 0, uploadFbo = 0;
    /** Plane textures per frame size (several clips of different sizes play at once): Y, U, V. The oldest go past a few sizes. */
    private static final java.util.LinkedHashMap<Long, int[]> PLANES = new java.util.LinkedHashMap<>(8, 0.75f, true);
    private static final int MAX_PLANE_SETS = 6;
    private static boolean broken = false;

    private static int program(String fragment) {
        int vs = compile(GL_VERTEX_SHADER, VERTEX), fs = compile(GL_FRAGMENT_SHADER, fragment);
        int prog = glCreateProgram();
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        glLinkProgram(prog);
        glDeleteShader(vs);
        glDeleteShader(fs);
        if (glGetProgrami(prog, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(prog);
            glDeleteProgram(prog);
            throw new RuntimeException("YUV program link failed: " + log);
        }
        return prog;
    }

    private static int compile(int type, String src) {
        int s = glCreateShader(type);
        glShaderSource(s, src);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == GL_FALSE) {
            String log = glGetShaderInfoLog(s);
            glDeleteShader(s);
            throw new RuntimeException("YUV shader compile failed: " + log);
        }
        return s;
    }

    private static int planeTextureRG(int w, int h) {
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RG8, w, h, 0, GL_RG, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    private static int planeTexture(int w, int h) {
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, w, h, 0, GL_RED, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    /** The state a pass changes, put back afterwards so callers (compositor, optical flow) see nothing. */
    private static final class Saved {
        final int drawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), readFbo = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        final int program = glGetInteger(GL_CURRENT_PROGRAM), vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        final int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        final int[] textures = new int[3];
        final int[] rectangles = new int[2];
        final int[] viewport = new int[4];
        final boolean blend = glIsEnabled(GL_BLEND), scissor = glIsEnabled(GL_SCISSOR_TEST);
        final int packBuffer = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING), unpackBuffer = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);

        Saved() {
            glGetIntegerv(GL_VIEWPORT, viewport);
            for (int i = 0; i < 3; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                textures[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
                if (i < 2) rectangles[i] = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
            }
        }

        void restore() {
            for (int i = 0; i < 3; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                glBindTexture(GL_TEXTURE_2D, textures[i]);
                if (i < 2) glBindTexture(GL_TEXTURE_RECTANGLE, rectangles[i]);
            }
            glActiveTexture(activeTexture);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
            glUseProgram(program);
            glBindVertexArray(vao);
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            if (blend) glEnable(GL_BLEND); else glDisable(GL_BLEND);
            if (scissor) glEnable(GL_SCISSOR_TEST); else glDisable(GL_SCISSOR_TEST);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        }
    }

    // ---- frames in --------------------------------------------------------------------------------

    /**
     * When {@code frame} is a YUV frame (see {@link YuvFrames}), makes {@code target} (an RGBA texture of the oriented size) hold it
     * as RGB and returns true. Returns false for an RGBA frame (the caller uploads it as before) or when this GPU can't do the
     * pass, in which case the frame is drawn as grey: never expected on a GL 3.3 driver.
     */
    static boolean upload(int target, ByteBuffer frame) {
        YuvFrames.Info info = YuvFrames.info(frame);
        if (info == null) return false;
        long pixelBuffer = GpuFrames.get(frame);
        if (pixelBuffer != 0) {
            uploadSurface(target, pixelBuffer, info);
            return true;
        }
        if (broken) return true;
        Saved saved = new Saved();
        try {
            if (toRgbProgram == 0) {
                toRgbProgram = program(TO_RGB);
                uY = glGetUniformLocation(toRgbProgram, "uY");
                uU = glGetUniformLocation(toRgbProgram, "uU");
                uV = glGetUniformLocation(toRgbProgram, "uV");
                uK = glGetUniformLocation(toRgbProgram, "uK");
                uTx = glGetUniformLocation(toRgbProgram, "uTx");
                uTy = glGetUniformLocation(toRgbProgram, "uTy");
            }
            if (emptyVao == 0) emptyVao = glGenVertexArrays();
            if (uploadFbo == 0) uploadFbo = glGenFramebuffers();
            int w = info.width, h = info.height, cw = info.chromaWidth(), ch = info.chromaHeight();
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);       // no pixel buffer may feed the uploads below
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
            glActiveTexture(GL_TEXTURE0);
            long key = ((long) w << 32) | (h & 0xFFFFFFFFL);
            int[] planes = PLANES.get(key);
            if (planes == null) {
                planes = new int[]{planeTexture(w, h), planeTexture(cw, ch), planeTexture(cw, ch)};
                PLANES.put(key, planes);
                if (PLANES.size() > MAX_PLANE_SETS) {
                    java.util.Iterator<int[]> oldest = PLANES.values().iterator();
                    int[] gone = oldest.next();
                    oldest.remove();
                    for (int t : gone) glDeleteTextures(t);
                }
            }

            ByteBuffer view = frame.duplicate();
            int[] offsets = {0, info.lumaBytes(), info.lumaBytes() + info.chromaBytes()};
            int[] sizes = {info.lumaBytes(), info.chromaBytes(), info.chromaBytes()};
            for (int i = 0; i < 3; i++) {
                view.limit(offsets[i] + sizes[i]).position(offsets[i]);
                glActiveTexture(GL_TEXTURE0 + i);
                glBindTexture(GL_TEXTURE_2D, planes[i]);
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, i == 0 ? w : cw, i == 0 ? h : ch, GL_RED, GL_UNSIGNED_BYTE, view.slice());
            }

            glBindFramebuffer(GL_FRAMEBUFFER, uploadFbo);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
            glViewport(0, 0, info.outWidth, info.outHeight);
            glDisable(GL_BLEND);
            glDisable(GL_SCISSOR_TEST);
            glUseProgram(toRgbProgram);
            glUniform1i(uY, 0);
            glUniform1i(uU, 1);
            glUniform1i(uV, 2);
            glUniform2f(uK, (float) info.matrix.kr, (float) info.matrix.kb);
            int[] t = info.transform;
            glUniform3i(uTx, t[0], t[1], t[2]);
            glUniform3i(uTy, t[3], t[4], t[5]);
            glBindVertexArray(emptyVao);
            GlTrace.pass("YUV planes -> RGB (CPU-decoded frame)");
            glDrawArrays(GL_TRIANGLES, 0, 3);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, 0, 0);
        } catch (RuntimeException e) {
            broken = true;
            System.err.println("LOG YUV upload unavailable on this GPU: " + e.getMessage());
        } finally {
            saved.restore();
        }
        return true;
    }

    /** A GPU frame (macOS: VideoToolbox, Windows: Direct3D 11; see GpuFrames) into {@code target}, the clip's upright RGBA texture. */
    private static void uploadSurface(int target, long pixelBuffer, YuvFrames.Info info) {
        Saved saved = new Saved();
        WinVideo.Planes shared = null;
        try {
            if (surfaceProgram == 0) {
                surfaceProgram = program(SURFACE_TO_RGB);
                suY = glGetUniformLocation(surfaceProgram, "uY");
                suUV = glGetUniformLocation(surfaceProgram, "uUV");
                suSrc = glGetUniformLocation(surfaceProgram, "uSrc");
                suOut = glGetUniformLocation(surfaceProgram, "uOut");
                suNx = glGetUniformLocation(surfaceProgram, "uNx");
                suNy = glGetUniformLocation(surfaceProgram, "uNy");
                suLevels = glGetUniformLocation(surfaceProgram, "uLevels");
                suCRange = glGetUniformLocation(surfaceProgram, "uCRange");
                suK = glGetUniformLocation(surfaceProgram, "uK");
                suTaps = glGetUniformLocation(surfaceProgram, "uTaps");
                suExactChroma = glGetUniformLocation(surfaceProgram, "uExactChroma");
                surfaceY = rectangleTexture();
                surfaceUV = rectangleTexture();
            }
            if (emptyVao == 0) emptyVao = glGenVertexArrays();
            if (uploadFbo == 0) uploadFbo = glGenFramebuffers();

            boolean tenBit, full;
            int w, h;
            if (WinVideo.active()) {
                shared = WinVideo.open(pixelBuffer);
                tenBit = shared.tenBit;
                full = shared.fullRange;
                w = shared.width;
                h = shared.height;
                for (int i = 0; i < 2; i++) {
                    glActiveTexture(GL_TEXTURE0 + i);
                    glBindTexture(GL_TEXTURE_RECTANGLE, shared.textures[i]);
                }
            } else {
                int format = MacVideo.pixelFormat(pixelBuffer);
                tenBit = format == MacVideo.FMT_X420 || format == MacVideo.FMT_XF20;
                full = format == MacVideo.FMT_420F || format == MacVideo.FMT_XF20;
                w = MacVideo.width(pixelBuffer);
                h = MacVideo.height(pixelBuffer);
                long surface = MacVideo.ioSurface(pixelBuffer);
                if (surface == 0 || w <= 0 || h <= 0) throw new RuntimeException("the frame has no IOSurface");

                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
                int type = tenBit ? GL_UNSIGNED_SHORT : GL_UNSIGNED_BYTE;
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_RECTANGLE, surfaceY);
                int e = MacVideo.texImageIOSurface(GL_TEXTURE_RECTANGLE, tenBit ? GL_R16 : GL_R8, w, h, GL_RED, type, surface, 0);
                glActiveTexture(GL_TEXTURE1);
                glBindTexture(GL_TEXTURE_RECTANGLE, surfaceUV);
                if (e == 0) e = MacVideo.texImageIOSurface(GL_TEXTURE_RECTANGLE, tenBit ? GL_RG16 : GL_RG8, (w + 1) / 2, (h + 1) / 2, GL_RG, type, surface, 1);
                if (e != 0) {
                    GpuFrames.disable("CGLTexImageIOSurface2D error " + e);
                    return;
                }
            }

            glBindFramebuffer(GL_FRAMEBUFFER, uploadFbo);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
            glViewport(0, 0, info.outWidth, info.outHeight);
            glDisable(GL_BLEND);
            glDisable(GL_SCISSOR_TEST);
            glUseProgram(surfaceProgram);
            glUniform1i(suY, 0);
            glUniform1i(suUV, 1);
            glUniform2f(suSrc, w, h);
            glUniform2f(suOut, info.outWidth, info.outHeight);
            // the integer orientation of YuvFrames.Info, on 0..1 coordinates (an offset "size - 1" becomes 1)
            int[] t = info.transform;
            glUniform3f(suNx, t[0], t[1], t[2] != 0 ? 1f : 0f);
            glUniform3f(suNy, t[3], t[4], t[5] != 0 ? 1f : 0f);
            // the codes as numbers: 8 bit = 0..255; 10 bit lives in the high bits of 16 (a texel of 1.0 = 65535 / 64)
            float scale = tenBit ? 65535f / 64f : 255f;
            if (tenBit) {
                if (full) { glUniform4f(suLevels, scale, 0f, 1023f, 512f); glUniform1f(suCRange, 1023f); }
                else { glUniform4f(suLevels, scale, 64f, 876f, 512f); glUniform1f(suCRange, 896f); }
            } else {
                if (full) { glUniform4f(suLevels, scale, 0f, 255f, 128f); glUniform1f(suCRange, 255f); }
                else { glUniform4f(suLevels, scale, 16f, 219f, 128f); glUniform1f(suCRange, 224f); }
            }
            glUniform2f(suK, (float) info.matrix.kr, (float) info.matrix.kb);
            boolean quarter = t[0] == 0;
            double ratio = Math.max((quarter ? h : w) / (double) info.outWidth, (quarter ? w : h) / (double) info.outHeight);
            glUniform1i(suTaps, (int) Math.max(1, Math.min(4, Math.ceil(ratio - 0.01))));
            // Blending neighbouring chroma samples softens colour edges with every export; an unscaled frame doesn't need it (the CPU
            // path doesn't either). macOS keeps the blending it has always had.
            boolean unscaled = (quarter ? h : w) == info.outWidth && (quarter ? w : h) == info.outHeight;
            glUniform1i(suExactChroma, shared != null && unscaled ? 1 : 0);
            glBindVertexArray(emptyVao);
            GlTrace.pass("GPU frame -> RGB (zero-copy frame)");
            glDrawArrays(GL_TRIANGLES, 0, 3);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, 0, 0);
            if (shared != null) shared.unlock();
        } catch (RuntimeException e) {
            // Windows checked its bridge before the first frame (WinVideo.start): this is a lost graphics card, not a missing
            // feature. The export stops with the reason rather than going on with wrong pictures.
            if (WinVideo.active()) throw new IllegalStateException("The graphics card stopped sharing video frames: " + e.getMessage(), e);
            GpuFrames.disable(e.toString());
        } finally {
            saved.restore();
        }
    }

    private static int rectangleTexture() {
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_RECTANGLE, tex);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindTexture(GL_TEXTURE_RECTANGLE, 0);
        return tex;
    }

    // ---- canvas out --------------------------------------------------------------------------------

    /**
     * Reads the canvas back as yuv420p (BT.709, limited range, top row first) through two pixel buffers: {@link #submit} queues
     * the conversion and the read and returns at once; {@link #collect} hands over the OLDEST queued frame, waiting only if the
     * GPU hasn't finished it. So the GPU draws frame N + 1 while frame N is copied out and encoded.
     */
    static final class Reader {
        private final int width, height, cw, ch, bytes;
        /** NV12 (Y, then Cb Cr interleaved: what every hardware encoder takes) instead of yuv420p (three planes). */
        private final boolean nv12;
        private final int planes;
        private final int[] planeTex = new int[3], planeFbo = new int[3];
        private final int[] pbo = new int[2];
        private final long[] fence = new long[2];
        private int next = 0, pending = 0;

        Reader(int width, int height) {
            this(width, height, false);
        }

        Reader(int width, int height, boolean nv12) {
            if (toYuvProgram == 0) {
                toYuvProgram = program(TO_YUV);
                uSrc = glGetUniformLocation(toYuvProgram, "uSrc");
                uSrcSize = glGetUniformLocation(toYuvProgram, "uSrcSize");
                uPlane = glGetUniformLocation(toYuvProgram, "uPlane");
            }
            if (emptyVao == 0) emptyVao = glGenVertexArrays();
            this.width = width;
            this.height = height;
            this.cw = (width + 1) / 2;
            this.ch = (height + 1) / 2;
            this.bytes = YuvFrames.frameBytes(width, height);      // the same size either way
            this.nv12 = nv12;
            this.planes = nv12 ? 2 : 3;
            Saved saved = new Saved();
            try {
                for (int i = 0; i < planes; i++) {
                    planeTex[i] = nv12 && i == 1 ? planeTextureRG(cw, ch) : planeTexture(i == 0 ? width : cw, i == 0 ? height : ch);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                    planeFbo[i] = glGenFramebuffers();
                    glBindFramebuffer(GL_FRAMEBUFFER, planeFbo[i]);
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, planeTex[i], 0);
                    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                        throw new RuntimeException("YUV plane framebuffer incomplete");
                    }
                }
                for (int i = 0; i < 2; i++) {
                    pbo[i] = glGenBuffers();
                    glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo[i]);
                    glBufferData(GL_PIXEL_PACK_BUFFER, bytes, GL_STREAM_READ);
                }
            } finally {
                saved.restore();
            }
        }

        int frameBytes() { return bytes; }

        int pending() { return pending; }

        /** Converts {@code canvasTexture} (width x height, bottom-up RGBA) and starts reading it into the next free buffer. */
        void submit(int canvasTexture) {
            if (pending >= 2) throw new IllegalStateException("collect before submitting a third frame");
            Saved saved = new Saved();
            try {
                glDisable(GL_BLEND);
                glDisable(GL_SCISSOR_TEST);
                glUseProgram(toYuvProgram);
                glBindVertexArray(emptyVao);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, canvasTexture);
                glUniform1i(uSrc, 0);
                glUniform2f(uSrcSize, width, height);
                for (int i = 0; i < planes; i++) {
                    glBindFramebuffer(GL_FRAMEBUFFER, planeFbo[i]);
                    glViewport(0, 0, i == 0 ? width : cw, i == 0 ? height : ch);
                    glUniform1i(uPlane, nv12 && i == 1 ? 3 : i);
                    GlTrace.pass("canvas -> YUV readback");
                    glDrawArrays(GL_TRIANGLES, 0, 3);
                }
                glPixelStorei(GL_PACK_ALIGNMENT, 1);
                glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo[next]);
                long offset = 0;
                for (int i = 0; i < planes; i++) {
                    int pw = i == 0 ? width : cw, ph = i == 0 ? height : ch;
                    boolean pair = nv12 && i == 1;
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, planeFbo[i]);
                    glReadPixels(0, 0, pw, ph, pair ? GL_RG : GL_RED, GL_UNSIGNED_BYTE, offset);
                    offset += (long) pw * ph * (pair ? 2 : 1);
                }
                fence[next] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
                glFlush();
            } finally {
                saved.restore();
            }
            next ^= 1;
            pending++;
        }

        /** Copies the oldest submitted frame into {@code out} (capacity >= {@link #frameBytes()}); position 0, limit = the frame. */
        void collect(ByteBuffer out) {
            if (pending == 0) throw new IllegalStateException("nothing submitted");
            int slot = (next + 2 - pending) & 1;
            while (true) {
                int r = glClientWaitSync(fence[slot], GL_SYNC_FLUSH_COMMANDS_BIT, 1_000_000_000L);
                if (r == GL_ALREADY_SIGNALED || r == GL_CONDITION_SATISFIED) break;
                if (r == GL_WAIT_FAILED) throw new RuntimeException("glClientWaitSync failed");
            }
            glDeleteSync(fence[slot]);
            fence[slot] = 0;
            int packBefore = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo[slot]);
            ByteBuffer mapped = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, bytes, GL_MAP_READ_BIT);
            if (mapped == null) {
                glBindBuffer(GL_PIXEL_PACK_BUFFER, packBefore);
                throw new RuntimeException("glMapBufferRange failed");
            }
            out.clear();
            out.put(mapped);
            out.flip();
            glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, packBefore);
            pending--;
        }

        void close() {
            for (int i = 0; i < 2; i++) {
                if (fence[i] != 0) glDeleteSync(fence[i]);
                glDeleteBuffers(pbo[i]);
            }
            for (int i = 0; i < planes; i++) {
                glDeleteFramebuffers(planeFbo[i]);
                glDeleteTextures(planeTex[i]);
            }
        }
    }

    // ---- canvas straight into an encoder buffer (macOS, Windows) ----------------------------------------------

    /**
     * Zero-copy encoding: the finished canvas is converted to NV12 (BT.709 limited range, top row first) and written straight
     * into the IOSurface of a VideoToolbox pixel buffer, which then goes to the encoder as it is: no readback, no copy. The planes
     * of the surface are bound as render targets (CGLTexImageIOSurface2D on rectangle textures). On Windows it is drawn into two
     * textures shared with Direct3D, which writes them into the encoder's NV12 texture ({@link WinVideo#write}).
     */
    static final class SurfaceWriter {
        /**
         * The GL side of one IOSurface of the encoder's pool: its two planes as rectangle textures with a framebuffer each. Made
         * and checked once, then reused every time the pool hands that surface out again. (Pointing one pair of textures at a new
         * IOSurface for every frame made the driver wait for the GPU to finish the previous frame first.)
         */
        private static final class Target {
            final int yTex, uvTex, yFbo, uvFbo;

            Target(int yTex, int uvTex, int yFbo, int uvFbo) {
                this.yTex = yTex;
                this.uvTex = uvTex;
                this.yFbo = yFbo;
                this.uvFbo = uvFbo;
            }

            void delete() {
                glDeleteFramebuffers(yFbo);
                glDeleteFramebuffers(uvFbo);
                glDeleteTextures(yTex);
                glDeleteTextures(uvTex);
            }
        }

        /** More surfaces than the encoder's pool ever holds (slots + in flight); beyond it the least recently used goes. */
        private static final int MAX_TARGETS = 16;

        private final int width, height, cw, ch;
        private final java.util.LinkedHashMap<Long, Target> targets = new java.util.LinkedHashMap<>(32, 0.75f, true);
        /** Surfaces bound so far / re-used: logged once at close, so a log shows whether the cache did its job. */
        private int bound, reused;

        SurfaceWriter(int width, int height) {
            if (!GpuFrames.available()) throw new IllegalStateException("no shared surfaces on this system");
            if (toYuvProgram == 0) {
                toYuvProgram = program(TO_YUV);
                uSrc = glGetUniformLocation(toYuvProgram, "uSrc");
                uSrcSize = glGetUniformLocation(toYuvProgram, "uSrcSize");
                uPlane = glGetUniformLocation(toYuvProgram, "uPlane");
            }
            if (emptyVao == 0) emptyVao = glGenVertexArrays();
            this.width = width;
            this.height = height;
            this.cw = (width + 1) / 2;
            this.ch = (height + 1) / 2;
            if (WinVideo.active()) {
                planes = new WinVideo.Planes(width, height, false);
                planesFbo = glGenFramebuffers();
            }
        }

        /** Windows: the canvas as Y and CbCr on their way to Direct3D; null on macOS. */
        private WinVideo.Planes planes;
        private int planesFbo;

        /** The GL objects of {@code surface}, made on first use (the caller has saved and restores the GL state). */
        private Target targetOf(long surface) {
            Target t = targets.get(surface);
            if (t != null) {
                reused++;
                return t;
            }
            int yTex = rectangleTexture(), uvTex = rectangleTexture();
            int yFbo = glGenFramebuffers(), uvFbo = glGenFramebuffers();
            t = new Target(yTex, uvTex, yFbo, uvFbo);
            try {
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
                glActiveTexture(GL_TEXTURE1);
                glBindTexture(GL_TEXTURE_RECTANGLE, yTex);
                int e = MacVideo.texImageIOSurface(GL_TEXTURE_RECTANGLE, GL_R8, width, height, GL_RED, GL_UNSIGNED_BYTE, surface, 0);
                glBindTexture(GL_TEXTURE_RECTANGLE, uvTex);
                if (e == 0) e = MacVideo.texImageIOSurface(GL_TEXTURE_RECTANGLE, GL_RG8, cw, ch, GL_RG, GL_UNSIGNED_BYTE, surface, 1);
                glBindTexture(GL_TEXTURE_RECTANGLE, 0);
                if (e != 0) throw new IllegalStateException("CGLTexImageIOSurface2D error " + e);
                for (int plane = 0; plane < 2; plane++) {
                    glBindFramebuffer(GL_FRAMEBUFFER, plane == 0 ? yFbo : uvFbo);
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_RECTANGLE, plane == 0 ? yTex : uvTex, 0);
                    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                        throw new IllegalStateException("IOSurface plane " + plane + " can't be drawn into");
                    }
                }
            } catch (RuntimeException failed) {
                t.delete();
                throw failed;
            }
            targets.put(surface, t);
            bound++;
            if (targets.size() > MAX_TARGETS) {
                java.util.Iterator<java.util.Map.Entry<Long, Target>> oldest = targets.entrySet().iterator();
                oldest.next().getValue().delete();      // the driver keeps what a frame still in flight uses until it is done
                oldest.remove();
            }
            return t;
        }

        /**
         * Writes {@code canvasTexture} (width x height, bottom-up RGBA) into the NV12 IOSurface {@code surface} and returns a fence
         * that is signalled once the GPU has finished: the encoder may read the surface only after {@link #await}.
         */
        long render(int canvasTexture, long surface) {
            // (on Windows `surface` is the encoder's AVFrame, and the encoder waits for the GPU by itself: no fence, 0)
            Saved saved = new Saved();
            try {
                Target target = planes == null ? targetOf(surface) : null;
                if (planes != null) planes.lock();

                glDisable(GL_BLEND);
                glDisable(GL_SCISSOR_TEST);
                glUseProgram(toYuvProgram);
                glBindVertexArray(emptyVao);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, canvasTexture);
                glUniform1i(uSrc, 0);
                glUniform2f(uSrcSize, width, height);
                for (int plane = 0; plane < 2; plane++) {
                    if (target != null) glBindFramebuffer(GL_FRAMEBUFFER, plane == 0 ? target.yFbo : target.uvFbo);
                    else {
                        glBindFramebuffer(GL_FRAMEBUFFER, planesFbo);
                        planes.attach(plane);
                    }
                    glViewport(0, 0, plane == 0 ? width : cw, plane == 0 ? height : ch);
                    glUniform1i(uPlane, plane == 0 ? 0 : 3);
                    glDrawArrays(GL_TRIANGLES, 0, 3);
                }
                if (planes != null) {
                    planes.unlock();
                    WinVideo.write(planes, surface);
                    return 0;
                }
                long fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
                glFlush();
                return fence;
            } finally {
                saved.restore();
            }
        }

        /** Waits until the GPU has written the surface of {@code fence}'s frame. */
        static void await(long fence) {
            if (fence == 0) return;
            while (true) {
                int r = glClientWaitSync(fence, GL_SYNC_FLUSH_COMMANDS_BIT, 1_000_000_000L);
                if (r == GL_ALREADY_SIGNALED || r == GL_CONDITION_SATISFIED) break;
                if (r == GL_WAIT_FAILED) throw new IllegalStateException("glClientWaitSync failed");
            }
            glDeleteSync(fence);
        }

        void close() {
            if (planes != null) {
                planes.close();
                glDeleteFramebuffers(planesFbo);
                return;
            }
            System.err.println("LOG Zero-copy encode surfaces: " + bound + " bound once, " + reused + " frames re-used a bound surface");
            for (Target t : targets.values()) t.delete();
            targets.clear();
        }
    }
}
