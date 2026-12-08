#version 330 core
// Optical flow: every pixel's motion becomes the median of the motion of the 3 x 3 pixels around it (X and Y each on their own),
// so a pixel that went its own way is brought back to what its neighbours do (OpticalFlowGl). Same size in and out; the cost and
// contrast channels pass through.
uniform sampler2D uFlow;
out vec4 outFlow;

void main() {
    ivec2 c = ivec2(gl_FragCoord.xy);
    ivec2 sz = textureSize(uFlow, 0);
    float xs[9], ys[9];
    int n = 0;
    vec2 zw = texelFetch(uFlow, c, 0).zw;
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 v = texelFetch(uFlow, clamp(c + ivec2(i, j), ivec2(0), sz - 1), 0).xy;
            xs[n] = v.x;
            ys[n] = v.y;
            n++;
        }
    }
    // the median of nine: selection sort as far as the middle
    for (int a = 0; a < 5; a++) {
        for (int b = a + 1; b < 9; b++) {
            if (xs[b] < xs[a]) { float t = xs[a]; xs[a] = xs[b]; xs[b] = t; }
            if (ys[b] < ys[a]) { float t = ys[a]; ys[a] = ys[b]; ys[b] = t; }
        }
    }
    outFlow = vec4(xs[4], ys[4], zw);
}
