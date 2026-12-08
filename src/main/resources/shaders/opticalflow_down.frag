#version 330 core
// Optical flow, one half-size step of the Gaussian pyramid (OpticalFlowGl), one direction per pass: the six pixels around the
// new pixel (binomial weights 1 5 10 10 5 1 / 32, a Gaussian of about 1.1 pixels) averaged along X (uHorizontal = 1) or Y.
// The mipmaps OpenGL makes are plain 2 x 2 averages, which let a pattern finer than two pixels (the bars of a keyboard, fabric,
// a grille) through as noise at the coarse levels: the motion search then follows the noise and locks onto the wrong bar. A
// Gaussian takes that pattern out before the picture gets small, as the coarse levels of a pyramid are supposed to.
uniform sampler2D uSrc;
uniform int uHorizontal;

out vec4 outColor;

void main() {
    ivec2 c = ivec2(gl_FragCoord.xy);
    ivec2 sz = textureSize(uSrc, 0);
    const float w[6] = float[6](1.0, 5.0, 10.0, 10.0, 5.0, 1.0);
    vec4 sum = vec4(0.0);
    for (int i = 0; i < 6; i++) {
        // the new pixel's centre is between source pixels 2c and 2c + 1
        ivec2 q = uHorizontal == 1 ? ivec2(2 * c.x - 2 + i, c.y) : ivec2(c.x, 2 * c.y - 2 + i);
        sum += w[i] * texelFetch(uSrc, clamp(q, ivec2(0), sz - 1), 0);
    }
    outColor = sum / 32.0;
}
