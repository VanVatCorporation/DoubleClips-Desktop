package com.vanvatcorporation.doubleclips;

import java.io.IOException;
import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL33.*;

/**
 * "Glitch morph" on the GPU: the picture between two frames the way ffmpeg's {@code minterpolate} makes it with
 * {@code mb_size=16:search_param=400:vsbmc=0:scd=none} and {@code me_mode=bidir} or {@code bilat}, the set-up of Antonio Roberts' "Motion
 * Interpolation for Glitch Aesthetics". Where {@link OpticalFlowGl} hides what it can't follow behind a cross-fade, this drags
 * whole blocks to whatever looks alike, also over a scene cut, so one picture melts into the next.
 *
 * <ol>
 * <li>Once per pair of frames: the brightness of both at a fixed size ({@link OpticalFlowMath#GLITCH_SIDE}, so the preview and
 *     every export size get the same blocks), and a block search in both directions ({@code glitch_search.frag}).</li>
 * <li>Per picture: every block of both frames is drawn as a soft patch on its way to its match ({@code glitch_blocks}), added up,
 *     and divided by the weight ({@code glitch_resolve.frag}).</li>
 * </ol>
 *
 * With {@link #MIRROR} the blocks are those of the picture between the two and stay where they are: one search, for a place in A and
 * the one as far on the other side in B that look alike. {@link #ADAPTIVE} then takes weight from the edges of the patches that don't
 * suit the blocks they lie on ({@code glitch_fit.frag}).
 *
 * Belongs to an {@link OpticalFlowGl}, which owns the frames; same GL thread.
 */
final class GlitchMorphGl {

    /** What one clip layer keeps: made when it first needs a glitch morph. */
    static final class State {
        final int blocksX, blocksY;
        final int[] luma = new int[2], lumaFbo = new int[2], small = new int[2], smallFbo = new int[2];
        int motion, motionFbo, sum, sumFbo;
        /** The last four diagonals of a search that follows the neighbours, each FBO with the motion too; made when it is first used. */
        int[] waves, waveFbos;
        /** The averages such a search rules places out with; as of {@code boxPair}. */
        int[] box, boxFbo;
        long boxPair = Long.MIN_VALUE;
        /** glitch_fit.frag's, made when it is first used; is it of the motion there is now? */
        int fit, fitFbo;
        boolean isFitted;
        /** The pair, and the search (with {@link #MIRROR}), the motion is of. */
        long pair = Long.MIN_VALUE;
        int method = -1;

        private State(int blocksX, int blocksY) {
            this.blocksX = blocksX;
            this.blocksY = blocksY;
        }
    }

    /** The ordinal of {@code ClipOpticalFlow.Search.EPZS}: from here on a block starts from what its neighbours found. */
    private static final int FOLLOWS = 7;

    /** Added to the ordinal of the search: ffmpeg's {@code me_mode=bilat}, and {@code mc_mode=aobmc} (which only changes that one). */
    static final int MIRROR = 16, ADAPTIVE = 32;

    private int lumaProgram, searchProgram, waveProgram, fitProgram, blocksProgram, resolveProgram;
    private int uLSrc, uLBox, uLStep;
    private int uSCur, uSRef, uSSmallCur, uSSmallRef, uSBlocks, uSRow, uSMethod, uSReach, uSMirror;
    private int uWCur, uWRef, uWBefore, uWBefore2, uWBefore3, uWCurBox, uWRefBox, uWBlocks, uWRow, uWMethod, uWReach, uWMirror, uWWave, uWFirst;
    private int uFA, uFB, uFMotion, uFBlocks;
    private int uBMotion, uBBlocks, uBAlpha, uBA, uBB, uBMirror, uBFit, uBAdaptive;
    private int uRSum, uRA, uRB, uRAlpha;

    private void build() throws IOException {
        if (resolveProgram != 0) return;
        String full = OpticalFlowGl.VERTEX_SHADER;
        lumaProgram = OpticalFlowGl.buildProgram(full, OpticalFlowGl.resource("/shaders/glitch_luma.frag"));
        String search = OpticalFlowGl.resource("/shaders/glitch_search.frag");
        searchProgram = OpticalFlowGl.buildProgram(full, search);
        waveProgram = OpticalFlowGl.buildProgram(OpticalFlowGl.resource("/shaders/glitch_wave.vert"),
                search.replaceFirst("\n", "\n#define NEIGHBOURS\n"));      // after the #version line
        blocksProgram = OpticalFlowGl.buildProgram(OpticalFlowGl.resource("/shaders/glitch_blocks.vert"), OpticalFlowGl.resource("/shaders/glitch_blocks.frag"));
        resolveProgram = OpticalFlowGl.buildProgram(full, OpticalFlowGl.resource("/shaders/glitch_resolve.frag"));
        fitProgram = OpticalFlowGl.buildProgram(full, OpticalFlowGl.resource("/shaders/glitch_fit.frag"));
        uLSrc = glGetUniformLocation(lumaProgram, "uSrc");
        uLBox = glGetUniformLocation(lumaProgram, "uBox");
        uLStep = glGetUniformLocation(lumaProgram, "uStep");
        uSCur = glGetUniformLocation(searchProgram, "uCur");
        uSRef = glGetUniformLocation(searchProgram, "uRef");
        uSSmallCur = glGetUniformLocation(searchProgram, "uSmallCur");
        uSSmallRef = glGetUniformLocation(searchProgram, "uSmallRef");
        uSBlocks = glGetUniformLocation(searchProgram, "uBlocks");
        uSRow = glGetUniformLocation(searchProgram, "uRow");
        uSMethod = glGetUniformLocation(searchProgram, "uMethod");
        uSReach = glGetUniformLocation(searchProgram, "uReach");
        uSMirror = glGetUniformLocation(searchProgram, "uMirror");
        uWCur = glGetUniformLocation(waveProgram, "uCur");
        uWRef = glGetUniformLocation(waveProgram, "uRef");
        uWBefore = glGetUniformLocation(waveProgram, "uBefore");
        uWBefore2 = glGetUniformLocation(waveProgram, "uBefore2");
        uWBefore3 = glGetUniformLocation(waveProgram, "uBefore3");
        uWCurBox = glGetUniformLocation(waveProgram, "uCurBox");
        uWRefBox = glGetUniformLocation(waveProgram, "uRefBox");
        uWMethod = glGetUniformLocation(waveProgram, "uMethod");
        uWBlocks = glGetUniformLocation(waveProgram, "uBlocks");
        uWRow = glGetUniformLocation(waveProgram, "uRow");
        uWReach = glGetUniformLocation(waveProgram, "uReach");
        uWMirror = glGetUniformLocation(waveProgram, "uMirror");
        uWWave = glGetUniformLocation(waveProgram, "uWave");
        uWFirst = glGetUniformLocation(waveProgram, "uFirst");
        uFA = glGetUniformLocation(fitProgram, "uA");
        uFB = glGetUniformLocation(fitProgram, "uB");
        uFMotion = glGetUniformLocation(fitProgram, "uMotion");
        uFBlocks = glGetUniformLocation(fitProgram, "uBlocks");
        uBMotion = glGetUniformLocation(blocksProgram, "uMotion");
        uBBlocks = glGetUniformLocation(blocksProgram, "uBlocks");
        uBAlpha = glGetUniformLocation(blocksProgram, "uAlpha");
        uBA = glGetUniformLocation(blocksProgram, "uA");
        uBB = glGetUniformLocation(blocksProgram, "uB");
        uBMirror = glGetUniformLocation(blocksProgram, "uMirror");
        uBFit = glGetUniformLocation(blocksProgram, "uFit");
        uBAdaptive = glGetUniformLocation(blocksProgram, "uAdaptive");
        uRSum = glGetUniformLocation(resolveProgram, "uSum");
        uRA = glGetUniformLocation(resolveProgram, "uA");
        uRB = glGetUniformLocation(resolveProgram, "uB");
        uRAlpha = glGetUniformLocation(resolveProgram, "uAlpha");
    }

    State createState(int width, int height) {
        int[] blocks = OpticalFlowMath.glitchBlocks(width, height);
        State s = new State(blocks[0], blocks[1]);
        int w = blocks[0] * OpticalFlowMath.GLITCH_BLOCK, h = blocks[1] * OpticalFlowMath.GLITCH_BLOCK;
        for (int i = 0; i < 2; i++) {
            s.luma[i] = texture(GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, w, h);
            s.lumaFbo[i] = OpticalFlowGl.fboFor(s.luma[i]);
            s.small[i] = texture(GL_R8, GL_RED, GL_UNSIGNED_BYTE, w / 8, h / 8);
            s.smallFbo[i] = OpticalFlowGl.fboFor(s.small[i]);
        }
        s.motion = texture(GL_RGBA16F, GL_RGBA, GL_FLOAT, blocks[0], blocks[1] * 2);
        s.motionFbo = OpticalFlowGl.fboFor(s.motion);
        s.sum = texture(GL_RGBA16F, GL_RGBA, GL_FLOAT, width, height);
        s.sumFbo = OpticalFlowGl.fboFor(s.sum);
        return s;
    }

    void destroyState(State s) {
        if (s == null) return;
        for (int i = 0; i < 2; i++) {
            glDeleteTextures(s.luma[i]);
            glDeleteFramebuffers(s.lumaFbo[i]);
            glDeleteTextures(s.small[i]);
            glDeleteFramebuffers(s.smallFbo[i]);
        }
        for (int i = 0; s.waves != null && i < s.waves.length; i++) {
            glDeleteTextures(s.waves[i]);
            glDeleteFramebuffers(s.waveFbos[i]);
        }
        for (int i = 0; s.box != null && i < s.box.length; i++) {
            glDeleteTextures(s.box[i]);
            glDeleteFramebuffers(s.boxFbo[i]);
        }
        if (s.fit != 0) {
            glDeleteTextures(s.fit);
            glDeleteFramebuffers(s.fitFbo);
        }
        glDeleteTextures(s.motion);
        glDeleteFramebuffers(s.motionFbo);
        glDeleteTextures(s.sum);
        glDeleteFramebuffers(s.sumFbo);
    }

    /**
     * Draws the picture {@code alpha} of the way from {@code texA} to {@code texB} into {@code targetFbo}. {@code sourceA / B}: the
     * same frames at the size nearest above the search's (a level of the caller's pyramid). {@code method}: the ordinal of
     * {@code ClipOpticalFlow.Search}, plus {@link #MIRROR} and {@link #ADAPTIVE}. The caller has its empty vertex array bound and blending off; both are so again after.
     */
    void compose(State s, long pairId, int look, int texA, int texB, int sourceA, int sourceB, float alpha,
                 int width, int height, int targetFbo) {
        try {
            build();
        } catch (IOException e) {
            throw new RuntimeException(e.getMessage());
        }
        boolean isMirror = (look & MIRROR) != 0, isAdaptive = isMirror && (look & ADAPTIVE) != 0;
        int method = look & ~ADAPTIVE;
        if (s.pair != pairId || s.method != method) {
            search(s, method, pairId, sourceA, sourceB, s.pair != pairId);
            s.pair = pairId;
            s.method = method;
            s.isFitted = false;
        }
        if (isAdaptive && !s.isFitted) {
            fit(s);
            s.isFitted = true;
        }

        int[] blend = {glGetInteger(GL_BLEND_SRC_RGB), glGetInteger(GL_BLEND_DST_RGB), glGetInteger(GL_BLEND_SRC_ALPHA),
                glGetInteger(GL_BLEND_DST_ALPHA), glGetInteger(GL_BLEND_EQUATION_RGB), glGetInteger(GL_BLEND_EQUATION_ALPHA)};
        glBindFramebuffer(GL_FRAMEBUFFER, s.sumFbo);
        glViewport(0, 0, width, height);
        glClearBufferfv(GL_COLOR, 0, new float[4]);
        glEnable(GL_BLEND);
        glBlendEquation(GL_FUNC_ADD);
        glBlendFunc(GL_ONE, GL_ONE);
        glUseProgram(blocksProgram);
        glUniform1i(uBMotion, 0);
        glUniform1i(uBA, 1);
        glUniform1i(uBB, 2);
        glUniform2i(uBBlocks, s.blocksX, s.blocksY);
        glUniform1f(uBAlpha, alpha);
        bind(0, s.motion);
        bind(1, texA);
        bind(2, texB);
        glUniform1i(uBMirror, isMirror ? 1 : 0);
        glUniform1i(uBFit, 3);
        glUniform1i(uBAdaptive, isAdaptive ? 1 : 0);
        bind(3, isAdaptive ? s.fit : s.motion);
        GlTrace.pass("glitch morph: blocks");
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, s.blocksX * s.blocksY * (isMirror ? 1 : 2));
        glDisable(GL_BLEND);
        glBlendFuncSeparate(blend[0], blend[1], blend[2], blend[3]);
        glBlendEquationSeparate(blend[4], blend[5]);

        glBindFramebuffer(GL_FRAMEBUFFER, targetFbo);
        glUseProgram(resolveProgram);
        glUniform1i(uRSum, 0);
        glUniform1i(uRA, 1);
        glUniform1i(uRB, 2);
        glUniform1f(uRAlpha, alpha);
        bind(0, s.sum);
        GlTrace.pass("glitch morph: resolve");
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    /** How well the motion of each block suits the ones next to it. */
    private void fit(State s) {
        if (s.fit == 0) {
            s.fit = texture(GL_RGBA16F, GL_RGBA, GL_FLOAT, s.blocksX * 3, s.blocksY * 3);
            s.fitFbo = OpticalFlowGl.fboFor(s.fit);
        }
        glUseProgram(fitProgram);
        glUniform1i(uFA, 0);
        glUniform1i(uFB, 1);
        glUniform1i(uFMotion, 2);
        glUniform2i(uFBlocks, s.blocksX, s.blocksY);
        glBindFramebuffer(GL_FRAMEBUFFER, s.fitFbo);
        glViewport(0, 0, s.blocksX * 3, s.blocksY * 3);
        bind(0, s.luma[0]);
        bind(1, s.luma[1]);
        bind(2, s.motion);
        GlTrace.pass("glitch morph: fit");
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    /** Where every block of either frame is found in the other one; with {@link #MIRROR} one motion per block of the picture between. */
    private void search(State s, int look, long pairId, int sourceA, int sourceB, boolean newFrames) {
        int w = s.blocksX * OpticalFlowMath.GLITCH_BLOCK, h = s.blocksY * OpticalFlowMath.GLITCH_BLOCK;
        if (newFrames) {
            glUseProgram(lumaProgram);
            glUniform1i(uLSrc, 0);
            glUniform1f(uLStep, 1f / w);
            for (int i = 0; i < 2; i++) {
                glUniform1i(uLBox, 1);
                glBindFramebuffer(GL_FRAMEBUFFER, s.lumaFbo[i]);
                glViewport(0, 0, w, h);
                bind(0, i == 0 ? sourceA : sourceB);
                GlTrace.pass("glitch morph: brightness");
                glDrawArrays(GL_TRIANGLES, 0, 3);
                glUniform1i(uLBox, 8);
                glBindFramebuffer(GL_FRAMEBUFFER, s.smallFbo[i]);
                glViewport(0, 0, w / 8, h / 8);
                bind(0, s.luma[i]);
                glDrawArrays(GL_TRIANGLES, 0, 3);
            }
        }
        boolean isMirror = (look & MIRROR) != 0;
        int method = look & ~MIRROR;
        if (method >= FOLLOWS) {
            searchInWaves(s, method, isMirror, pairId);
            return;
        }
        glUseProgram(searchProgram);
        glUniform1i(uSCur, 0);
        glUniform1i(uSRef, 1);
        glUniform1i(uSSmallCur, 2);
        glUniform1i(uSSmallRef, 3);
        glUniform2i(uSBlocks, s.blocksX, s.blocksY);
        glUniform1i(uSMethod, method);
        glUniform1i(uSReach, OpticalFlowMath.GLITCH_REACH);
        glUniform1i(uSMirror, isMirror ? 1 : 0);
        glBindFramebuffer(GL_FRAMEBUFFER, s.motionFbo);
        for (int forward = 0; forward < (isMirror ? 1 : 2); forward++) {          // 0: B's blocks in A, 1: A's blocks in B
            int cur = isMirror ? 0 : 1 - forward;
            glUniform1i(uSRow, forward * s.blocksY);
            glViewport(0, forward * s.blocksY, s.blocksX, s.blocksY);
            bind(0, s.luma[cur]);
            bind(1, s.luma[1 - cur]);
            bind(2, s.small[cur]);
            bind(3, s.small[1 - cur]);
            GlTrace.pass("glitch morph: search");
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
    }

    /** The searches in which a block starts from what its neighbours found: one diagonal of blocks after the other, both directions at once. */
    private void searchInWaves(State s, int method, boolean isMirror, long pairId) {
        if (s.waves == null) {
            s.waves = new int[4];
            s.waveFbos = new int[4];
            for (int i = 0; i < 4; i++) {
                s.waves[i] = texture(GL_RGBA16F, GL_RGBA, GL_FLOAT, s.blocksX, s.blocksY * 2);
                s.waveFbos[i] = OpticalFlowGl.fboFor(s.motion);
                glBindFramebuffer(GL_FRAMEBUFFER, s.waveFbos[i]);
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_TEXTURE_2D, s.waves[i], 0);
                glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1});
            }
            s.box = new int[2];
            s.boxFbo = new int[2];
            for (int i = 0; i < 2; i++) {
                s.box[i] = texture(GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, s.blocksX * OpticalFlowMath.GLITCH_BLOCK, s.blocksY * OpticalFlowMath.GLITCH_BLOCK);
                s.boxFbo[i] = OpticalFlowGl.fboFor(s.box[i]);
            }
        }
        if (s.boxPair != pairId) {
            glUseProgram(lumaProgram);
            glUniform1i(uLSrc, 0);
            glUniform1i(uLBox, 0);
            glViewport(0, 0, s.blocksX * OpticalFlowMath.GLITCH_BLOCK, s.blocksY * OpticalFlowMath.GLITCH_BLOCK);
            for (int i = 0; i < 2; i++) {
                glBindFramebuffer(GL_FRAMEBUFFER, s.boxFbo[i]);
                bind(0, s.luma[i]);
                GlTrace.pass("glitch morph: averages");
                glDrawArrays(GL_TRIANGLES, 0, 3);
            }
            s.boxPair = pairId;
        }
        glUseProgram(waveProgram);
        glUniform1i(uWCur, 0);
        glUniform1i(uWRef, 1);
        glUniform1i(uWBefore, 2);
        glUniform1i(uWBefore2, 3);
        glUniform1i(uWBefore3, 4);
        glUniform1i(uWCurBox, 5);
        glUniform1i(uWRefBox, 6);
        glUniform1i(uWMethod, method);
        glUniform2i(uWBlocks, s.blocksX, s.blocksY);
        glUniform1i(uWReach, OpticalFlowMath.GLITCH_REACH);
        glUniform1i(uWMirror, isMirror ? 1 : 0);
        GlTrace.pass("glitch morph: search, following the neighbours");
        int waves = OpticalFlowMath.glitchWaves(s.blocksX, s.blocksY);
        for (int wave = 0; wave < waves; wave++) {
            int[] rows = OpticalFlowMath.glitchWaveRows(wave, s.blocksX, s.blocksY);
            glBindFramebuffer(GL_FRAMEBUFFER, s.waveFbos[wave % 4]);
            glUniform1i(uWWave, wave);
            glUniform1i(uWFirst, rows[0]);
            bind(2, s.waves[(wave + 3) % 4]);
            bind(3, s.waves[(wave + 2) % 4]);
            bind(4, s.waves[(wave + 1) % 4]);
            for (int forward = 0; forward < (isMirror ? 1 : 2); forward++) {
                int cur = isMirror ? 0 : 1 - forward;
                glUniform1i(uWRow, forward * s.blocksY);
                glViewport(0, forward * s.blocksY, s.blocksX, s.blocksY);
                bind(0, s.luma[cur]);
                bind(1, s.luma[1 - cur]);
                bind(5, s.box[cur]);
                bind(6, s.box[1 - cur]);
                glDrawArrays(GL_POINTS, 0, rows[1]);
            }
        }
    }

    private static void bind(int unit, int texture) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, texture);
    }

    private static int texture(int internalFormat, int format, int type, int w, int h) {
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, internalFormat, w, h, 0, format, type, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    void close() {
        if (lumaProgram != 0) glDeleteProgram(lumaProgram);
        if (searchProgram != 0) glDeleteProgram(searchProgram);
        if (waveProgram != 0) glDeleteProgram(waveProgram);
        if (fitProgram != 0) glDeleteProgram(fitProgram);
        if (blocksProgram != 0) glDeleteProgram(blocksProgram);
        if (resolveProgram != 0) glDeleteProgram(resolveProgram);
        lumaProgram = searchProgram = waveProgram = fitProgram = blocksProgram = resolveProgram = 0;
    }
}
