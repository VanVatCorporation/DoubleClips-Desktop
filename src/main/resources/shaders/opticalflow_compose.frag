#version 330 core
// Optical flow, the new frame (OpticalFlowGl): frame A pulled forward and frame B pulled back along the motion found by the
// flow passes, mixed by uAlpha. The picture falls back to a plain cross-fade of A and B
//  - where the match is bad (cost above uCostLo, fully by uCostHi: covered or uncovered areas, scene cuts, motion beyond the
//    search),
//  - where the motion jumps from one pixel of the flow to the next (uIncLo ... uIncHi, in flow pixels),
//  - and where, looked at in full detail, the two pulled pictures agree no better than the two frames do with no motion at all
//    (uRatioLo ... uRatioHi): a wrong match on repeating bars looks right once blurred, but the bars of the two pictures then
//    don't line up, and doing nothing is better than drawing them in the wrong place.
// A cross-fade is the safest answer there.
uniform sampler2D uA;
uniform sampler2D uB;
uniform sampler2D uFlow;   // the finest level: RG = d in ITS pixels, B = cost, A = contrast
uniform float uAlpha;
uniform float uCostLo;     // the match cost relative to the block's contrast: from here ...
uniform float uCostHi;     // ... to here the picture goes from the warped one to the cross-fade
uniform float uIncLo;
uniform float uIncHi;
uniform float uRatioLo;    // disagreement of the pulled pictures relative to that of the frames themselves
uniform float uRatioHi;
uniform float uTapGap;
uniform float uPlain;   // 1 = frame blending: always the plain mix     // spacing of the taps for that, in output pixels

in vec2 vUV;
out vec4 outColor;

float luma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

void main() {
    vec4 f = texture(uFlow, vUV);
    vec2 duv = f.xy / vec2(textureSize(uFlow, 0));
    vec4 a = textureLod(uA, vUV - uAlpha * duv, 0.0);
    vec4 b = textureLod(uB, vUV + (1.0 - uAlpha) * duv, 0.0);
    vec4 warped = mix(a, b, uAlpha);
    vec4 plain = mix(textureLod(uA, vUV, 0.0), textureLod(uB, vUV, 0.0), uAlpha);
    vec2 px = 1.0 / vec2(textureSize(uFlow, 0));
    float jump = max(max(length(texture(uFlow, vUV + vec2(px.x, 0.0)).xy - f.xy), length(texture(uFlow, vUV - vec2(px.x, 0.0)).xy - f.xy)),
                     max(length(texture(uFlow, vUV + vec2(0.0, px.y)).xy - f.xy), length(texture(uFlow, vUV - vec2(0.0, px.y)).xy - f.xy)));
    float bad = max(smoothstep(uCostLo, uCostHi, f.z / (f.w + 0.015)), smoothstep(uIncLo, uIncHi, jump));
    vec2 tx = uTapGap / vec2(textureSize(uA, 0));
    float resWarped = 0.0, resPlain = 0.0;
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 o = vec2(float(i), float(j)) * tx;
            resWarped += abs(luma(textureLod(uA, vUV + o - uAlpha * duv, 0.0).rgb) - luma(textureLod(uB, vUV + o + (1.0 - uAlpha) * duv, 0.0).rgb));
            resPlain += abs(luma(textureLod(uA, vUV + o, 0.0).rgb) - luma(textureLod(uB, vUV + o, 0.0).rgb));
        }
    }
    bad = max(bad, smoothstep(uRatioLo, uRatioHi, resWarped / (resPlain + 0.04)));
    outColor = mix(warped, plain, max(bad, uPlain));
}
