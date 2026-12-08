package com.vanvatcorporation.doubleclips;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The few macOS calls the zero-copy decode needs, made straight from Java with the FFM API (no native code of our own): a
 * VideoToolbox frame is a CVPixelBuffer whose memory is an IOSurface the GPU can read, so it becomes an OpenGL texture with
 * CGLTexImageIOSurface2D instead of being downloaded and scaled on the CPU. Everything here is a system framework that every Mac has.
 * <p>
 * {@link #available()} is false on other systems, or when a symbol is missing; the callers then take the CPU path.
 */
final class MacVideo {

    private MacVideo() {}

    // CoreVideo pixel formats VideoToolbox hands out for 4:2:0 (FourCC codes)
    static final int FMT_420V = 0x34323076;   // '420v'  8-bit, video range
    static final int FMT_420F = 0x34323066;   // '420f'  8-bit, full range
    static final int FMT_X420 = 0x78343230;   // 'x420' 10-bit, video range (the high 10 bits of 16)
    static final int FMT_XF20 = 0x78663230;   // 'xf20' 10-bit, full range

    private static volatile Boolean available;
    private static MethodHandle cfRetain, cfRelease;
    private static MethodHandle getIOSurface, getPixelFormat, getWidth, getHeight;
    private static MethodHandle cglGetCurrentContext, cglTexImageIOSurface2D;

    static boolean available() {
        Boolean known = available;
        if (known != null) return known;
        synchronized (MacVideo.class) {
            if (available != null) return available;
            boolean ok = false;
            if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac")
                    && !"0".equals(System.getenv("DOUBLECLIPS_ZEROCOPY"))) {
                try {
                    Linker linker = Linker.nativeLinker();
                    Arena arena = Arena.global();
                    SymbolLookup cf = SymbolLookup.libraryLookup("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation", arena);
                    SymbolLookup cv = SymbolLookup.libraryLookup("/System/Library/Frameworks/CoreVideo.framework/CoreVideo", arena);
                    SymbolLookup gl = SymbolLookup.libraryLookup("/System/Library/Frameworks/OpenGL.framework/OpenGL", arena);
                    cfRetain = linker.downcallHandle(cf.find("CFRetain").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS));
                    cfRelease = linker.downcallHandle(cf.find("CFRelease").orElseThrow(), FunctionDescriptor.ofVoid(ADDRESS));
                    getIOSurface = linker.downcallHandle(cv.find("CVPixelBufferGetIOSurface").orElseThrow(), FunctionDescriptor.of(ADDRESS, ADDRESS));
                    getPixelFormat = linker.downcallHandle(cv.find("CVPixelBufferGetPixelFormatType").orElseThrow(), FunctionDescriptor.of(JAVA_INT, ADDRESS));
                    getWidth = linker.downcallHandle(cv.find("CVPixelBufferGetWidth").orElseThrow(), FunctionDescriptor.of(JAVA_LONG, ADDRESS));
                    getHeight = linker.downcallHandle(cv.find("CVPixelBufferGetHeight").orElseThrow(), FunctionDescriptor.of(JAVA_LONG, ADDRESS));
                    cglGetCurrentContext = linker.downcallHandle(gl.find("CGLGetCurrentContext").orElseThrow(), FunctionDescriptor.of(ADDRESS));
                    // CGLError CGLTexImageIOSurface2D(CGLContextObj, GLenum target, GLenum internal_format, GLsizei width, GLsizei height,
                    //                                 GLenum format, GLenum type, IOSurfaceRef, GLuint plane)
                    cglTexImageIOSurface2D = linker.downcallHandle(gl.find("CGLTexImageIOSurface2D").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT));
                    ok = true;
                } catch (Throwable t) {
                    System.err.println("LOG Zero-copy video unavailable (macOS calls): " + t);
                }
            }
            available = ok;
            return ok;
        }
    }

    private static MemorySegment ptr(long address) {
        return MemorySegment.ofAddress(address);
    }

    static long retain(long cf) {
        try {
            return ((MemorySegment) cfRetain.invokeExact(ptr(cf))).address();
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    static void release(long cf) {
        if (cf == 0) return;
        try {
            cfRelease.invokeExact(ptr(cf));
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    static int pixelFormat(long pixelBuffer) {
        try {
            return (int) getPixelFormat.invokeExact(ptr(pixelBuffer));
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    static int width(long pixelBuffer) {
        try {
            return (int) (long) getWidth.invokeExact(ptr(pixelBuffer));
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    static int height(long pixelBuffer) {
        try {
            return (int) (long) getHeight.invokeExact(ptr(pixelBuffer));
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    static long ioSurface(long pixelBuffer) {
        try {
            return ((MemorySegment) getIOSurface.invokeExact(ptr(pixelBuffer))).address();
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Is this a pixel format the GPU path reads (bi-planar 4:2:0, 8 or 10 bit)? */
    static boolean supported(int format) {
        return format == FMT_420V || format == FMT_420F || format == FMT_X420 || format == FMT_XF20;
    }

    /**
     * Makes the texture bound to {@code target} (GL_TEXTURE_RECTANGLE) of the CURRENT context show plane {@code plane} of the
     * IOSurface (no copy). Returns the CGLError (0 = fine).
     */
    static int texImageIOSurface(int target, int internalFormat, int w, int h, int format, int type, long surface, int plane) {
        try {
            MemorySegment ctx = (MemorySegment) cglGetCurrentContext.invokeExact();
            return (int) cglTexImageIOSurface2D.invokeExact(ctx, target, internalFormat, w, h, format, type, ptr(surface), plane);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
