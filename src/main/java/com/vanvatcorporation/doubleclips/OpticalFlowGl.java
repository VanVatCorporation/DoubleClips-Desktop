package com.vanvatcorporation.doubleclips;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.lwjgl.opengl.GL33.*;

/**
 * Optical flow on the GPU: the picture BETWEEN two decoded frames of a clip (a slowed-down clip's in-between frames), made by
 * finding how things move from the first frame to the second and pulling both frames along that motion.
 *
 * <p>Fragment passes only (macOS has OpenGL 4.1, no compute shaders). Per pair of frames, once:
 * <ol>
 * <li>a Gaussian pyramid of both frames ({@code opticalflow_down.frag}). It is made by hand, not by glGenerateMipmap: the
 *     plain 2 x 2 averages of mipmaps let patterns finer than two pixels (the bars of a keyboard, fabric, a grille) through as
 *     noise at the coarse levels, and the motion search then follows the noise and locks onto the wrong bar, which showed as
 *     patches of doubled and shifted stripes;</li>
 * </ol>
 * and per output picture:
 * <ol>
 * <li>the motion, coarse to fine. The coarsest level is a symmetric block match ({@code opticalflow_search.frag}, the big
 *     jumps), every finer level starts from the median of the coarser one and is improved by a few Lucas-Kanade steps
 *     ({@code opticalflow_lk.frag}) with a median of the motion after each ({@code opticalflow_median.frag}). The motion is
 *     found at the new frame's own pixels, so there are no holes;</li>
 * <li>{@code opticalflow_compose.frag}: frame A pulled forward and frame B pulled back by that motion, mixed, with a plain
 *     cross-fade where the match is bad or no better than no motion at all.</li>
 * </ol>
 * The result is drawn into the clip's own layer texture, so everything after it (mask, effect, chroma key, transform...) treats
 * it as any decoded frame. Run on a software GL against real footage with repeating texture (and pictures with known motion)
 * it scores like OpenCV's DIS flow, and well above the block-match-only version this replaced, which fell below a plain
 * cross-fade on the repeating parts.
 *
 * <p>Single GL thread, like the compositor it belongs to. {@link #ready()} is false when the shaders don't build on this GPU;
 * the compositor then draws the nearer frame instead.
 */
final class OpticalFlowGl {

    // The coarsest level's block match: search radius (candidates are start + step * (i, j), i and j from -radius to radius),
    // step in that level's pixels, block half size, block sampling stride; and the cost added per pixel a candidate moves away
    // from "no motion" (a small pull: on repeating patterns the nearer of two equal matches wins).
    private static final int[] COARSE = {4, 1, 7, 2};
    private static final float COARSE_BIAS = 0.01f;
    // Lucas-Kanade steps (each followed by a median of the motion) at the coarsest level, the ones in between and the finest.
    private static final int LK_COARSE = 4, LK_MID = 2, LK_FINE = 2;
    // The block reaches this many pixels each side; the pull towards "no change" relative to the block's gradient energy; the
    // most the motion changes in one step (the level's pixels).
    private static final int LK_WIN = 2;
    private static final float LK_LAMBDA = 0.05f, LK_MAX_STEP = 1.0f;
    // Compose: the match cost relative to the block's contrast, and the jump of the motion between neighbours (flow pixels),
    // from "use the warped picture" (Lo) to "use the cross-fade" (Hi); and how much worse the two pulled pictures may agree
    // than the two frames do with no motion (ratio), measured on taps this many pixels apart.
    private static final float COST_LO = 0.4f, COST_HI = 1.0f, JUMP_LO = 3.0f, JUMP_HI = 8.0f;
    private static final float RATIO_LO = 0.8f, RATIO_HI = 1.2f, TAP_GAP = 2.0f;

    static final String VERTEX_SHADER =
            "#version 330 core\n" +
            "out vec2 vUV;\n" +
            "void main() {\n" +
            "    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));\n" +
            "    vUV = p;\n" +
            "    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n" +
            "}\n";

    /** Motion blur for one picture: {@code length} and {@code blend} 0 ... 1, {@code direction} 0 both / 1 forward / 2 backward. */
    static final class Blur {
        final float length, blend;
        final int direction, passes;

        Blur(float length, float blend, int direction, int passes) {
            this.length = length;
            this.blend = blend;
            this.direction = direction;
            this.passes = Math.max(1, Math.min(MAX_BLUR_PASSES, passes));
        }

        long signature() {
            return 1 + (long) (length * 1000) + 1001L * (long) (blend * 1000) + 1_002_001L * direction + 3_000_000_000L * passes;
        }
    }

    /**
     * The blur is applied at most this many times to a picture however many the user types (the model keeps the number): each
     * pass smears the result of the one before, so a lot of them add little streak and cost a full pass each.
     */
    static final int MAX_BLUR_PASSES = 24;
    private static final int MAX_BLUR_TAPS = 48;

    /** What one clip layer keeps for its optical flow: the two frames and their pyramids, the motion and where the result goes. */
    static final class State {
        final int width, height, finest, levels, layerTexture;
        final int texA, texB, outFbo;
        /** The Gaussian pyramids, by mip level (0 = the frame itself, so pyrA[0] = texA); and the half-done (X only) pass of each level. */
        final int[] pyrA, pyrB, pyrTmp, pyrFboA, pyrFboB, pyrFboTmp;
        /** Per level (index 0 = the finest) two textures the passes swap between. */
        final int[][] flowTex, flowFbo;
        /** The texture that holds the finished motion of the finest level. */
        int finalTex;
        /** The pair whose frames are in texA / texB (mipmapped), and whether they are. */
        long uploadedPair = Long.MIN_VALUE;
        /** The pair the pyramid was built for (frame blending uploads without building it). */
        long pyramidPair = Long.MIN_VALUE;
        /** The pair seen last and whether it is a scene cut. */
        long cutPair = Long.MIN_VALUE;
        boolean cut;
        /** What the layer texture holds: the pair, and what of it (-1 = nothing yet, 0 = first frame, 1 = second, 2+ = a mix). */
        long contentPair = Long.MIN_VALUE;
        long contentKind = -1;
        /** ... and its motion blur ({@link Blur#signature}, 0 = none). */
        long contentBlur = 0;
        /** The sharp picture of a made frame, and the two textures the blur passes swap between: made when a blur first needs them. */
        int baseTex, baseFbo, pingTex, pingFbo, pongTex, pongFbo;
        /** Made when the clip first asks for a glitch morph. */
        GlitchMorphGl.State glitch;

        private State(int width, int height, int finest, int levels, int layerTexture, int texA, int texB, int outFbo,
                      int[] pyrA, int[] pyrB, int[] pyrTmp, int[] pyrFboA, int[] pyrFboB, int[] pyrFboTmp,
                      int[][] flowTex, int[][] flowFbo) {
            this.width = width;
            this.height = height;
            this.finest = finest;
            this.levels = levels;
            this.layerTexture = layerTexture;
            this.texA = texA;
            this.texB = texB;
            this.outFbo = outFbo;
            this.pyrA = pyrA;
            this.pyrB = pyrB;
            this.pyrTmp = pyrTmp;
            this.pyrFboA = pyrFboA;
            this.pyrFboB = pyrFboB;
            this.pyrFboTmp = pyrFboTmp;
            this.flowTex = flowTex;
            this.flowFbo = flowFbo;
            this.finalTex = flowTex[0][0];
        }
    }

    private final int flowSide;
    private final GlitchMorphGl glitchMorph = new GlitchMorphGl();
    private boolean built = false, failed = false;
    private int searchProgram, composeProgram, streakProgram, downProgram, lkProgram, medianProgram, vao;
    private int uSA, uSB, uSPrev, uSLod, uSHasPrev, uSAlpha, uSRadius, uSStep, uSWin, uSStride, uSBias, uSMedian;
    private int uDSrc, uDHorizontal;
    private int uLA, uLB, uLFlow, uLAlpha, uLWin, uLLambda, uLMaxStep;
    private int uNFlow;
    private int uCA, uCB, uCFlow, uCAlpha, uCCostLo, uCCostHi, uCIncLo, uCIncHi, uCRatioLo, uCRatioHi, uCTapGap, uCPlain;
    private int uMSrc, uMSharp, uMFlow, uMLength, uMDirection, uMBlend, uMCostLo, uMCostHi, uMMaxTaps;

    /** @param flowSide the long side, in pixels, of the finest level of the motion pyramid (see {@link OpticalFlowMath}) */
    OpticalFlowGl(int flowSide) {
        this.flowSide = Math.max(16, flowSide);
    }

    /** Builds the shaders on first use; false (for good) if they don't build on this GPU. */
    boolean ready() {
        if (built) return true;
        if (failed) return false;
        try {
            searchProgram = buildProgram(VERTEX_SHADER, resource("/shaders/opticalflow_search.frag"));
            composeProgram = buildProgram(VERTEX_SHADER, resource("/shaders/opticalflow_compose.frag"));
            downProgram = buildProgram(VERTEX_SHADER, resource("/shaders/opticalflow_down.frag"));
            lkProgram = buildProgram(VERTEX_SHADER, resource("/shaders/opticalflow_lk.frag"));
            medianProgram = buildProgram(VERTEX_SHADER, resource("/shaders/opticalflow_median.frag"));
            streakProgram = buildProgram(VERTEX_SHADER, resource("/shaders/motionblur_streak.frag"));
            uSA = glGetUniformLocation(searchProgram, "uA");
            uSB = glGetUniformLocation(searchProgram, "uB");
            uSPrev = glGetUniformLocation(searchProgram, "uPrev");
            uSLod = glGetUniformLocation(searchProgram, "uLod");
            uSHasPrev = glGetUniformLocation(searchProgram, "uHasPrev");
            uSAlpha = glGetUniformLocation(searchProgram, "uAlpha");
            uSRadius = glGetUniformLocation(searchProgram, "uRadius");
            uSStep = glGetUniformLocation(searchProgram, "uStep");
            uSWin = glGetUniformLocation(searchProgram, "uWin");
            uSStride = glGetUniformLocation(searchProgram, "uStride");
            uSBias = glGetUniformLocation(searchProgram, "uBias");
            uSMedian = glGetUniformLocation(searchProgram, "uMedian");
            uDSrc = glGetUniformLocation(downProgram, "uSrc");
            uDHorizontal = glGetUniformLocation(downProgram, "uHorizontal");
            uLA = glGetUniformLocation(lkProgram, "uA");
            uLB = glGetUniformLocation(lkProgram, "uB");
            uLFlow = glGetUniformLocation(lkProgram, "uFlow");
            uLAlpha = glGetUniformLocation(lkProgram, "uAlpha");
            uLWin = glGetUniformLocation(lkProgram, "uWin");
            uLLambda = glGetUniformLocation(lkProgram, "uLambda");
            uLMaxStep = glGetUniformLocation(lkProgram, "uMaxStep");
            uNFlow = glGetUniformLocation(medianProgram, "uFlow");
            uCA = glGetUniformLocation(composeProgram, "uA");
            uCB = glGetUniformLocation(composeProgram, "uB");
            uCFlow = glGetUniformLocation(composeProgram, "uFlow");
            uCAlpha = glGetUniformLocation(composeProgram, "uAlpha");
            uCCostLo = glGetUniformLocation(composeProgram, "uCostLo");
            uCCostHi = glGetUniformLocation(composeProgram, "uCostHi");
            uCIncLo = glGetUniformLocation(composeProgram, "uIncLo");
            uCIncHi = glGetUniformLocation(composeProgram, "uIncHi");
            uCRatioLo = glGetUniformLocation(composeProgram, "uRatioLo");
            uCRatioHi = glGetUniformLocation(composeProgram, "uRatioHi");
            uCTapGap = glGetUniformLocation(composeProgram, "uTapGap");
            uCPlain = glGetUniformLocation(composeProgram, "uPlain");
            uMSrc = glGetUniformLocation(streakProgram, "uSrc");
            uMSharp = glGetUniformLocation(streakProgram, "uSharp");
            uMFlow = glGetUniformLocation(streakProgram, "uFlow");
            uMLength = glGetUniformLocation(streakProgram, "uLength");
            uMDirection = glGetUniformLocation(streakProgram, "uDirection");
            uMBlend = glGetUniformLocation(streakProgram, "uBlend");
            uMCostLo = glGetUniformLocation(streakProgram, "uCostLo");
            uMCostHi = glGetUniformLocation(streakProgram, "uCostHi");
            uMMaxTaps = glGetUniformLocation(streakProgram, "uMaxTaps");
            vao = glGenVertexArrays();
            built = true;
            return true;
        } catch (RuntimeException | IOException e) {
            failed = true;
            System.err.println("LOG Optical flow is unavailable on this GPU, clips with it draw the nearer frame: " + e.getMessage());
            return false;
        }
    }

    /** The textures and targets for a clip layer of this size; {@code layerTexture} is where the pictures will be drawn. */
    State createState(int width, int height, int layerTexture) {
        int[] plan = OpticalFlowMath.plan(width, height, flowSide);
        int finest = plan[0], levels = plan[1];
        int top = finest + levels - 1;                    // the coarsest mip level the flow works at
        int texA = frameTexture(width, height), texB = frameTexture(width, height);
        int[] pyrA = new int[top + 1], pyrB = new int[top + 1], pyrTmp = new int[top + 1];
        int[] pyrFboA = new int[top + 1], pyrFboB = new int[top + 1], pyrFboTmp = new int[top + 1];
        pyrA[0] = texA;
        pyrB[0] = texB;
        for (int lod = 1; lod <= top; lod++) {
            int lw = OpticalFlowMath.mipSize(width, lod), lh = OpticalFlowMath.mipSize(height, lod);
            pyrA[lod] = plainTexture(lw, lh);
            pyrB[lod] = plainTexture(lw, lh);
            pyrFboA[lod] = fboFor(pyrA[lod]);
            pyrFboB[lod] = fboFor(pyrB[lod]);
            pyrTmp[lod] = plainTexture(lw, OpticalFlowMath.mipSize(height, lod - 1));   // halved in X only
            pyrFboTmp[lod] = fboFor(pyrTmp[lod]);
        }
        int[][] flowTex = new int[levels][2], flowFbo = new int[levels][2];
        for (int k = 0; k < levels; k++) {
            int lw = OpticalFlowMath.mipSize(width, finest + k), lh = OpticalFlowMath.mipSize(height, finest + k);
            for (int i = 0; i < 2; i++) {
                flowTex[k][i] = flowTexture(lw, lh);
                flowFbo[k][i] = fboFor(flowTex[k][i]);
            }
        }
        int outFbo = fboFor(layerTexture);
        return new State(width, height, finest, levels, layerTexture, texA, texB, outFbo,
                pyrA, pyrB, pyrTmp, pyrFboA, pyrFboB, pyrFboTmp, flowTex, flowFbo);
    }

    void destroyState(State s) {
        if (s == null) return;
        glDeleteTextures(s.texA);
        glDeleteTextures(s.texB);
        glDeleteFramebuffers(s.outFbo);
        glitchMorph.destroyState(s.glitch);
        if (s.baseTex != 0) { glDeleteTextures(s.baseTex); glDeleteFramebuffers(s.baseFbo); }
        if (s.pingTex != 0) { glDeleteTextures(s.pingTex); glDeleteFramebuffers(s.pingFbo); }
        if (s.pongTex != 0) { glDeleteTextures(s.pongTex); glDeleteFramebuffers(s.pongFbo); }
        for (int lod = 1; lod < s.pyrA.length; lod++) {
            glDeleteTextures(s.pyrA[lod]);
            glDeleteTextures(s.pyrB[lod]);
            glDeleteTextures(s.pyrTmp[lod]);
            glDeleteFramebuffers(s.pyrFboA[lod]);
            glDeleteFramebuffers(s.pyrFboB[lod]);
            glDeleteFramebuffers(s.pyrFboTmp[lod]);
        }
        for (int k = 0; k < s.levels; k++) {
            for (int i = 0; i < 2; i++) {
                glDeleteTextures(s.flowTex[k][i]);
                glDeleteFramebuffers(s.flowFbo[k][i]);
            }
        }
    }

    /**
     * Makes {@code state.layerTexture} hold the picture {@code alpha} of the way from {@code prev} (frame A, 0) to
     * {@code next} (frame B, 1); {@code pairId} says which two frames these are (the same id = the same pair, so nothing
     * is uploaded again). With {@code interpolate} false the picture is {@code next} itself and only the motion between the
     * two frames is used (for a clip that has motion blur but no optical flow). {@code blur} (or null) then smears the picture
     * along that motion. {@code glitch} 0 or more: the in-between picture is a glitch morph with that search
     * ({@link GlitchMorphGl}), -1 = not. Changes the framebuffer, viewport, blend state and bound textures: the caller puts them back.
     */
    void render(State s, long pairId, ByteBuffer prev, ByteBuffer next, double alpha, boolean interpolate, boolean blendOnly, int glitch, Blur blur) {
        OpticalFlowMath.Mode mode = interpolate ? OpticalFlowMath.modeFor(alpha) : OpticalFlowMath.Mode.SECOND;
        if (s.cutPair != pairId) {
            s.cutPair = pairId;
            s.cut = OpticalFlowMath.isSceneCut(prev, next, s.width, s.height);
        }
        // A scene cut has no in-between picture and no motion to smear: the nearer frame is held (ffmpeg's scene change
        // detection does the same). A glitch morph melts one shot into the other: that is what it is for (scd=none).
        if (s.cut) {
            blur = null;
            if (glitch < 0 && mode == OpticalFlowMath.Mode.MIX) mode = alpha < 0.5 ? OpticalFlowMath.Mode.FIRST : OpticalFlowMath.Mode.SECOND;
        }
        long kind = mode == OpticalFlowMath.Mode.FIRST ? 0 : mode == OpticalFlowMath.Mode.SECOND ? 1 : 2 + (long) (alpha * 10000.0);
        long blurSignature = (blur == null ? 0 : blur.signature()) * 64 + (blendOnly ? 1 : glitch >= 0 ? 2 + glitch : 0);
        if (s.contentPair == pairId && s.contentKind == kind && s.contentBlur == blurSignature) return; // paused redraw: it is there

        if (blur == null && mode != OpticalFlowMath.Mode.MIX) {
            // one of the two frames as it is
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, s.layerTexture);
            ByteBuffer frame = mode == OpticalFlowMath.Mode.FIRST ? prev : next;
            if (!GlYuv.upload(s.layerTexture, frame)) {          // a YUV frame is converted on the GPU (GlYuv)
                ByteBuffer view = frame.duplicate();
                view.clear();
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, s.width, s.height, GL_RGBA, GL_UNSIGNED_BYTE, view);
            }
        } else {
            boolean needsFlow = !blendOnly && glitch < 0 || blur != null;   // blending needs no motion, a glitch morph finds its own
            boolean needsPyramid = needsFlow || glitch >= 0;
            if (s.uploadedPair != pairId) {
                upload(s.texA, s, prev);
                upload(s.texB, s, next);
                s.uploadedPair = pairId;
                s.pyramidPair = Long.MIN_VALUE;
            }
            if (needsPyramid && s.pyramidPair != pairId) {
                buildPyramid(s);
                s.pyramidPair = pairId;
            }
            glDisable(GL_BLEND);
            glBindVertexArray(vao);
            // the motion is looked for at the moment of the picture: A for the first frame, B for the second, between for a mix
            if (needsFlow) runPyramid(s, mode == OpticalFlowMath.Mode.FIRST ? 0f : mode == OpticalFlowMath.Mode.SECOND ? 1f : (float) alpha);
            if (blur == null) {
                between(s, pairId, blendOnly, glitch, (float) alpha, s.outFbo);
            } else {
                int base;
                if (mode == OpticalFlowMath.Mode.MIX) {
                    ensureBase(s);
                    between(s, pairId, blendOnly, glitch, (float) alpha, s.baseFbo);
                    base = s.baseTex;
                } else {
                    base = mode == OpticalFlowMath.Mode.FIRST ? s.texA : s.texB;
                }
                smear(s, base, blur);
            }
            glActiveTexture(GL_TEXTURE0);
        }
        s.contentPair = pairId;
        s.contentKind = kind;
        s.contentBlur = blurSignature;
    }

    // ---- the passes ------------------------------------------------------------------------------

    /** The Gaussian pyramid of both frames (once per pair): each level is the one before blurred and halved, X then Y. */
    private void buildPyramid(State s) {
        glDisable(GL_BLEND);
        glBindVertexArray(vao);
        glUseProgram(downProgram);
        glUniform1i(uDSrc, 0);
        glActiveTexture(GL_TEXTURE0);
        for (int lod = 1; lod < s.pyrA.length; lod++) {
            int lw = OpticalFlowMath.mipSize(s.width, lod), lh = OpticalFlowMath.mipSize(s.height, lod);
            int sh = OpticalFlowMath.mipSize(s.height, lod - 1);
            for (int frame = 0; frame < 2; frame++) {
                int[] tex = frame == 0 ? s.pyrA : s.pyrB;
                int[] fbo = frame == 0 ? s.pyrFboA : s.pyrFboB;
                glBindFramebuffer(GL_FRAMEBUFFER, s.pyrFboTmp[lod]);
                glViewport(0, 0, lw, sh);
                glUniform1i(uDHorizontal, 1);
                glBindTexture(GL_TEXTURE_2D, tex[lod - 1]);
                GlTrace.pass("optical flow: pyramid");
                glDrawArrays(GL_TRIANGLES, 0, 3);
                glBindFramebuffer(GL_FRAMEBUFFER, fbo[lod]);
                glViewport(0, 0, lw, lh);
                glUniform1i(uDHorizontal, 0);
                glBindTexture(GL_TEXTURE_2D, s.pyrTmp[lod]);
                glDrawArrays(GL_TRIANGLES, 0, 3);
            }
        }
    }

    /**
     * The motion between the two frames at the moment {@code alpha}, coarse to fine, left in {@code s.finalTex}. The coarsest
     * level is a block match; every finer level starts from the (median of the) coarser one and is improved by Lucas-Kanade
     * steps, each followed by a median of the motion.
     */
    private void runPyramid(State s, float alpha) {
        int previous = 0; // the texture of the coarser level; 0 = none
        for (int k = s.levels - 1; k >= 0; k--) {
            int lod = s.finest + k;
            int lw = OpticalFlowMath.mipSize(s.width, lod), lh = OpticalFlowMath.mipSize(s.height, lod);
            // the start: the coarsest level searches, the others take over the coarser motion (radius 0 = just that one candidate)
            if (k == s.levels - 1) startPass(s, lod, 0, alpha, COARSE[0], COARSE[1], COARSE[2], COARSE[3], COARSE_BIAS, s.flowFbo[k][0], lw, lh);
            else startPass(s, lod, previous, alpha, 0, 1f, 1, 1, 0f, s.flowFbo[k][0], lw, lh);
            int steps = k == s.levels - 1 ? LK_COARSE : (k == 0 ? LK_FINE : LK_MID);
            int cur = 0;   // which of the level's two textures holds the motion now
            for (int i = 0; i < steps; i++) {
                lkPass(s, lod, alpha, s.flowTex[k][cur], s.flowFbo[k][1 - cur], lw, lh);
                cur = 1 - cur;
                medianPass(s.flowTex[k][cur], s.flowFbo[k][1 - cur], lw, lh);
                cur = 1 - cur;
            }
            previous = s.flowTex[k][cur];
        }
        s.finalTex = previous;
    }

    private void startPass(State s, int lod, int previousTexture, float alpha, int radius, float step, int win, int stride,
                           float bias, int targetFbo, int lw, int lh) {
        glUseProgram(searchProgram);
        glUniform1i(uSA, 0);
        glUniform1i(uSB, 1);
        glUniform1i(uSPrev, 2);
        glUniform1f(uSAlpha, alpha);
        glUniform1f(uSBias, bias);
        glUniform1i(uSMedian, 1);
        glUniform1i(uSLod, 0);                      // the levels are textures of their own size, not mip levels
        glUniform1i(uSRadius, radius);
        glUniform1f(uSStep, step);
        glUniform1i(uSWin, win);
        glUniform1i(uSStride, stride);
        glUniform1i(uSHasPrev, previousTexture != 0 ? 1 : 0);
        glBindFramebuffer(GL_FRAMEBUFFER, targetFbo);
        glViewport(0, 0, lw, lh);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, s.pyrA[lod]);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, s.pyrB[lod]);
        // Unit 2 holds the coarser level, or nothing: never a texture that is also the target of this very pass (a texture
        // read and written at once is undefined, even when the shader's branch doesn't sample it).
        glActiveTexture(GL_TEXTURE2);
        // "None" is a real 1 x 1 texture, not texture 0: macOS's driver reports a sampler bound to nothing (even unread).
        glBindTexture(GL_TEXTURE_2D, previousTexture != 0 ? previousTexture : placeholderTexture());
        GlTrace.pass("optical flow: search");
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    private void lkPass(State s, int lod, float alpha, int sourceTex, int targetFbo, int lw, int lh) {
        glUseProgram(lkProgram);
        glUniform1i(uLA, 0);
        glUniform1i(uLB, 1);
        glUniform1i(uLFlow, 2);
        glUniform1f(uLAlpha, alpha);
        glUniform1i(uLWin, LK_WIN);
        glUniform1f(uLLambda, LK_LAMBDA);
        glUniform1f(uLMaxStep, LK_MAX_STEP);
        glBindFramebuffer(GL_FRAMEBUFFER, targetFbo);
        glViewport(0, 0, lw, lh);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, s.pyrA[lod]);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, s.pyrB[lod]);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, sourceTex);
        GlTrace.pass("optical flow: Lucas-Kanade");
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    private void medianPass(int sourceTex, int targetFbo, int lw, int lh) {
        glUseProgram(medianProgram);
        glUniform1i(uNFlow, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, targetFbo);
        glViewport(0, 0, lw, lh);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, sourceTex);
        GlTrace.pass("optical flow: median");
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    /** The picture between the two frames, by the clip's method. */
    private void between(State s, long pairId, boolean blendOnly, int glitch, float alpha, int targetFbo) {
        if (glitch < 0) {
            compose(s, blendOnly, alpha, targetFbo);
            return;
        }
        if (s.glitch == null) s.glitch = glitchMorph.createState(s.width, s.height);
        int lod = Math.min(OpticalFlowMath.glitchLevel(s.width, s.height), s.pyrA.length - 1);
        glitchMorph.compose(s.glitch, pairId, glitch, s.texA, s.texB, s.pyrA[lod], s.pyrB[lod], alpha, s.width, s.height, targetFbo);
    }

    private void compose(State s, boolean plain, float alpha, int targetFbo) {
        glBindFramebuffer(GL_FRAMEBUFFER, targetFbo);
        glViewport(0, 0, s.width, s.height);
        glUseProgram(composeProgram);
        glUniform1i(uCA, 0);
        glUniform1i(uCB, 1);
        glUniform1i(uCFlow, 2);
        glUniform1f(uCAlpha, alpha);
        glUniform1f(uCCostLo, COST_LO);
        glUniform1f(uCCostHi, COST_HI);
        glUniform1f(uCIncLo, JUMP_LO);
        glUniform1f(uCIncHi, JUMP_HI);
        glUniform1f(uCRatioLo, RATIO_LO);
        glUniform1f(uCRatioHi, RATIO_HI);
        glUniform1f(uCTapGap, TAP_GAP);
        glUniform1f(uCPlain, plain ? 1f : 0f);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, s.texA);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, s.texB);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, s.finalTex);
        GlTrace.pass("optical flow: compose");
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    /**
     * The blur passes: {@code base} (the sharp picture) smeared {@code blur.passes} times along the motion in the finest flow
     * level, each pass reading the one before; the last one mixes the sharp picture back in by Blend and writes the layer.
     */
    private void smear(State s, int base, Blur blur) {
        ensureBlurTargets(s);
        glUseProgram(streakProgram);
        glUniform1i(uMSrc, 0);
        glUniform1i(uMSharp, 1);
        glUniform1i(uMFlow, 2);
        glUniform1f(uMLength, blur.length);
        glUniform1i(uMDirection, blur.direction);
        glUniform1f(uMCostLo, COST_LO);
        glUniform1f(uMCostHi, COST_HI);
        glUniform1i(uMMaxTaps, MAX_BLUR_TAPS);
        glViewport(0, 0, s.width, s.height);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, base);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, s.finalTex);

        int source = base;
        for (int i = 0; i < blur.passes; i++) {
            boolean last = i == blur.passes - 1;
            int targetFbo = last ? s.outFbo : (i % 2 == 0 ? s.pingFbo : s.pongFbo);
            int targetTex = i % 2 == 0 ? s.pingTex : s.pongTex;
            glBindFramebuffer(GL_FRAMEBUFFER, targetFbo);
            glUniform1f(uMBlend, last ? blur.blend : 0f);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, source);
            GlTrace.pass("motion blur: smear");
            glDrawArrays(GL_TRIANGLES, 0, 3);
            source = targetTex;
        }
    }

    private static int placeholder = 0;

    private static int placeholderTexture() {
        if (placeholder == 0) {
            int bound = glGetInteger(GL_TEXTURE_BINDING_2D);
            placeholder = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, placeholder);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, 1, 1, 0, GL_RGBA, GL_FLOAT, (java.nio.ByteBuffer) null);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glBindTexture(GL_TEXTURE_2D, bound);
        }
        return placeholder;
    }

    private static void ensureBase(State s) {
        if (s.baseTex != 0) return;
        s.baseTex = plainTexture(s.width, s.height);
        s.baseFbo = fboFor(s.baseTex);
    }

    private static void ensureBlurTargets(State s) {
        if (s.pingTex == 0) {
            s.pingTex = plainTexture(s.width, s.height);
            s.pingFbo = fboFor(s.pingTex);
            s.pongTex = plainTexture(s.width, s.height);
            s.pongFbo = fboFor(s.pongTex);
        }
    }

    private static int plainTexture(int w, int h) {
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    // ---- GL objects --------------------------------------------------------------------------------

    private static void upload(int texture, State s, ByteBuffer pixels) {
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texture);
        if (GlYuv.upload(texture, pixels)) return;            // a YUV frame is converted on the GPU (GlYuv)
        ByteBuffer view = pixels.duplicate();
        view.clear();
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, s.width, s.height, GL_RGBA, GL_UNSIGNED_BYTE, view);
    }

    private static int frameTexture(int w, int h) {
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);     // no mipmaps: the pyramid is made by buildPyramid
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    /** Half float RGBA: x, y of the motion in the level's pixels, the match cost, the block's contrast. */
    private static int flowTexture(int w, int h) {
        int tex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, w, h, 0, GL_RGBA, GL_FLOAT, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    static int fboFor(int texture) {
        int fbo = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            throw new RuntimeException("Optical flow framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
        return fbo;
    }

    static String resource(String path) throws IOException {
        try (InputStream in = OpticalFlowGl.class.getResourceAsStream(path)) {
            if (in == null) throw new IOException(path + " is missing from the app");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    void close() {
        glitchMorph.close();
        if (searchProgram != 0) glDeleteProgram(searchProgram);
        if (composeProgram != 0) glDeleteProgram(composeProgram);
        if (downProgram != 0) glDeleteProgram(downProgram);
        if (lkProgram != 0) glDeleteProgram(lkProgram);
        if (medianProgram != 0) glDeleteProgram(medianProgram);
        if (streakProgram != 0) glDeleteProgram(streakProgram);
        if (vao != 0) glDeleteVertexArrays(vao);
        searchProgram = composeProgram = streakProgram = downProgram = lkProgram = medianProgram = vao = 0;
        built = false;
    }

    static int buildProgram(String vertexSrc, String fragmentSrc) {
        int vs = compileShader(GL_VERTEX_SHADER, vertexSrc);
        int fs = compileShader(GL_FRAGMENT_SHADER, fragmentSrc);
        int prog = glCreateProgram();
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        glLinkProgram(prog);
        if (glGetProgrami(prog, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(prog);
            glDeleteProgram(prog);
            throw new RuntimeException("Optical flow shader link failed: " + log);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
        return prog;
    }

    private static int compileShader(int type, String src) {
        int shader = glCreateShader(type);
        glShaderSource(shader, src);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String log = glGetShaderInfoLog(shader);
            glDeleteShader(shader);
            throw new RuntimeException("Optical flow shader compile failed: " + log);
        }
        return shader;
    }
}
