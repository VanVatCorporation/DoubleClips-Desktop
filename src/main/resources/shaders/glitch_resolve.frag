#version 330 core
// Glitch morph (GlitchMorphGl): the added up patches divided by their weight; where every block has moved away, the plain mix.
uniform sampler2D uSum;
uniform sampler2D uA;
uniform sampler2D uB;
uniform float uAlpha;
in vec2 vUV;
out vec4 outColor;

void main() {
    vec4 sum = texelFetch(uSum, ivec2(gl_FragCoord.xy), 0);
    vec4 plain = mix(textureLod(uA, vUV, 0.0), textureLod(uB, vUV, 0.0), uAlpha);
    outColor = vec4(sum.a > 0.0005 ? sum.rgb / sum.a : plain.rgb, plain.a);
}
