#version 330 core
// Optical flow, one Lucas-Kanade step (OpticalFlowGl): improves the motion d (A -> B, in this level's pixels) of every pixel of
// the picture to be made at time uAlpha between frame A (0) and frame B (1). The block around p - uAlpha * d in A and the block
// around p + (1 - uAlpha) * d in B should be the same picture; the pictures' own gradients say how far d has to move for them
// to be (a 2 x 2 least squares over the block, plus a little pull towards "no change" so a flat block or a single straight edge
// does not make it jump, and pixels that match badly counting less). Unlike a search over many candidates, this has no "best
// of many" to take one repeat of a pattern for the next: it moves to the nearest match, from where the coarser level left it,
// and a few steps with a median in between (opticalflow_median.frag) spread what the textured parts know into the flat ones.
//
// Output: RG = the new d, B = the mean absolute luma difference of the blocks at the old d, A = the contrast of frame A's block
// (the compose pass trusts the motion only where the difference is small next to the contrast).
uniform sampler2D uA;
uniform sampler2D uB;
uniform sampler2D uFlow;   // this level's current motion, the same size as the pass
uniform float uAlpha;
uniform int uWin;          // the block reaches uWin pixels each side
uniform float uLambda;     // the pull towards no change, relative to the block's gradient energy
uniform float uMaxStep;    // the most d may change in one step, in this level's pixels

out vec4 outFlow;

vec2 gSize;

float L(sampler2D t, vec2 pos) {
    return dot(texture(t, pos / gSize).rgb, vec3(0.299, 0.587, 0.114));
}

void main() {
    gSize = vec2(textureSize(uA, 0));
    vec2 p = gl_FragCoord.xy;
    vec2 d = texelFetch(uFlow, ivec2(gl_FragCoord.xy), 0).xy;
    float h00 = 0.0, h01 = 0.0, h11 = 0.0, b0 = 0.0, b1 = 0.0, sad = 0.0, sumA = 0.0, energy = 0.0;
    int n = 0;
    for (int y = -uWin; y <= uWin; y++) {
        for (int x = -uWin; x <= uWin; x++) {
            vec2 o = vec2(float(x), float(y));
            vec2 pa = p - uAlpha * d + o;
            vec2 pb = p + (1.0 - uAlpha) * d + o;
            float a = L(uA, pa);
            float b = L(uB, pb);
            vec2 ga = 0.5 * vec2(L(uA, pa + vec2(1.0, 0.0)) - L(uA, pa - vec2(1.0, 0.0)), L(uA, pa + vec2(0.0, 1.0)) - L(uA, pa - vec2(0.0, 1.0)));
            vec2 gb = 0.5 * vec2(L(uB, pb + vec2(1.0, 0.0)) - L(uB, pb - vec2(1.0, 0.0)), L(uB, pb + vec2(0.0, 1.0)) - L(uB, pb - vec2(0.0, 1.0)));
            vec2 g = (1.0 - uAlpha) * gb + uAlpha * ga;
            float r = b - a;
            float w = 1.0 / sqrt(r * r + 0.0004);          // robust: a pixel that doesn't match counts less
            h00 += w * g.x * g.x;
            h01 += w * g.x * g.y;
            h11 += w * g.y * g.y;
            b0 += w * g.x * r;
            b1 += w * g.y * r;
            sad += abs(r);
            sumA += a;
            energy += w * dot(g, g);
            n++;
        }
    }
    float lam = uLambda * (energy / float(n)) + 1e-5 * float(n);
    h00 += lam;
    h11 += lam;
    float det = h00 * h11 - h01 * h01;
    vec2 delta = vec2(0.0);
    if (abs(det) > 1e-12) delta = -vec2(h11 * b0 - h01 * b1, -h01 * b0 + h00 * b1) / det;
    float len = length(delta);
    if (len > uMaxStep) delta *= uMaxStep / len;
    float meanA = sumA / float(n);
    float contrast = 0.0;
    for (int y = -uWin; y <= uWin; y++) {
        for (int x = -uWin; x <= uWin; x++) {
            contrast += abs(L(uA, p - uAlpha * d + vec2(float(x), float(y))) - meanA);
        }
    }
    outFlow = vec4(d + delta, sad / float(n), contrast / float(n));
}
