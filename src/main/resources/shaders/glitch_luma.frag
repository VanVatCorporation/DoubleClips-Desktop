#version 330 core
// Glitch morph (GlitchMorphGl): the pictures the block search works on.
//   uBox 1: the brightness of a frame, drawn at the size of the search. A pixel holds four: its own and those 2, 4 and 6 pixels further
//           right, so that the search compares four at once.
//   uBox 8: of that, 8 times smaller, each pixel the average of 8 x 8 (what the full search starts on).
//   uBox 0: of that, the same size; a pixel holds four averages, of the 8 x 8 pixels right and below of it, of those 8 further right, 8
//           further down, and both (only of the pixels the search compares).
uniform sampler2D uSrc;
uniform int uBox;
uniform float uStep;           // one pixel, for uBox 1
in vec2 vUV;
out vec4 outColor;

float brightness(float right) {
    return dot(textureLod(uSrc, vUV + vec2(right * uStep, 0.0), 0.0).rgb, vec3(0.299, 0.587, 0.114));
}

float average(ivec2 from) {
    ivec2 end = textureSize(uSrc, 0) - 1;
    float sum = 0.0;
    for (int y = 0; y < 4; y++) sum += dot(texelFetch(uSrc, min(from + ivec2(y & 1, 2 * y), end), 0), vec4(1.0));
    return sum / 16.0;
}

void main() {
    if (uBox == 1) {
        outColor = vec4(brightness(0.0), brightness(2.0), brightness(4.0), brightness(6.0));
        return;
    }
    if (uBox == 0) {
        ivec2 from = ivec2(gl_FragCoord.xy);
        outColor = vec4(average(from), average(from + ivec2(8, 0)), average(from + ivec2(0, 8)), average(from + ivec2(8, 8)));
        return;
    }
    ivec2 at = ivec2(gl_FragCoord.xy) * uBox;
    float sum = 0.0;
    for (int y = 0; y < uBox; y++) for (int x = 0; x < uBox; x++) sum += texelFetch(uSrc, at + ivec2(x, y), 0).r;
    outColor = vec4(vec3(sum / float(uBox * uBox)), 1.0);
}
