package dev.listjonas.glut.gl

internal object Shader {
    const val VERTEX = """#version 300 es
uniform float uFlip;
out vec2 vP;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vP = vec2(q.x, uFlip > 0.5 ? q.y : 1.0 - q.y);
    gl_Position = vec4(q * 2.0 - 1.0, 0.0, 1.0);
}
"""

    fun fragment(external: Boolean) = (if (external) "#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\nprecision highp samplerExternalOES;\n#define VIS samplerExternalOES\n"
    else "#version 300 es\n#define VIS sampler2D\n") + BODY

    /**
     * Enlarges the tone-mapped picture once per thermal frame. Along edges the kernel is turned into their direction:
     * sharp across, averaging along, which leaves no staircase and no blur. Elsewhere it is Catmull-Rom.
     */
    const val ENLARGE = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
in vec2 vP;
out vec4 frag;
uniform sampler2D uThermal;
uniform vec2 uCode;           // how the value is stored: factor, offset

const vec2 SIZE = vec2(256.0, 192.0);

float cubic(float q) {
    q = abs(q);
    return q < 1.0 ? (1.5 * q - 2.5) * q * q + 1.0 : q < 2.0 ? ((-0.5 * q + 2.5) * q - 4.0) * q + 2.0 : 0.0;
}

void main() {
    vec2 p = vP * SIZE - 0.5;
    ivec2 i = ivec2(floor(p));
    vec2 f = fract(p);
    float t[16];
    float mn4 = 1e9, mx4 = -1e9;
    for (int k = 0; k < 16; k++) {
        float v = texelFetch(uThermal, clamp(i + ivec2(k & 3, k >> 2) - 1, ivec2(0), ivec2(255, 191)), 0).r;
        t[k] = v; mn4 = min(mn4, v); mx4 = max(mx4, v);
    }
    // direction of the edge from the slopes at the four pixels around
    vec3 j = vec3(0.0);
    for (int k = 0; k < 4; k++) {
        ivec2 c = ivec2(k & 1, k >> 1);
        int o = 5 + c.x + 4 * c.y;
        float a = t[o - 5], b = t[o - 3], d = t[o + 3], e = t[o + 5];
        vec2 g = vec2(0.25 * (t[o + 1] - t[o - 1]) + 0.125 * (b + e - a - d), 0.25 * (t[o + 4] - t[o - 4]) + 0.125 * (d + e - a - b));
        j += (c.x == 1 ? f.x : 1.0 - f.x) * (c.y == 1 ? f.y : 1.0 - f.y) * vec3(g.x * g.x, g.x * g.y, g.y * g.y);
    }
    float sum = j.x + j.z, dif = length(vec2(j.x - j.z, 2.0 * j.y));
    float coherence = dif / (sum + 1e-6);
    float s = coherence * coherence * clamp((sqrt(sum) - 0.004) / 0.02, 0.0, 1.0);
    vec2 n = vec2(1.0, 0.0);
    if (s > 0.0) {
        // half of the angle of (j.x - j.z, 2 j.y), taken from the longer of two equal forms
        vec2 h = j.x >= j.z ? vec2(dif + j.x - j.z, 2.0 * j.y) : vec2(2.0 * j.y, dif + j.z - j.x);
        float l = length(h);
        if (l > 1e-12) n = h / l; else s = 0.0;
    }
    float even = 0.0, along = 0.0, weight = 0.0;
    for (int k = 0; k < 16; k++) {
        vec2 d = vec2(ivec2(k & 3, k >> 2) - 1) - f;
        even += cubic(d.x) * cubic(d.y) * t[k];
        float q = dot(d, vec2(-n.y, n.x));
        float w = cubic(dot(d, n)) * exp(-q * q * 0.617) * clamp(2.4 - length(d), 0.0, 1.0);
        along += w * t[k]; weight += w;
    }
    float mn = min(min(t[5], t[6]), min(t[9], t[10])), mx = max(max(t[5], t[6]), max(t[9], t[10]));
    float m = (mx - mn) * 0.1;
    float v = weight > 0.05 ? mix(even, along / weight, s) : even;
    v = clamp(v, mix(mn - m, mn4, s), mix(mx + m, mx4, s));
    frag = vec4(v * uCode.x + uCode.y, 0.0, 0.0, 1.0);
}
"""

    private const val BODY = """
precision highp float;
precision highp int;
precision highp sampler2D;
in vec2 vP;
out vec4 frag;
uniform sampler2D uThermal;   // r: tone-mapped, g: linear position in the range
uniform sampler2D uFine;      // r enlarged, see ENLARGE
uniform vec2 uCode;
uniform int uExact;           // the linear value decides about something here
uniform sampler2D uPalette;
uniform VIS uVisible;
uniform mat3 uToSensor;
uniform mat3 uToVisible;
uniform mat4 uTex;
uniform vec2 uTexel;          // visible texel in upright visible coordinates
uniform int uMode;
uniform int uUpscale;
uniform int uHasVisible;
uniform float uBright;
uniform float uContrast;
uniform int uInvert;
uniform ivec2 uIso;           // mode, solid
uniform vec2 uIsoT;
uniform vec3 uIsoColor;
uniform int uHot;
uniform vec2 uHotT;
uniform float uAlpha;
uniform float uEdge;
uniform vec4 uEdgeColor;      // a: 0 = lighten and darken instead
uniform vec4 uTint;           // a: 0 = natural, 1 = grey, 2 = this colour
uniform vec4 uPip;
uniform int uPipThermal;
uniform float uSplit;
uniform int uSwap;            // the phone camera is the base
uniform int uStacked;
uniform vec2 uPx;             // one output pixel in picture coordinates

const vec2 SIZE = vec2(256.0, 192.0);

vec2 px(ivec2 i) { return texelFetch(uThermal, clamp(i, ivec2(0), ivec2(255, 191)), 0).rg; }

vec4 weights(float f) {
    float f2 = f * f, f3 = f2 * f;
    return vec4(-0.5 * f3 + f2 - 0.5 * f, 1.5 * f3 - 2.5 * f2 + 1.0, -1.5 * f3 + 2.0 * f2 + 0.5 * f, 0.5 * f3 - 0.5 * f2);
}

// Catmull-Rom with limited ringing; along strong edges the value is averaged in edge direction,
// which removes the staircase of the 256 x 192 grid without blurring across the edge.
vec2 bicubic(vec2 uv) {
    vec2 p = uv * SIZE - 0.5;
    ivec2 i = ivec2(floor(p));
    vec2 f = fract(p);
    vec4 wx = weights(f.x), wy = weights(f.y);
    vec2 s = vec2(0.0);
    vec2 t00, t10, t01, t11;
    for (int y = 0; y < 4; y++) {
        vec2 a = px(i + ivec2(-1, y - 1)), b = px(i + ivec2(0, y - 1)), c = px(i + ivec2(1, y - 1)), d = px(i + ivec2(2, y - 1));
        s += wy[y] * (wx.x * a + wx.y * b + wx.z * c + wx.w * d);
        if (y == 1) { t00 = b; t10 = c; }
        if (y == 2) { t01 = b; t11 = c; }
    }
    vec2 mn = min(min(t00, t10), min(t01, t11)), mx = max(max(t00, t10), max(t01, t11));
    vec2 m = (mx - mn) * 0.12;
    s = clamp(s, mn - m, mx + m);
    vec2 g = 0.5 * vec2(t10.r + t11.r - t00.r - t01.r, t01.r + t11.r - t00.r - t10.r);
    float l = length(g);
    float k = smoothstep(0.02, 0.12, l);
    if (k > 0.0) {
        vec2 dir = vec2(-g.y, g.x) / l / SIZE;
        vec2 e = 0.25 * (texture(uThermal, uv + dir * 0.6).rg + texture(uThermal, uv - dir * 0.6).rg
            + texture(uThermal, uv + dir * 1.3).rg + texture(uThermal, uv - dir * 1.3).rg);
        s = mix(s, 0.55 * s + 0.45 * e, k);
        s.g = clamp(s.g, mn.g - m.g, mx.g + m.g);
    }
    return s;
}

bool inside(vec2 a) { return a.x >= 0.0 && a.y >= 0.0 && a.x <= 1.0 && a.y <= 1.0; }

// Pixels without a defined temperature carry a very low marker, see ToneMapper.
bool band(int mode, float v, vec2 t) {
    if (v < -45000.0) return false;
    if (mode == 1) return v >= t.y;
    if (mode == 2) return v <= t.x;
    if (mode == 3) return v >= t.x && v <= t.y;
    if (mode == 4) return v < t.x || v > t.y;
    return false;
}

vec2 sampleThermal(vec2 uv) {
    ivec2 n = ivec2(floor(uv * SIZE));
    if (uUpscale == 0) return px(n);
    if (uUpscale == 2 && uExact == 0) return vec2((texture(uFine, uv).r - uCode.y) / uCode.x, texture(uThermal, uv).g);
    vec2 v = uUpscale == 1 ? texture(uThermal, uv).rg : vec2((texture(uFine, uv).r - uCode.y) / uCode.x, bicubic(uv).g);
    ivec2 i = ivec2(floor(uv * SIZE - 0.5));
    float mn = min(min(px(i).g, px(i + ivec2(1, 0)).g), min(px(i + ivec2(0, 1)).g, px(i + ivec2(1, 1)).g));
    if (mn < -45000.0) v.g = px(n).g;
    return v;
}

float tone(float v) {
    v = clamp((v - 0.5) * uContrast + 0.5 + uBright, 0.0, 1.0);
    return uInvert == 1 ? 1.0 - v : v;
}

vec3 thermal(vec2 p, out float linear) {
    vec2 uv = (uToSensor * vec3(p, 1.0)).xy;
    linear = 0.0;
    if (!inside(uv)) return vec3(0.0);
    vec2 v = sampleThermal(uv);
    linear = v.g;
    float d = tone(v.r);
    vec3 c = texture(uPalette, vec2((d * 255.0 + 0.5) / 256.0, 0.5)).rgb;
    if (uIso.x > 0) {
        bool hit = band(uIso.x, v.g, uIsoT);
        if (uIso.y == 1) { if (hit) c = uIsoColor * (0.72 + 0.28 * d); }
        else if (!hit) c = vec3(tone(v.r) * 0.8);
    }
    return c;
}

vec4 visAt(vec2 uv) {
    if (uHasVisible == 0 || !inside(uv)) return vec4(0.05, 0.05, 0.055, 0.0);
    return vec4(texture(uVisible, (uTex * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy).rgb, 1.0);
}

vec4 visible(vec2 p) { return visAt((uToVisible * vec3(p, 1.0)).xy); }

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

// Fine structure of the visible picture: difference to the surroundings at two scales.
float detail(vec2 p) {
    vec2 uv = (uToVisible * vec3(p, 1.0)).xy;
    vec4 c = visAt(uv);
    if (c.a == 0.0) return 0.0;
    float m = 0.0;
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.7853981;
        vec2 o = vec2(cos(a), sin(a)) * uTexel;
        // The border of the picture is no outline.
        vec4 n = visAt(uv + o * 1.6), f = visAt(uv + o * 4.0);
        m += luma(n.a > 0.0 ? n.rgb : c.rgb) + luma(f.a > 0.0 ? f.rgb : c.rgb);
    }
    return clamp((luma(c.rgb) - m / 16.0) * 5.0, -0.7, 0.7);
}

// Phone camera picture as it is mixed in: the colour takes the place of white.
vec3 tinted(vec3 c, float grey) {
    if (uTint.a < 0.5) return mix(c, vec3(luma(c)), grey);
    return luma(c) * (uTint.a < 1.5 ? vec3(1.0) : uTint.rgb);
}

// Smoothed slope of the tone-mapped thermal picture, about one sensor pixel wide.
vec2 slope(vec2 uv) {
    vec2 o = 0.9 / SIZE;
    float a = texture(uThermal, uv - o).r, b = texture(uThermal, uv + vec2(o.x, -o.y)).r;
    float c = texture(uThermal, uv + vec2(-o.x, o.y)).r, d = texture(uThermal, uv + o).r;
    return 0.5 * vec2(b + d - a - c, c + d - a - b);
}

// Outline of warm areas: a thin line where the temperature changes fastest. rgb: colour of the warm side, a: strength.
vec4 outline(vec2 p) {
    vec2 uv = (uToSensor * vec3(p, 1.0)).xy;
    if (uEdge <= 0.0 || !inside(uv)) return vec4(0.0);
    vec2 g = slope(uv);
    float l = length(g);
    float low = mix(0.16, 0.035, uEdge);
    if (l < low) return vec4(0.0);
    vec2 n = g / l;
    float before = length(slope(uv - n / SIZE)), after = length(slope(uv + n / SIZE));
    float bend = before - 2.0 * l + after;
    if (bend > -1e-4) return vec4(0.0);
    float off = 0.5 * (before - after) / bend; // distance to the steepest point in sensor pixels
    float w = mix(0.35, 0.7, uEdge);
    float a = (1.0 - smoothstep(0.6 * w, 1.2 * w, abs(off))) * smoothstep(low, 1.6 * low, l);
    if (uEdgeColor.a > 0.5) return vec4(uEdgeColor.rgb, a);
    float warm = texture(uThermal, uv + n * 2.0 / SIZE).r;
    return vec4(texture(uPalette, vec2((tone(warm) * 255.0 + 0.5) / 256.0, 0.5)).rgb, a);
}

float line(float d, float w) { return 1.0 - smoothstep(0.7 * w, 1.6 * w, abs(d)); }

void main() {
    float t;
    vec3 c;
    if (uMode == 0) c = thermal(vP, t);
    else if (uMode == 1) c = visible(vP).rgb;
    else if (uMode == 2) {
        c = thermal(vP, t);
        vec4 v = visible(vP);
        // Swapped, only what is warm covers the phone camera's picture.
        float a = uSwap == 1 ? clamp(2.0 * uAlpha * smoothstep(0.05, 0.75, t), 0.0, 1.0) : uAlpha;
        c = mix(tinted(v.rgb, 0.0), c, v.a == 0.0 ? 1.0 : a);
    } else if (uMode == 3) {
        c = thermal(vP, t);
        vec4 v = uSwap == 1 ? visible(vP) : vec4(0.0);
        if (v.a > 0.0) {
            vec4 o = outline(vP);
            frag = vec4(mix(tinted(v.rgb, 0.0), o.rgb, o.a), 1.0);
            return;
        }
        float d = detail(vP) * uEdge * 1.6;
        c = uEdgeColor.a < 0.5 ? clamp(c + d, 0.0, 1.0) : mix(c, uEdgeColor.rgb, clamp(abs(d) * 1.6, 0.0, 1.0));
    } else if (uMode == 4) {
        c = thermal(vP, t);
        vec4 v = visible(vP);
        if (v.a > 0.0 && band(uHot, t, uHotT) == (uSwap == 1)) c = tinted(v.rgb, 1.0) * 0.9;
    } else if (uMode == 5) {
        vec2 q = (vP - uPip.xy) / uPip.zw;
        bool in1 = inside(q);
        vec2 s = in1 ? q : vP;
        c = (in1 == (uPipThermal == 1)) ? thermal(s, t) : visible(s).rgb;
        vec2 e = (0.5 - abs(q - 0.5)) * uPip.zw / uPx;
        float b = min(e.x, e.y);
        if (b > -2.0 && b < 1.0) c = vec3(0.92);
    } else if (uMode == 6) {
        vec2 q = uStacked == 1 ? vec2(vP.x, vP.y * 2.0) : vec2(vP.x * 2.0, vP.y);
        bool first = uStacked == 1 ? vP.y < 0.5 : vP.x < 0.5;
        if (!first) q -= uStacked == 1 ? vec2(0.0, 1.0) : vec2(1.0, 0.0);
        c = first == (uSwap == 0) ? thermal(q, t) : visible(q).rgb;
        float d = uStacked == 1 ? (vP.y - 0.5) / uPx.y : (vP.x - 0.5) / uPx.x;
        c = mix(c, vec3(0.0), line(d, 1.5));
    } else if (uMode == 7) {
        c = (vP.x < uSplit) == (uSwap == 0) ? thermal(vP, t) : visible(vP).rgb;
        c = mix(c, vec3(1.0), line((vP.x - uSplit) / uPx.x, 1.5));
    } else {
        c = thermal(vP, t);
        vec4 v = visible(vP);
        c = clamp(mix(v.rgb, c, v.a == 0.0 ? 1.0 : 0.5) + detail(vP) * 1.2, 0.0, 1.0);
    }
    frag = vec4(c, 1.0);
}
"""

    const val OVERLAY_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vP;
out vec4 frag;
uniform sampler2D uOverlay;
void main() { frag = texture(uOverlay, vP); }
"""
}
