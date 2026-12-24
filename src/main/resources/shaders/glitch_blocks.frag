#version 330 core
// Glitch morph (GlitchMorphGl): a patch of both frames pulled along its block's motion, fading out towards its edges (the overlapped
// block weights of mc_mode=obmc). Patches are added up; glitch_resolve.frag divides by the weight in alpha.
uniform sampler2D uA;
uniform sampler2D uB;
uniform float uAlpha;
uniform sampler2D uFit;        // glitch_fit.frag
uniform int uAdaptive;         // 1 = mc_mode=aobmc: the outer quarters of the patch count as much as they suit the block they lie on
flat in ivec2 vFit;
flat in vec2 vMove;
in vec2 vCorner;
in vec2 vUV;
out vec4 outColor;

void main() {
    vec2 fade = 1.0 - abs(2.0 * vCorner - 1.0);
    float weight = fade.x * fade.y;
    if (uAdaptive == 1) weight *= texelFetch(uFit, vFit + (clamp(ivec2(vCorner * 4.0), 0, 3) + 1) / 2, 0).r;
    vec3 a = textureLod(uA, vUV + uAlpha * vMove, 0.0).rgb;
    vec3 b = textureLod(uB, vUV - (1.0 - uAlpha) * vMove, 0.0).rgb;
    outColor = vec4(mix(a, b, uAlpha) * weight, weight);
}
