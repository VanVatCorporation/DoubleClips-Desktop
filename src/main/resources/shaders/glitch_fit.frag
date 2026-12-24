#version 330 core
// Glitch morph (GlitchMorphGl), ffmpeg's mc_mode=aobmc: how well the motion of a block suits the blocks around it. 3 x 3 output pixels
// per block, one for each block next to it (the middle is the block itself): the outer part of the block's patch counts that much
// there. 1 = it suits the other block at least as well as that one's own motion, less = the other one's own suits it better.
uniform sampler2D uA;          // brightness, four to a pixel (glitch_luma.frag)
uniform sampler2D uB;
uniform sampler2D uMotion;     // glitch_search.frag with uMirror
uniform ivec2 uBlocks;
out vec4 outColor;

const int BLOCK = 16;
const int PRICE = 64 * 85;     // as in glitch_search.frag
const int LEVEL = 73;

// How different A and B are where that motion leads to from the block, on its own 16 x 16 pixels.
int apart(ivec2 block, ivec2 motion) {
    ivec2 home = block * BLOCK, room = min(home, (uBlocks - 1) * BLOCK - home), move = clamp(motion, -room, room);
    int sum = 0;
    for (int y = 0; y < BLOCK; y++) {
        float row = 0.0;
        for (int x = 0; x < 4; x++) {
            ivec2 o = ivec2((x & 1) + (x >> 1) * 8, y);
            row += dot(abs(texelFetch(uA, home + move + o, 0) - texelFetch(uB, home - move + o, 0)), vec4(1.0));
        }
        sum += int(row * 255.0 + 0.5);
    }
    return sum * LEVEL + PRICE * (abs(motion.x) + abs(motion.y));
}

void main() {
    ivec2 at = ivec2(gl_FragCoord.xy), block = at / 3, other = block + at - block * 3 - 1;
    outColor = vec4(1.0);
    if (other == block || other.x < 0 || other.y < 0 || other.x >= uBlocks.x || other.y >= uBlocks.y) return;
    int mine = apart(other, ivec2(texelFetch(uMotion, block, 0).xy));
    int own = apart(other, ivec2(texelFetch(uMotion, other, 0).xy));
    if (own >= mine) return;
    // own / mine in steps of 1 / 1024, in whole numbers so that every GPU rounds the same
    int share = 0;
    for (int i = 0; i < 10; i++) {
        own *= 2;
        share *= 2;
        if (own >= mine) {
            own -= mine;
            share++;
        }
    }
    outColor = vec4(float(share) / 1024.0);
}
