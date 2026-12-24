#version 330 core
// Glitch morph (GlitchMorphGl): the block search of ffmpeg's minterpolate, one output pixel per 16 x 16 block. This is me_mode=bidir;
// for uMirror (me_mode=bilat) see look().
// The block of uCur is looked for in uRef; the result is how far away the best match is. Like ffmpeg the match is measured on the
// 32 x 32 pixels around the block (every other pixel here) and a far match pays 64 per pixel of distance. The searches differ in
// WHICH places they look at, and so in the mistakes they make, which is the look.
// Built twice: with NEIGHBOURS defined it is me=epzs or umh, where a block starts from what the blocks beside and above it have found. Those
// have to be done first, so it is drawn as one diagonal of blocks after the other (glitch_wave.vert).
uniform sampler2D uCur;         // brightness, four to a pixel (glitch_luma.frag)
uniform sampler2D uRef;
uniform sampler2D uSmallCur;   // both pictures 8 times smaller, for the full search
uniform sampler2D uSmallRef;
uniform ivec2 uBlocks;         // blocks across and down
uniform int uRow;              // the first output row of this pass
uniform int uMethod;           // the order of ClipOpticalFlow.Search: 0 esa, 1 tss, 2 tdls, 3 ntss, 4 fss, 5 ds, 6 hexbs (NEIGHBOURS: 7 epzs, 8 umh)
uniform int uReach;            // ffmpeg's search_param
uniform int uMirror;           // 1 = me_mode=bilat: uCur is frame A, uRef frame B
#ifdef NEIGHBOURS
uniform sampler2D uBefore;     // what the diagonal before this one found (left and top right of a block) ...
uniform sampler2D uBefore2;    // ... the one before that (above it) ...
uniform sampler2D uBefore3;    // ... and the one before that (top left)
uniform sampler2D uCurBox;     // glitch_luma.frag with uBox 0, of both
uniform sampler2D uRefBox;
layout(location = 0) out vec4 outMotion;
layout(location = 1) out vec4 outWave;     // the same, for the next three diagonals
#else
out vec4 outMotion;
#endif

const int BLOCK = 16;
const int SMALL = 8;
// Costs are whole numbers, 85 to one of ffmpeg's: places are often equally good, and then the first has to win on every GPU.
const int PRICE = 64 * 85;                // ffmpeg's COST_PRED_SCALE
const int LEVEL = 73;                     // one step of 255 is 219 / 255 of ffmpeg's video range (16 ... 235): 73 of 85
const int WORST = 2147483647;
const ivec2 SQUARE[8] = ivec2[8](ivec2(0, -1), ivec2(0, 1), ivec2(-1, 0), ivec2(1, 0), ivec2(-1, -1), ivec2(-1, 1), ivec2(1, -1), ivec2(1, 1));
const ivec2 DIAMOND[4] = ivec2[4](ivec2(-1, 0), ivec2(0, -1), ivec2(1, 0), ivec2(0, 1));
const ivec2 WIDE[8] = ivec2[8](ivec2(-2, 0), ivec2(-1, -1), ivec2(0, -2), ivec2(1, -1), ivec2(2, 0), ivec2(1, 1), ivec2(0, 2), ivec2(-1, 1));
const ivec2 HEXAGON[6] = ivec2[6](ivec2(-2, 0), ivec2(-1, -2), ivec2(-1, 2), ivec2(1, -2), ivec2(1, 2), ivec2(2, 0));
const ivec2 RING[15] = ivec2[15](ivec2(-4, -1), ivec2(-4, 0), ivec2(-4, 1), ivec2(-4, 2), ivec2(4, -2), ivec2(4, -1), ivec2(4, 0),
        ivec2(4, 1), ivec2(4, 2), ivec2(-2, 3), ivec2(0, 4), ivec2(2, 3), ivec2(-2, -3), ivec2(0, -4), ivec2(2, -3));     // ffmpeg skips (-4, -2)
const int WALK = 512;                     // a search that walks step by step ends here at the latest

ivec2 home, last, lo, hi;                 // the block, the last block, and where a match may be
ivec2 best;
ivec2 guess = ivec2(0);                   // the motion that costs nothing extra: none, or what the neighbours do
int bestCost;
#ifdef NEIGHBOURS
vec4 curBox[4];
#endif

void look(ivec2 at) {
    if (at.x < lo.x || at.y < lo.y || at.x > hi.x || at.y > hi.y) return;
    ivec2 away = abs(at - home - guess);
    int cost = PRICE * (away.x + away.y);
    ivec2 c = clamp(home, ivec2(BLOCK / 2), last - BLOCK / 2) - BLOCK / 2;
    ivec2 r = clamp(at, ivec2(BLOCK / 2), last - BLOCK / 2) - BLOCK / 2;
    if (uMirror == 1) {
        // me_mode=bilat: the block belongs to the picture between the two. What is this far away in A has to look like what is as far
        // away on the other side in B; near the edges of the picture both have less room.
        ivec2 room = min(c, last - BLOCK - c), move = clamp(at - c - BLOCK / 2, -room, room);
        r = c - move;
        c += move;
    }
#ifdef NEIGHBOURS
    // Two patches differ by at least as much as their averages do. That rules out most places with a few reads and never a better
    // one; the 17 is for what the averages are rounded by.
    if (cost >= bestCost) return;
    if (uMirror == 1) for (int k = 0; k < 4; k++) curBox[k] = texelFetch(uCurBox, c + ivec2(k & 1, k >> 1) * 16, 0);
    vec4 apart = vec4(dot(abs(texelFetch(uRefBox, r, 0) - curBox[0]), vec4(255.0)),
            dot(abs(texelFetch(uRefBox, r + ivec2(16, 0), 0) - curBox[1]), vec4(255.0)),
            dot(abs(texelFetch(uRefBox, r + ivec2(0, 16), 0) - curBox[2]), vec4(255.0)),
            dot(abs(texelFetch(uRefBox, r + ivec2(16, 16), 0) - curBox[3]), vec4(255.0)));
    if (cost + max(0, int(dot(apart, vec4(1.0))) - 17) * 64 * LEVEL >= bestCost) return;
#endif
    for (int y = 0; y < BLOCK; y++) {
        if ((y & 3) == 0 && cost >= bestCost) return;     // already worse
        float row = 0.0;
        for (int x = 0; x < BLOCK / 4; x++) {
            ivec2 o = ivec2(8 * x + (y & 1), 2 * y);
            row += dot(abs(texelFetch(uRef, r + o, 0) - texelFetch(uCur, c + o, 0)), vec4(1.0));
        }
        cost += int(row * 255.0 + 0.5) * 4 * LEVEL;
    }
    if (cost < bestCost) {
        bestCost = cost;
        best = at;
    }
}

// me=tss: the 8 neighbours at half the reach, then around the best at half of that ...
void threeStep(int stride) {
    for (int s = stride; s > 0; s >>= 1) {
        ivec2 from = best;
        for (int i = 0; i < 8; i++) look(from + SQUARE[i] * s);
    }
}

// me=tdls: a cross; the step is halved only when the middle is the best
void logarithmic(int stride) {
    int s = stride;
    for (int guard = 0; guard < 96 && s > 0; guard++) {
        ivec2 from = best;
        for (int i = 0; i < 4; i++) look(from + DIAMOND[i] * s);
        if (from == best) s >>= 1;
    }
}

// me=ntss: the three step search that also looks right next to the block first, and stops there when that is best
void newThreeStep(int stride) {
    ivec2 from = best;
    for (int i = 0; i < 8; i++) look(from + SQUARE[i] * stride);
    for (int i = 0; i < 8; i++) look(from + SQUARE[i]);
    if (from == best) return;
    ivec2 moved = abs(from - best);
    if (moved.x <= 1 && moved.y <= 1) {
        from = best;
        for (int i = 0; i < 8; i++) look(from + SQUARE[i]);
        return;
    }
    threeStep(stride >> 1);
}

// me=fss: the 8 places two pixels away, on from the best of them until the middle is; then the same one pixel away
void fourStep() {
    int s = 2;
    for (int guard = 0; guard < WALK && s > 0; guard++) {
        ivec2 from = best;
        for (int i = 0; i < 8; i++) look(from + SQUARE[i] * s);
        if (from == best) s >>= 1;
    }
}

// me=epzs, and the end of ds and hexbs: a cross of one pixel, once or for as long as it finds something better
void cross1(int times) {
    for (int guard = 0; guard < times; guard++) {
        ivec2 from = best;
        for (int i = 0; i < 4; i++) look(from + DIAMOND[i]);
        if (from == best) return;
    }
}

// me=ds: walks with a diamond two pixels wide
void diamond() {
    for (int guard = 0; guard < WALK; guard++) {
        ivec2 from = best;
        for (int i = 0; i < 8; i++) look(from + WIDE[i]);
        if (from == best) break;
    }
    cross1(1);
}

// me=hexbs: walks with a hexagon
void hexagon() {
    for (int guard = 0; guard < WALK; guard++) {
        ivec2 from = best;
        for (int i = 0; i < 6; i++) look(from + HEXAGON[i]);
        if (from == best) break;
    }
    cross1(1);
}

// me=esa: every place. On the 8 times smaller pictures (at full size that is hours of work, also for ffmpeg), then narrowed down
// to the pixel at full size.
void everywhere() {
    ivec2 sHome = home / SMALL, sLast = last / SMALL;
    ivec2 sLo = lo / SMALL, sHi = hi / SMALL;
    ivec2 c = clamp(sHome, ivec2(1), sLast - 1) - 1;
    float cur[16];
    for (int k = 0; k < 16; k++) cur[k] = texelFetch(uSmallCur, c + ivec2(k & 3, k >> 2), 0).r;
    int small = WORST;
    ivec2 found = sHome;
    for (int y = sLo.y; y <= sHi.y; y++) {
        for (int x = sLo.x; x <= sHi.x; x++) {
            ivec2 at = ivec2(x, y);
            ivec2 away = abs(at - sHome);
            int cost = PRICE * SMALL * (away.x + away.y);
            ivec2 r = clamp(at, ivec2(1), sLast - 1) - 1, move = ivec2(0);
            if (uMirror == 1) {
                ivec2 room = min(c, sLast - 2 - c);
                move = clamp(at - c - 1, -room, room);
                r = c - move;
            }
            for (int k = 0; k < 16; k++) {
                if ((k & 3) == 0 && cost >= small) break;
                float here = uMirror == 1 ? texelFetch(uSmallCur, c + move + ivec2(k & 3, k >> 2), 0).r : cur[k];
                cost += int(abs(texelFetch(uSmallRef, r + ivec2(k & 3, k >> 2), 0).r - here) * 255.0 + 0.5) * SMALL * SMALL * LEVEL;
            }
            if (cost < small) {
                small = cost;
                found = at;
            }
        }
    }
    int stay = bestCost;                  // not moving, measured at full size
    bestCost = WORST;
    look(found * SMALL);
    threeStep(SMALL / 2);
    if (stay <= bestCost) best = home;
}

#ifdef NEIGHBOURS
int middle(int a, int b, int c) { return max(min(a, b), min(max(a, b), c)); }

// The rest of me=umh: a wide cross (twice as far sideways as up and down), the places around its best, ever larger rings around the
// best of those, then a hexagon that walks.
void unevenRings() {
    ivec2 from = best;
    for (int d = 1; d <= uReach; d += 2) {
        look(from - ivec2(d, 0));
        look(from + ivec2(d, 0));
        if (d <= uReach / 2) {
            look(from - ivec2(0, d));
            look(from + ivec2(0, d));
        }
    }
    ivec2 end = min(best + 2, hi);
    for (int y = max(lo.y, best.y - 2); y <= end.y; y++)
        for (int x = max(lo.x, best.x - 2); x <= end.x; x++) look(ivec2(x, y));     // best may move on the way: as in ffmpeg
    from = best;
    ivec2 off = abs(from - home - guess);
    for (int d = 1; d <= uReach / 4; d++) {
        if (PRICE * (4 * d - off.x - off.y) >= bestCost) break;     // from here on the distance alone costs more
        for (int i = 0; i < 15; i++) look(from + RING[i] * d);
    }
    hexagon();
}

// me=epzs: tries what the neighbours found and walks on from the best of that, so one block's mistake spreads over the picture.
// me=umh begins the same, and then looks around much further.
// ffmpeg also tries what the frame before found. Not here: a picture would then depend on where playing started.
void predictive() {
    ivec2 at = ivec2(gl_FragCoord.xy);
    bool isLeft = home.x > 0, isTop = home.y > 0, isRight = isTop && home.x < last.x;
    bool isCorner = uMethod == 8 && isLeft && isTop && !isRight;       // umh takes the top left one where there is no top right one
    ivec2 left = isLeft ? ivec2(texelFetch(uBefore, at + ivec2(-1, 0), 0).xy) : ivec2(0);
    ivec2 top = isTop ? ivec2(texelFetch(uBefore2, at + ivec2(0, -1), 0).xy) : ivec2(0);
    ivec2 right = isRight ? ivec2(texelFetch(uBefore, at + ivec2(1, -1), 0).xy)
            : isCorner ? ivec2(texelFetch(uBefore3, at + ivec2(-1, -1), 0).xy) : ivec2(0);
    int known = int(isLeft) + int(isTop) + int(isRight);
    // the middle one of three, a missing one counts as standing still; a single one as it is
    guess = known == 1 ? left + top + right : ivec2(middle(left.x, top.x, right.x), middle(left.y, top.y, right.y));
    ivec2 c = clamp(home, ivec2(BLOCK / 2), last - BLOCK / 2) - BLOCK / 2;
    for (int k = 0; k < 4; k++) curBox[k] = texelFetch(uCurBox, c + ivec2(k & 1, k >> 1) * 16, 0);
    look(home + guess);
    look(home);
    if (isLeft) look(home + left);
    if (isTop) look(home + top);
    if (isRight || isCorner) look(home + right);
    if (uMethod == 8) unevenRings();
    else cross1(WALK);
}
#endif

void main() {
    home = ivec2(int(gl_FragCoord.x), int(gl_FragCoord.y) - uRow) * BLOCK;
    last = (uBlocks - 1) * BLOCK;
    lo = max(ivec2(0), home - uReach);
    hi = min(last, home + uReach);
    best = home;
    bestCost = WORST;
#ifdef NEIGHBOURS
    predictive();
    outWave = vec4(vec2(best - home), 0.0, 1.0);
#else
    look(home);
    if (bestCost > 0) {
        int stride = (uReach + 1) / 2;
        if (uMethod == 0) everywhere();
        else if (uMethod == 2) logarithmic(stride);
        else if (uMethod == 3) newThreeStep(stride);
        else if (uMethod == 4) fourStep();
        else if (uMethod == 5) diamond();
        else if (uMethod == 6) hexagon();
        else threeStep(stride);
    }
#endif
    outMotion = vec4(vec2(best - home), 0.0, 1.0);
}
