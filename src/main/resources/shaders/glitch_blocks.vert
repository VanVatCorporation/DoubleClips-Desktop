#version 330 core
// Glitch morph (GlitchMorphGl): one 32 x 32 patch per block and direction, moved to where the block is at the new frame's moment
// (ffmpeg's bidirectional_obmc). The first half of the instances are frame B's blocks on their way back to A, the second half
// frame A's on their way to B. With uMirror (me_mode=bilat) there is one patch per block, and it stays where it is.
uniform sampler2D uMotion;     // glitch_search.frag: the first uBlocks.y rows are B -> A, the next A -> B
uniform ivec2 uBlocks;
uniform float uAlpha;
uniform int uMirror;
flat out ivec2 vFit;           // the first of the block's 3 x 3 pixels of glitch_fit.frag
flat out vec2 vMove;           // from B to A, in picture sizes
out vec2 vCorner;
out vec2 vUV;

const float BLOCK = 16.0;

void main() {
    int count = uBlocks.x * uBlocks.y;
    int forward = gl_InstanceID / count;
    int i = gl_InstanceID - forward * count;
    ivec2 b = ivec2(i % uBlocks.x, i / uBlocks.x);
    vec2 move = texelFetch(uMotion, b + ivec2(0, forward * uBlocks.y), 0).xy;
    float part = forward == 1 ? uAlpha : 1.0 - uAlpha;
    if (uMirror == 1) {
        move *= 2.0;                                     // as far again on the other side
        part = 0.0;
        forward = 0;
    }
    vec2 size = vec2(uBlocks) * BLOCK;
    vFit = b * 3;
    vCorner = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vUV = (vec2(b) * BLOCK - BLOCK * 0.5 + trunc(move * part) + vCorner * BLOCK * 2.0) / size;
    vMove = (forward == 1 ? -move : move) / size;
    gl_Position = vec4(vUV * 2.0 - 1.0, 0.0, 1.0);
}
