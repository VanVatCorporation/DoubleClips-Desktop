#version 330 core
// Glitch morph (GlitchMorphGl), me=epzs: one point per block of a diagonal (x + 2 y = uWave), each on its own pixel of the motion. The
// blocks a diagonal's blocks look at (left, above, above right) are all on the two diagonals before it.
uniform ivec2 uBlocks;
uniform int uWave;
uniform int uFirst;            // the first block row the diagonal touches

void main() {
    int y = uFirst + gl_VertexID;
    int x = uWave - 2 * y;
    gl_Position = vec4((vec2(x, y) + 0.5) / vec2(uBlocks) * 2.0 - 1.0, 0.0, 1.0);
    gl_PointSize = 1.0;
}
