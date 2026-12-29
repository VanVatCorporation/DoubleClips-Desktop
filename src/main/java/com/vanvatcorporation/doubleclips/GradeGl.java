package com.vanvatcorporation.doubleclips;

/** The part of the clip shader that grades its colours ({@link ColorGrade.Look}). The same text on Android and desktop, for GLSL ES 1.0 and up. */
final class GradeGl {

    private GradeGl() {}

    /**
     * Declares {@code vec3 applyGrade(vec3 colour, vec2 uv, vec2 frame)}: uv = where the picture was read, frame = the place in the
     * clip's visible frame (0,0 top left). {@code sample(uv)} is a GLSL expression that reads the clip's own picture at the vec2 "at".
     */
    static String declarations(String readAt) {
        return "#ifdef GL_ES\n#ifdef GL_FRAGMENT_PRECISION_HIGH\n#define GP highp\n#else\n#define GP mediump\n#endif\n#else\n#define GP\n#endif\n" +
                "uniform float uGradeOn;\n" +        // 0 none, 1 without a table, 2 with one
                "uniform sampler2D uGradeTable;\n" +
                "uniform vec4 uGradeFx;\n" +
                "uniform vec4 uGradeMaskA;\n" +
                "uniform vec4 uGradeMaskB;\n" +
                "uniform GP vec2 uGradePlace;\n" +     // width / height, seed
                "float gradeLuma(GP vec2 at) { return dot(" + readAt + ".rgb, vec3(0.299, 0.587, 0.114)); }\n" +
                "vec3 gradeTable(GP vec3 c) {\n" +
                "    c = clamp(c, 0.0, 1.0) * 31.0;\n" +
                "    GP float b = min(floor(c.b), 30.0);\n" +
                "    GP vec2 p = vec2((c.r + 0.5 + b * 32.0) / 1024.0, (c.g + 0.5) / 32.0);\n" +
                "    return mix(texture2D(uGradeTable, p).rgb, texture2D(uGradeTable, p + vec2(1.0 / 32.0, 0.0)).rgb, c.b - b);\n" +
                "}\n" +
                "float gradeCover(vec2 frame) {\n" +
                "    float kind = uGradeMaskB.x;\n" +
                "    if (kind < 0.5) return 1.0;\n" +
                "    vec2 p = (frame - uGradeMaskA.xy) * vec2(uGradePlace.x, 1.0);\n" +
                "    float s = sin(uGradeMaskB.y), k = cos(uGradeMaskB.y);\n" +
                "    p = vec2(p.x * k + p.y * s, p.y * k - p.x * s);\n" +
                "    vec2 half2 = max(uGradeMaskA.zw * vec2(uGradePlace.x, 1.0) * 0.5, vec2(0.001));\n" +
                "    float d;\n" +
                "    if (kind < 1.5) d = p.y;\n" +
                "    else if (kind < 2.5) d = abs(p.y) - half2.y;\n" +
                "    else if (kind < 3.5) d = (length(p / half2) - 1.0) * min(half2.x, half2.y);\n" +
                "    else { vec2 q = abs(p) - half2; d = max(q.x, q.y); }\n" +
                "    float soft = uGradeMaskB.z * 0.3 + 0.002;\n" +
                "    float cover = 1.0 - smoothstep(-soft, soft, d);\n" +
                "    return uGradeMaskB.w > 0.5 ? 1.0 - cover : cover;\n" +
                "}\n" +
                "vec3 applyGrade(vec3 c, GP vec2 uv, GP vec2 frame) {\n" +
                "    vec3 was = c;\n" +
                "    vec2 r = vec2(1.0 / uGradePlace.x, 1.0);\n" +
                "    float y = dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "    if (uGradeFx.x > 0.0) {\n" +
                "        GP vec2 s = r / 900.0;\n" +
                "        float near = 0.25 * (gradeLuma(uv + vec2(s.x, 0.0)) + gradeLuma(uv - vec2(s.x, 0.0)) + gradeLuma(uv + vec2(0.0, s.y)) + gradeLuma(uv - vec2(0.0, s.y)));\n" +
                "        c += (y - near) * uGradeFx.x * 2.5;\n" +
                "    }\n" +
                "    if (uGradeFx.y > 0.0) {\n" +
                "        float sum = 0.0;\n" +
                "        for (int i = 0; i < 12; i++) {\n" +
                "            float a = float(i) * 2.39996, far = sqrt((float(i) + 0.5) / 12.0) / 28.0;\n" +
                "            sum += gradeLuma(uv + vec2(cos(a), sin(a)) * far * r);\n" +
                "        }\n" +
                "        c += clamp(y - sum / 12.0, -0.25, 0.25) * uGradeFx.y * 0.9;\n" +
                "    }\n" +
                "    if (uGradeOn > 1.5) c = gradeTable(c);\n" +
                "    if (uGradeFx.w != 0.0) {\n" +
                "        vec2 q = frame * 2.0 - 1.0;\n" +
                "        float edge = smoothstep(0.15, 1.0, dot(q, q) * 0.5) * abs(uGradeFx.w);\n" +
                "        c = uGradeFx.w > 0.0 ? c * (1.0 - 0.85 * edge) : mix(c, vec3(1.0), 0.75 * edge);\n" +
                "    }\n" +
                "    if (uGradeFx.z > 0.0) {\n" +
                "        GP vec2 cell = floor(frame * vec2(uGradePlace.x, 1.0) * 540.0);\n" +
                "        GP vec3 h = fract(vec3(cell.xyx) * 0.1031 + uGradePlace.y * 0.0137);\n" +
                "        h += dot(h, h.yzx + 33.33);\n" +
                "        c += (fract((h.x + h.y) * h.z) - 0.5) * 0.3 * uGradeFx.z;\n" +
                "    }\n" +
                "    return mix(was, clamp(c, 0.0, 1.0), gradeCover(frame));\n" +
                "}\n";
    }
}
