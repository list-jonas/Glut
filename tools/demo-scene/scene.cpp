// Renders the scene of the demo mode: a house on a winter evening, once as temperatures and once as a photo.
// Both pictures come from the same geometry, so the combined views of the app line up.
//
//   clang++ -O3 -ffast-math -std=c++17 scene.cpp -o scene
//   ./scene thermal 680 510 24 demo_thermal.bin     little-endian u16, 1/100 K
//   ./scene visible 1360 1020 96 demo_visible.ppm
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>
#include <vector>

struct V { float x, y, z; };
static V operator+(V a, V b) { return {a.x + b.x, a.y + b.y, a.z + b.z}; }
static V operator-(V a, V b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
static V operator*(V a, float s) { return {a.x * s, a.y * s, a.z * s}; }
static V operator*(V a, V b) { return {a.x * b.x, a.y * b.y, a.z * b.z}; }
static float dot(V a, V b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
static float len(V a) { return std::sqrt(dot(a, a)); }
static V norm(V a) { return a * (1 / len(a)); }
static V cross(V a, V b) { return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x}; }
static float clampf(float x, float a = 0, float b = 1) { return std::min(b, std::max(a, x)); }
static float smooth(float a, float b, float x) { x = clampf((x - a) / (b - a)); return x * x * (3 - 2 * x); }
static float mix(float a, float b, float k) { return a + (b - a) * k; }
static V mix(V a, V b, float k) { return a * (1 - k) + b * k; }
static float gauss(float x, float s) { return std::exp(-x * x / (2 * s * s)); }

struct Rng { uint32_t s; float f() { s ^= s << 13; s ^= s >> 17; s ^= s << 5; return (s >> 8) * (1.f / 16777216.f); } };

static float hash(int x, int y, int z) {
    uint32_t h = uint32_t(x) * 374761393u + uint32_t(y) * 668265263u + uint32_t(z) * 2147483647u;
    h = (h ^ (h >> 13)) * 1274126177u; h ^= h >> 16;
    return (h & 0xFFFFFF) / 16777216.f;
}
static float noise(V p) {
    int x = std::floor(p.x), y = std::floor(p.y), z = std::floor(p.z);
    float u = p.x - x, v = p.y - y, w = p.z - z;
    u = u * u * (3 - 2 * u); v = v * v * (3 - 2 * v); w = w * w * (3 - 2 * w);
    auto h = [&](int a, int b, int c) { return hash(x + a, y + b, z + c); };
    return mix(mix(mix(h(0,0,0), h(1,0,0), u), mix(h(0,1,0), h(1,1,0), u), v), mix(mix(h(0,0,1), h(1,0,1), u), mix(h(0,1,1), h(1,1,1), u), v), w);
}
static float fbm(V p) { return noise(p) * .5f + noise(p * 2.1f) * .28f + noise(p * 4.3f) * .15f + noise(p * 8.9f) * .07f; }

// ---- distance functions ----
static float box(V p, V c, V b, float r = 0) {
    V q{std::fabs(p.x - c.x) - b.x + r, std::fabs(p.y - c.y) - b.y + r, std::fabs(p.z - c.z) - b.z + r};
    V m{std::max(q.x, 0.f), std::max(q.y, 0.f), std::max(q.z, 0.f)};
    return len(m) + std::min(0.f, std::max(q.x, std::max(q.y, q.z))) - r;
}
static float capsule(V p, V a, V b, float ra, float rb) {
    V pa = p - a, ba = b - a; float h = clampf(dot(pa, ba) / dot(ba, ba));
    return len(pa - ba * h) - mix(ra, rb, h);
}
static float ball(V p, V c, V r) { V q = p - c; float k = len({q.x / r.x, q.y / r.y, q.z / r.z}); return (k - 1) * std::min(r.x, std::min(r.y, r.z)); }
static float smin(float a, float b, float k) { float h = clampf(.5f + .5f * (b - a) / k); return mix(b, a, h) - k * h * (1 - h); }

enum Mat { SKY, GROUND, WALL, GLASS, FRAME, DOOR, ROOF, CHIMNEY, POT, GARAGE, STONE, LAMP, PAINT, CARGLASS, TYRE, RIM, LIGHT, TRIM, SKIN, HAIR, JACKET, TROUSERS, SHOE, DOG, LEAF, WOOD, GUTTER };
struct Hit { float d; int m; };
static void add(Hit& h, float d, int m) { if (d < h.d) h = {d, m}; }

struct Window { float x, y, w, h; bool side; int kind; };
static const Window WINDOWS[] = {
    {-3.4f, 4.05f, .62f, .68f, false, 0}, {-.5f, 4.05f, .62f, .68f, false, 1}, {2.4f, 4.05f, .62f, .68f, false, 2},
    {-3.2f, 1.6f, .85f, .72f, false, 3}, {2.3f, 1.6f, .85f, .72f, false, 3},
    {2.3f, 4.05f, .58f, .68f, true, 2}, {5.6f, 4.05f, .58f, .68f, true, 0}, {2.3f, 1.6f, .7f, .72f, true, 3}, {5.6f, 1.6f, .7f, .72f, true, 0}, {4.f, 6.55f, .38f, .42f, true, 2},
};
/** Front windows lie in the plane z = 0, side windows in x = -5. Local: across, up, depth into the house. */
static V windowLocal(const Window& w, V p) { return w.side ? V{p.z - w.x, p.y - w.y, p.x + 5.f} : V{p.x - w.x, p.y - w.y, p.z}; }

static const V CAR{6.4f, 0, -2.75f}, MAN{-9.75f, 0, -9.3f};
static float roofPlanes(V p) { return std::max(.8f * (p.y - 5.4f) - .6f * p.z, .8f * (p.y - 5.4f) + .6f * (p.z - 8.f)); }

static V turn(V p, float a) { float c = std::cos(a), s = std::sin(a); return {c * p.x + s * p.z, p.y, -s * p.x + c * p.z}; }

static void house(V p, Hit& h) {
    float body = std::max(box(p, {-.5f, 4.5f, 4}, {4.5f, 4.5f, 4}), roofPlanes(p));
    if (body < .6f) {
        for (auto& w : WINDOWS) body = std::max(body, -box(windowLocal(w, p), {0, 0, 0}, {w.w, w.h, .16f}));
        body = std::max(body, -box(p, {-.5f, 1.3f, 0}, {.56f, 1.12f, .2f}));
        for (auto& w : WINDOWS) {
            V q = windowLocal(w, p);
            if (std::fabs(q.x) > w.w + .7f || std::fabs(q.y) > w.h + .7f) continue;
            add(h, box(q, {0, 0, .16f}, {w.w, w.h, .04f}), GLASS);
            float f = box(q, {0, 0, .1f}, {w.w, w.h, .04f});
            f = std::max(f, -box(q, {0, 0, .1f}, {w.w - .08f, w.h - .08f, .2f}));
            f = std::min(f, box(q, {0, 0, .1f}, {.035f, w.h, .035f}));
            if (w.kind != 3) f = std::min(f, box(q, {0, w.h * .3f, .1f}, {w.w, .025f, .03f}));
            f = std::min(f, box(q, {0, -w.h - .03f, -.03f}, {w.w + .1f, .035f, .12f}));
            add(h, f, FRAME);
        }
        add(h, box(p, {-.5f, 1.28f, .16f}, {.5f, 1.08f, .04f}), DOOR);
        add(h, std::max(box(p, {-.5f, 1.3f, .12f}, {.56f, 1.12f, .05f}), -box(p, {-.5f, 1.26f, .1f}, {.47f, 1.08f, .3f})), FRAME);
    }
    add(h, body, WALL);
    float r = roofPlanes(p);
    float roof = std::max(std::max(r - .24f, -r), std::max(std::fabs(p.x + .5f) - 4.95f, 5.02f - p.y));
    add(h, roof, ROOF);
    add(h, capsule(p, {-5.45f, 5.03f, -.55f}, {4.45f, 5.03f, -.55f}, .075f, .075f), GUTTER);
    add(h, capsule(p, {4.2f, 5.f, -.1f}, {4.2f, .1f, -.1f}, .05f, .05f), GUTTER);
    add(h, box(p, {1.6f, 8.4f, 3.3f}, {.42f, 1.35f, .36f}), CHIMNEY);
    add(h, box(p, {1.6f, 9.8f, 3.3f}, {.5f, .07f, .44f}), CHIMNEY);
    add(h, std::min(capsule(p, {1.42f, 9.8f, 3.3f}, {1.42f, 10.1f, 3.3f}, .11f, .1f), capsule(p, {1.8f, 9.8f, 3.3f}, {1.8f, 10.05f, 3.3f}, .11f, .1f)), POT);
    add(h, box(p, {-.5f, 2.72f, -.55f}, {1.05f, .06f, .62f}), GUTTER);
    add(h, std::min(box(p, {-.5f, .05f, -.55f}, {1.1f, .06f, .65f}), box(p, {-.5f, .12f, -.3f}, {.85f, .1f, .38f})), STONE);
    add(h, capsule(p, {.38f, 2.05f, -.12f}, {.38f, 2.2f, -.12f}, .075f, .075f), LAMP);
    // garage
    float g = box(p, {6.5f, 1.45f, 4.2f}, {2.5f, 1.45f, 3.2f});
    g = std::max(g, -box(p, {6.55f, 1.12f, 1.f}, {1.65f, 1.12f, .14f}));
    add(h, g, WALL);
    add(h, box(p, {6.55f, 1.12f, 1.16f}, {1.65f, 1.12f, .04f}), GARAGE);
    add(h, box(p, {6.55f, 2.98f, 4.1f}, {2.68f, .1f, 3.45f}), GUTTER);
}

static void car(V w, Hit& h) {
    V p = w - CAR; // front looks to -z
    float ax = std::fabs(p.x);
    V q{ax, p.y, p.z};
    float bound = box(p, {0, .75f, 0}, {.95f, .75f, 2.2f});
    if (bound > .8f) { add(h, bound + .05f, PAINT); return; }
    float tuck = .1f * smooth(1.2f, 2.15f, std::fabs(p.z));
    float hood = .9f - .13f * smooth(-.9f, -2.1f, p.z);
    float body = box({q.x + tuck, p.y, p.z}, {0, (hood + .24f) / 2, 0}, {.88f, (hood - .24f) / 2, 2.12f}, .13f);
    // cabin: windscreen, rear window and sides lean inwards
    float cabin = std::max(p.y - 1.47f, .8f - p.y);
    cabin = std::max(cabin, -.58f * (p.z + .95f) + .81f * (p.y - .88f));
    cabin = std::max(cabin, .62f * (p.z - 1.95f) + .78f * (p.y - .88f));
    cabin = std::max(cabin, .96f * (ax - .8f) + .27f * (p.y - .88f));
    body = smin(body, cabin + .04f, .07f);
    for (float z : {-1.32f, 1.3f}) {
        float dy = p.y - .33f, dz = p.z - z, r = std::sqrt(dy * dy + dz * dz);
        body = std::max(body, -std::max(r - .4f, .55f - ax));
        add(h, std::max(r - .325f, std::fabs(ax - .74f) - .11f) - .015f, r < .21f ? RIM : TYRE);
    }
    int m = PAINT;
    if (p.y > .95f && p.y < 1.4f) {
        bool front = -.58f * (p.z + .95f) + .81f * (p.y - .88f) > -.09f && ax < .66f, back = .62f * (p.z - 1.95f) + .78f * (p.y - .88f) > -.09f && ax < .62f;
        bool side = ax > .6f && p.z > -.62f + (p.y - .95f) * 1.1f && p.z < 1.5f - (p.y - .95f) * .9f && std::fabs(p.z - .42f) > .05f;
        if (front || back || side) m = CARGLASS;
    }
    if (p.z < -1.85f) {
        if (p.y > .56f && p.y < .74f && ax > .48f) m = LIGHT;
        else if (p.y > .3f && p.y < .62f && ax < .44f) m = TRIM;
    }
    if (p.y < .32f) m = TRIM;
    add(h, body, m);
    add(h, box(q, {.95f, .98f, -.62f}, {.09f, .06f, .05f}, .03f), PAINT);
}

static void man(V w, Hit& h) {
    V p = turn(w - MAN, -.62f); // walks towards the camera
    float bound = box(p, {.35f, .9f, -.2f}, {1.1f, .95f, .75f});
    if (bound > .7f) { add(h, bound + .05f, JACKET); return; }
    float head = smin(ball(p, {0, 1.63f, -.02f}, {.082f, .115f, .1f}), ball(p, {0, 1.57f, -.045f}, {.058f, .07f, .065f}), .03f);
    head = smin(head, ball(p, {0, 1.615f, -.12f}, {.016f, .03f, .025f}), .02f);
    add(h, head, SKIN);
    add(h, capsule(p, {0, 1.42f, 0}, {0, 1.55f, 0}, .058f, .052f), SKIN);
    add(h, std::max(ball(p, {0, 1.655f, .012f}, {.094f, .118f, .112f}), -(p.y - 1.655f + (p.z + .04f) * -.75f)), HAIR);
    // jacket
    float j = smin(ball(p, {0, 1.24f, 0}, {.215f, .24f, .135f}), ball(p, {0, .98f, 0}, {.185f, .2f, .13f}), .12f);
    j = smin(j, capsule(p, {-.13f, 1.4f, 0}, {.13f, 1.4f, 0}, .075f, .075f), .06f);
    j = smin(j, capsule(p, {-.2f, 1.37f, 0}, {-.265f, 1.1f, .05f}, .073f, .062f), .05f);
    j = smin(j, capsule(p, {-.265f, 1.1f, .05f}, {-.25f, .87f, -.04f}, .06f, .05f), .03f);
    j = smin(j, capsule(p, {.2f, 1.37f, 0}, {.27f, 1.1f, .03f}, .073f, .062f), .05f);
    j = smin(j, capsule(p, {.27f, 1.1f, .03f}, {.33f, .93f, -.17f}, .06f, .05f), .03f);
    add(h, j + .006f * std::sin(p.y * 46 + p.x * 6), JACKET);
    add(h, std::min(smin(ball(p, {-.247f, .795f, -.05f}, {.036f, .065f, .045f}), capsule(p, {-.247f, .79f, -.05f}, {-.24f, .73f, -.07f}, .022f, .016f), .02f), ball(p, {.34f, .885f, -.22f}, {.042f, .05f, .05f})), SKIN);
    // legs, one step ahead of the other
    float l = smin(capsule(p, {-.09f, .92f, 0}, {-.1f, .5f, -.13f}, .1f, .072f), capsule(p, {-.1f, .5f, -.13f}, {-.1f, .1f, -.15f}, .072f, .055f), .04f);
    l = std::min(l, smin(capsule(p, {.09f, .92f, 0}, {.1f, .5f, .04f}, .1f, .072f), capsule(p, {.1f, .5f, .04f}, {.1f, .13f, .24f}, .072f, .055f), .04f));
    add(h, l, TROUSERS);
    add(h, std::min(capsule(p, {-.1f, .05f, -.1f}, {-.105f, .04f, -.28f}, .055f, .045f), capsule(p, {.1f, .1f, .25f}, {.105f, .045f, .12f}, .052f, .045f)), SHOE);
    // dog on a lead
    V d = p - V{.98f, 0, -.3f}; d = turn(d, .55f);
    float g = smin(capsule(d, {0, .44f, .24f}, {0, .47f, -.18f}, .105f, .125f), capsule(d, {0, .52f, -.22f}, {0, .68f, -.36f}, .085f, .07f), .06f);
    g = smin(g, ball(d, {0, .72f, -.4f}, {.075f, .075f, .095f}), .03f);
    g = smin(g, capsule(d, {0, .7f, -.46f}, {0, .685f, -.56f}, .042f, .032f), .03f);
    g = smin(g, std::min(capsule(d, {-.055f, .76f, -.36f}, {-.075f, .84f, -.345f}, .026f, .01f), capsule(d, {.055f, .76f, -.36f}, {.075f, .84f, -.345f}, .026f, .01f)), .02f);
    g = smin(g, capsule(d, {0, .5f, .32f}, {0, .68f, .5f}, .032f, .018f), .04f);
    for (float s : {-1.f, 1.f}) {
        g = smin(g, capsule(d, {.065f * s, .4f, -.2f}, {.065f * s, .04f, -.2f - .07f * s}, .045f, .028f), .04f);
        g = smin(g, capsule(d, {.065f * s, .4f, .24f}, {.065f * s, .04f, .28f + .08f * s}, .055f, .028f), .04f);
    }
    add(h, g, DOG);
    add(h, capsule(p, {.34f, .885f, -.22f}, {.8f, .62f, -.52f}, .008f, .008f), TROUSERS);
}

static void spruce(V p, V c, float height, float radius, Hit& h) {
    V q = p - c; float r = std::sqrt(q.x * q.x + q.z * q.z), k = clampf(q.y / height);
    float bound = std::max(r - radius * 1.25f, q.y - height - .3f);
    if (bound > 1.2f) { add(h, bound, LEAF); return; }
    float a = std::atan2(q.z, q.x), row = q.y * 1.9f, f = row - std::floor(row);
    float edge = radius * std::pow(1 - k, .85f) * (.68f + .42f * (1 - f)) * (1 + .13f * std::sin(a * 9 + std::floor(row) * 2.4f)) + .03f;
    float d = (r - edge) * .5f - .22f * (fbm(q * 3.4f) - .5f);
    add(h, std::max(std::max(d, .5f - q.y) * .75f, q.y - height * .985f), LEAF);
    add(h, std::max(r - .16f, q.y - 1.f), WOOD);
}
static void bush(V p, V c, V r, Hit& h) {
    float d = ball(p, c, r);
    if (d < .5f) d = (d - .26f * (fbm(p * 5.f) - .45f)) * .6f;
    add(h, d, LEAF);
}

static Hit scene(V p) {
    Hit h{p.y, GROUND};
    house(p, h); car(p, h); man(p, h);
    spruce(p, {-11.5f, 0, 13.5f}, 9.5f, 2.5f, h); spruce(p, {-15.5f, 0, 17.f}, 7.5f, 2.2f, h); spruce(p, {13.8f, 0, 9.5f}, 11.f, 2.9f, h);
    bush(p, {-4.5f, .4f, -.95f}, {.65f, .6f, .5f}, h); bush(p, {-2.7f, .32f, -.9f}, {.6f, .5f, .45f}, h); bush(p, {2.3f, .34f, -.95f}, {.95f, .52f, .45f}, h);
    bush(p, {-5.9f, .45f, 6.6f}, {.6f, .75f, .9f}, h);
    return h;
}

static bool march(V o, V d, float far, float& t, int& m, float eps = .0012f) {
    t = .004f;
    for (int i = 0; i < 220 && t < far; i++) {
        Hit h = scene(o + d * t);
        if (h.d < eps * (1 + t * .25f)) { m = h.m; return true; }
        t += h.d * .92f;
    }
    m = SKY; return false;
}
static V normalAt(V p) {
    const float e = .0025f;
    V a{1, -1, -1}, b{-1, -1, 1}, c{-1, 1, -1}, d{1, 1, 1};
    return norm(a * scene(p + a * e).d + b * scene(p + b * e).d + c * scene(p + c * e).d + d * scene(p + d * e).d);
}
static V around(V n, Rng& r) {
    float u = r.f() * 6.2831853f, z = r.f() * 2 - 1, s = std::sqrt(std::max(0.f, 1 - z * z));
    return norm(n * 1.0005f + V{s * std::cos(u), s * std::sin(u), z});
}

/** Wooded hills on the horizon, as height above it. */
static float hills(V d) {
    float a = std::atan2(d.x, d.z);
    return .035f + .03f * std::sin(a * 3.1f + .6f) + .014f * std::sin(a * 8.f) + .012f * noise({a * 90, 0, 0}) + .007f * noise({a * 260, 5, 0});
}

static const Window* windowAt(V p, V& q) {
    for (auto& w : WINDOWS) { q = windowLocal(w, p); if (std::fabs(q.x) < w.w + .02f && std::fabs(q.y) < w.h + .02f && std::fabs(q.z) < .35f) return &w; }
    return nullptr;
}

// ---- temperatures in °C ----
static float skyTemp(V d) {
    if (d.y < hills(d)) return -1.8f + .8f * noise(d * 60.f);
    return -5.f - 9.f * smooth(0, .75f, d.y) + 2.6f * (fbm({d.x * 3.2f, d.y * 7, d.z * 3.2f}) - .5f);
}
static float wallTemp(V p) {
    bool garage = p.x > 4.05f;
    float t = garage ? 1.6f : 5.2f;
    t += .7f * (fbm(p * 1.1f) - .5f) + .25f * (noise(p * 7.f) - .5f);
    t += 1.6f * smooth(.45f, .25f, p.y); // plinth
    if (garage) return t;
    t += 1.5f * gauss(p.y - 2.82f, .1f) + 1.1f * smooth(4.6f, 5.3f, p.y) * (p.x > -4.9f ? 1 : 0); // floor slab, warm air under the eaves
    if (p.x < -4.9f) t += 1.f * gauss(roofPlanes(p) + .1f, .14f) + 1.2f * gauss(p.y - 5.35f, .1f); // verge and ceiling
    t -= .9f * std::exp(-std::max(0.f, std::min(std::fabs(p.x + 5), std::fabs(p.x - 4)) + std::fabs(p.z)) / .25f); // outer corner
    for (auto& w : WINDOWS) {
        V q = windowLocal(w, p);
        if (std::fabs(q.z) > .3f) continue;
        float dx = std::max(0.f, std::fabs(q.x) - w.w), dy = std::max(0.f, std::fabs(q.y) - w.h);
        t += 1.3f * std::exp(-std::sqrt(dx * dx + dy * dy) / .13f);
        if (w.kind == 3) t += 3.2f * smooth(w.w + .1f, w.w - .25f, std::fabs(q.x)) * gauss(q.y + 1.05f, .19f); // radiator behind the wall
        if (w.kind == 1 && q.y > w.h) t += 7.f * std::exp(-(q.y - w.h) / .38f) * gauss(q.x, .3f + .25f * (q.y - w.h)); // tilted window
    }
    return t;
}
static float temperature(V p, V n, V d, int m, float open) {
    V q, c = p - CAR, b = turn(p - MAN, -.62f);
    float fine = noise(p * 11.f) - .5f;
    switch (m) {
        case GROUND: {
            float house = len({std::max(0.f, std::fabs(p.x + .5f) - 4.5f), 0, std::max(0.f, std::fabs(p.z - 4) - 4)});
            float under = gauss(std::max(0.f, std::fabs(c.x) - .55f), .28f) * gauss(std::max(0.f, std::fabs(c.z + .7f) - 1.2f), .4f);
            bool paved = (p.x > 4.6f && p.x < 8.6f) || (std::fabs(p.x + .5f + .35f * std::sin(p.z * .5f)) < .75f);
            float t = (paved ? 2.6f : .6f) + 2.2f * std::exp(-house / .7f) + 7 * under - (paved ? 3.f : 4.2f) * open;
            t += paved ? .5f * (fbm(p * 1.3f) - .5f) : 1.7f * (fbm(p * 2.2f) - .5f) + .9f * fine;
            t += 3.f * gauss(p.x + .5f, .7f) * gauss(p.z + .6f, .7f);
            return t;
        }
        case WALL: return wallTemp(p) - 3.f * open;
        case GLASS: {
            auto* w = windowAt(p, q); if (!w) return 8;
            float v = q.y / w->h, base = w->kind == 0 ? 7.6f : w->kind == 2 ? 8.8f : w->kind == 3 ? 10.2f : 11.5f;
            float edge = std::min(w->w - std::fabs(q.x), w->h - std::fabs(q.y));
            float t = base + 1.3f * v + 1.8f * std::exp(-edge / .1f);
            if (w->kind == 1) t += 9.f * smooth(.55f, 1.f, v);
            if (w->kind == 3) t += 2.2f * smooth(0, -1, v);
            return t - 1.6f * open;
        }
        case FRAME: { auto* w = windowAt(p, q); return (w && w->kind == 1 && q.y > 0 ? 11.f : 7.4f) - 2.4f * open; }
        case DOOR: {
            float ex = .5f - std::fabs(p.x + .5f), ey = std::min(p.y - .2f, 2.36f - p.y);
            float panel = (std::fabs(std::fabs(p.x + .5f) - .22f) < .15f && std::fabs(std::fabs(p.y - 1.28f) - .47f) < .32f) ? 1.4f : 0;
            return 7.4f + panel + 5.f * std::exp(-std::max(0.f, ex) / .05f) + 7.f * std::exp(-std::max(0.f, p.y - .2f) / .1f) + 2.f * std::exp(-ey / .06f) - 1.5f * open;
        }
        case ROOF: {
            float t = 2.6f - 6.f * open + .5f * (fbm(p * 1.4f) - .5f);
            float tile = p.y * 5.6f; t -= .75f * smooth(.75f, 1.f, tile - std::floor(tile));
            t += .7f * gauss(std::fmod(std::fabs(p.x + 20.f), .9f) - .45f, .1f); // rafters
            t += 4.f * gauss(p.x - 1.6f, .75f) * gauss(p.y - 7.7f, .5f); // around the chimney
            t += 3.4f * smooth(.45f, .6f, fbm({p.x * .75f + 3.f, p.y * .8f, 2})) * smooth(-1.f, -3.2f, p.x) * smooth(8.2f, 6.8f, p.y); // missing insulation
            return t + .3f * fine;
        }
        case CHIMNEY: return 7.f + 13.f * smooth(7.6f, 9.9f, p.y) + 1.6f * (noise(p * 9.f) - .5f) - 2 * open;
        case POT: return 47.f + 9.f * smooth(9.85f, 10.15f, p.y);
        case GARAGE: { float r = p.y / .56f; r -= std::floor(r); return 2.7f + 1.5f * smooth(.1f, .02f, std::min(r, 1 - r)) + 2.2f * std::exp(-p.y / .07f) - 2.2f * open; }
        case STONE: return 4.2f - 3.f * open + .4f * fine;
        case LAMP: return 34.f;
        case GUTTER: return 1.2f - 4.f * open;
        case PAINT: {
            float t = 2.5f - 5.5f * open;
            t += 21.f * gauss(c.z + 1.42f, .5f) * gauss(c.x, .55f) * smooth(.35f, .8f, c.y) + 9.f * gauss(c.z + 2.1f, .3f) * gauss(c.x, .55f);
            t += 1.8f * smooth(.95f, .7f, c.y) * smooth(-.8f, .4f, c.z);
            float seam = std::min(std::fabs(c.z + .72f), std::min(std::fabs(c.z - .42f), std::fabs(c.z - 1.35f)));
            if (std::fabs(c.x) > .7f) t += 1.8f * gauss(seam, .025f);
            return t;
        }
        case CARGLASS: return 4.6f - 4.5f * open + 1.6f * smooth(1.35f, .95f, c.y);
        case TRIM: return c.z < -1.8f ? 25.f + 7.f * (std::sin(c.y * 95) > 0 ? 1.f : 0.f) - 8.f * std::fabs(c.x) : 9.f;
        case LIGHT: return 13.f;
        case TYRE: { float front = c.z < 0 ? 1.f : 0.f; return 12.f + 4 * front - 2 * open; }
        case RIM: { float z = c.z - (c.z < 0 ? -1.32f : 1.3f), y = c.y - .33f, a = std::atan2(y, z); return (c.z < 0 ? 26.f : 19.f) + 6.f * smooth(-.1f, .4f, std::cos(a * 5)) ; }
        case SKIN: {
            if (b.y < 1.2f) return 27.5f - 3.f * smooth(.8f, .73f, b.y);
            float t = 32.6f + 1.4f * gauss(b.y - 1.655f, .018f) * gauss(std::fabs(b.x) - .032f, .02f) - 3.8f * gauss(b.y - 1.61f, .024f) * gauss(b.x, .02f);
            return t - 1.2f * gauss(b.y - 1.6f, .03f) * gauss(std::fabs(b.x) - .055f, .02f) + (b.y < 1.53f ? 1.f : 0) - 1.2f * open;
        }
        case HAIR: return 22.f - 5.f * open;
        case JACKET: {
            float quilt = .5f + .5f * std::sin(b.y * 46 + b.x * 6);
            return 9.6f + 1.8f * quilt + 6.f * smooth(1.4f, 1.47f, b.y) + 2.f * gauss(b.x, .02f) + 1.7f * (fbm(p * 7.f) - .5f) - 3.f * open;
        }
        case TROUSERS: return 14.f + 3.f * (fbm(p * 8.f) - .5f) + 2.f * gauss(b.y - .8f, .14f) - 3.f * open;
        case SHOE: return 7.5f - 2.f * open;
        case DOG: {
            V e = turn(b - V{.98f, 0, -.3f}, .55f);
            float t = 15.5f + 3.5f * (fbm(p * 13.f) - .5f) - 3.f * open + 5.f * smooth(.3f, .12f, e.y);
            float head = smooth(-.28f, -.38f, e.z) * smooth(.6f, .66f, e.y);
            t += 5.f * head + 8.f * gauss(std::fabs(e.x) - .04f, .018f) * gauss(e.y - .735f, .018f) * head - 9.f * smooth(-.565f, -.585f, e.z);
            return t + 4.f * smooth(.78f, .83f, e.y);
        }
        case LEAF: return .9f - 3.8f * open + 1.8f * (noise(p * 9.f) - .5f) + .8f * std::exp(-std::max(0.f, std::fabs(p.z)) / 1.2f);
        case WOOD: return 1.f;
        default: return skyTemp(d);
    }
}

// ---- photo ----
static V skyColour(V d) {
    float y = d.y;
    if (y < hills(d)) return V{.030f, .038f, .055f} * (.8f + .4f * noise(d * 90.f));
    V low{.95f, .50f, .30f}, mid{.40f, .38f, .52f}, high{.075f, .125f, .27f};
    float west = .45f + .55f * smooth(-.6f, .9f, dot(norm({d.x, 0, d.z}), norm({-.35f, 0, 1})));
    V c = mix(mix(mid, low, west * smooth(.2f, .03f, y)), high, smooth(.06f, .55f, y));
    float cloud = smooth(.5f, .74f, fbm({d.x * 2.6f / (y + .25f), 1.5f, d.z * 2.6f / (y + .25f) * 1.7f}));
    return mix(c, V{.42f, .30f, .36f} * (.55f + .8f * west), cloud * .55f * smooth(0, .15f, y));
}
struct Surface { V colour, glow; float gloss; };
static Surface surface(V p, int m) {
    V q, c = p - CAR, b = turn(p - MAN, -.62f);
    float fine = noise(p * 14.f), rough = fbm(p * 3.f);
    switch (m) {
        case GROUND: {
            bool drive = p.x > 4.6f && p.x < 8.6f && p.z < 1.2f, path = std::fabs(p.x + .5f + .35f * std::sin(p.z * .5f)) < .75f && p.z < 0;
            if (drive || path) {
                float u = p.x * (drive ? 3.6f : 2.6f), v = p.z * (drive ? 5.f : 2.6f); u += .5f * (int(std::floor(v)) & 1);
                float gx = u - std::floor(u), gz = v - std::floor(v), gap = std::min(std::min(gx, 1 - gx), std::min(gz, 1 - gz));
                float s = .75f + .4f * hash(std::floor(u), std::floor(v), 3);
                return {V{.27f, .26f, .25f} * (s * (gap < .05f ? .45f : 1.f)), {0, 0, 0}, 0};
            }
            return {mix(V{.10f, .13f, .05f}, V{.20f, .19f, .09f}, rough) * (.55f + .9f * fine), {0, 0, 0}, 0};
        }
        case WALL: {
            if (p.y < .38f) return {V{.25f, .24f, .24f} * (.85f + .3f * fine), {0, 0, 0}, 0};
            if (p.x > 4.05f) return {V{.55f, .55f, .56f} * (.95f + .1f * fine), {0, 0, 0}, 0};
            return {V{.78f, .72f, .62f} * (.9f + .1f * fine + .1f * rough), {0, 0, 0}, 0};
        }
        case GLASS: {
            auto* w = windowAt(p, q); if (!w) return {{.1f, .1f, .1f}, {0, 0, 0}, .1f};
            float u = q.x / w->w, v = q.y / w->h;
            float curtain = smooth(.45f, .75f, std::fabs(u)) * (.75f + .25f * std::sin(q.x * 70));
            float level = w->kind == 0 ? .10f : w->kind == 2 ? .75f : 1.25f;
            V g = mix(V{1.f, .66f, .31f} * (.75f + .5f * gauss(u - .15f, .35f) * gauss(v - .5f, .5f)), V{.9f, .5f, .22f} * .6f, curtain);
            if (w->kind == 3 && v < -.35f && std::fabs(u + .2f) < .35f) g = g * .55f; // furniture
            return {{.03f, .03f, .03f}, g * level * 1.25f, .12f};
        }
        case FRAME: return {{.82f, .82f, .80f}, {0, 0, 0}, .04f};
        case DOOR: {
            bool panel = std::fabs(std::fabs(p.x + .5f) - .22f) < .15f && std::fabs(std::fabs(p.y - 1.28f) - .47f) < .32f;
            if (panel && p.y > 1.4f) return {{.05f, .05f, .05f}, V{1.f, .62f, .3f} * 1.1f, .1f};
            if (std::fabs(p.x + .1f) < .03f && std::fabs(p.y - 1.2f) < .1f) return {{.7f, .65f, .5f}, {0, 0, 0}, .3f};
            return {V{.05f, .15f, .13f} * (panel ? .7f : 1.f), {0, 0, 0}, .05f};
        }
        case ROOF: {
            float r = p.y * 5.6f, row = std::floor(r), u = p.x * 4.2f + .5f * (int(row) & 1), f = r - row, g = u - std::floor(u);
            float s = .72f + .5f * hash(std::floor(u), row, p.z > 4 ? 1 : 0);
            return {V{.30f, .115f, .075f} * (s * (f > .84f ? .4f : 1.f) * (.75f + .35f * std::sin(g * 3.1416f))), {0, 0, 0}, .02f};
        }
        case CHIMNEY: { float r = p.y * 11, u = (p.x + p.z) * 4.5f + .5f * (int(std::floor(r)) & 1); bool gap = r - std::floor(r) < .14f || u - std::floor(u) < .07f; return {gap ? V{.4f, .37f, .34f} : V{.36f, .15f, .1f} * (.75f + .5f * hash(std::floor(u), std::floor(r), 7)), {0, 0, 0}, 0}; }
        case POT: return {{.42f, .2f, .13f}, {0, 0, 0}, 0};
        case GARAGE: { float r = p.y / .56f; r -= std::floor(r); return {V{.62f, .64f, .66f} * (std::min(r, 1 - r) < .035f ? .4f : 1.f), {0, 0, 0}, .04f}; }
        case STONE: return {V{.42f, .41f, .39f} * (.85f + .3f * fine), {0, 0, 0}, 0};
        case LAMP: return {{.1f, .1f, .1f}, V{1.f, .75f, .42f} * 9.f, 0};
        case GUTTER: return {{.20f, .20f, .21f}, {0, 0, 0}, .08f};
        case PAINT: {
            float seam = std::min(std::fabs(c.z + .72f), std::min(std::fabs(c.z - .42f), std::fabs(c.z - 1.35f)));
            bool line = std::fabs(c.x) > .7f && seam < .012f && c.y < .97f;
            return {line ? V{.01f, .01f, .01f} : V{.03f, .13f, .30f}, {0, 0, 0}, .22f};
        }
        case CARGLASS: return {{.012f, .014f, .016f}, {0, 0, 0}, .35f};
        case TRIM: return {{.02f, .02f, .02f}, {0, 0, 0}, .04f};
        case LIGHT: return {{.6f, .62f, .65f}, V{.25f, .26f, .3f}, .3f};
        case TYRE: return {{.018f, .018f, .018f}, {0, 0, 0}, 0};
        case RIM: { float z = c.z - (c.z < 0 ? -1.32f : 1.3f), a = std::atan2(c.y - .33f, z); return {V{.5f, .52f, .55f} * (std::cos(a * 5) > -.1f ? 1.f : .12f), {0, 0, 0}, .2f}; }
        case SKIN: {
            V s{.62f, .40f, .29f};
            if (b.y > 1.5f) {
                if (std::fabs(std::fabs(b.x) - .033f) < .013f && std::fabs(b.y - 1.652f) < .007f && b.z < -.05f) s = {.04f, .03f, .03f};
                if (std::fabs(std::fabs(b.x) - .033f) < .02f && std::fabs(b.y - 1.676f) < .005f && b.z < -.05f) s = {.12f, .08f, .06f};
                if (std::fabs(b.x) < .024f && std::fabs(b.y - 1.567f) < .005f && b.z < -.05f) s = {.38f, .15f, .13f};
            }
            return {s, {0, 0, 0}, .02f};
        }
        case HAIR: return {{.09f, .055f, .035f}, {0, 0, 0}, .02f};
        case JACKET: return {V{.80f, .30f, .05f} * (std::fabs(b.x) < .008f && b.z < 0 ? .3f : 1.f), {0, 0, 0}, .02f};
        case TROUSERS: return {V{.06f, .08f, .13f} * (.8f + .4f * fine), {0, 0, 0}, 0};
        case SHOE: return {{.32f, .3f, .28f}, {0, 0, 0}, 0};
        case DOG: { V e = turn(b - V{.98f, 0, -.3f}, .55f); V f = V{.42f, .25f, .12f} * (.7f + .5f * noise(p * 30.f)); if (e.z < -.575f || (std::fabs(std::fabs(e.x) - .04f) < .013f && std::fabs(e.y - .735f) < .012f)) f = {.02f, .02f, .02f}; return {f, {0, 0, 0}, 0}; }
        case LEAF: return {mix(V{.025f, .06f, .035f}, V{.07f, .12f, .05f}, fine), {0, 0, 0}, 0};
        case WOOD: return {{.12f, .08f, .05f}, {0, 0, 0}, 0};
        default: return {{0, 0, 0}, {0, 0, 0}, 0};
    }
}
static V photo(V o, V d, Rng& r) {
    static const V LAMP_AT{.38f, 2.12f, -.24f};
    V sum{0, 0, 0}, k{1, 1, 1};
    for (int bounce = 0; bounce < 3; bounce++) {
        float t; int m;
        if (!march(o, d, bounce ? 40 : 90, t, m)) return sum + k * skyColour(d.y < 0 ? V{d.x, .01f, d.z} : d);
        V p = o + d * t, n = normalAt(p);
        Surface s = surface(p, m);
        if (!(m == LAMP && bounce)) sum = sum + k * s.glow;
        float fres = s.gloss + (s.gloss > 0 ? (1 - s.gloss) * std::pow(1 - std::fabs(dot(n, d)), 5.f) : 0);
        V from = p + n * .012f;
        if (r.f() < fres) { d = norm(d - n * (2 * dot(d, n))); o = from; continue; }
        k = k * s.colour;
        V l = LAMP_AT - p; float dist = len(l); l = l * (1 / dist);
        if (dot(n, l) > 0 && dist < 14) { float u; int x; if (!march(from, l, dist - .03f, u, x)) sum = sum + k * V{1.f, .72f, .4f} * (1.1f * dot(n, l) / (.15f + dist * dist)); }
        d = around(n, r); o = from;
    }
    return sum;
}
static float film(float x) { x *= 1.25f; x = x * (2.51f * x + .03f) / (x * (2.43f * x + .59f) + .14f); return std::pow(clampf(x), 1 / 2.2f); }

int main(int argc, char** argv) {
    if (argc != 6) { std::fprintf(stderr, "usage: scene thermal|visible width height samples file\n"); return 2; }
    bool thermal = std::string(argv[1]) == "thermal";
    int w = std::atoi(argv[2]), h = std::atoi(argv[3]), spp = std::atoi(argv[4]);
    const V eye{-15.2f, 1.75f, -18.2f}, at{.75f, 3.6f, 1.f};
    V fwd = norm(at - eye), right = norm(cross({0, 1, 0}, fwd)), up = cross(fwd, right);
    const float half = .54f; // half width at distance 1; the thermal picture shows the middle 256/340
    std::vector<float> out(size_t(w) * h * 3);
    std::atomic<int> line{0};
    std::vector<std::thread> pool;
    for (unsigned i = 0; i < std::max(1u, std::thread::hardware_concurrency()); i++) pool.emplace_back([&] {
        for (int y; (y = line++) < h;) for (int x = 0; x < w; x++) {
            Rng r{uint32_t(y * w + x) * 2654435761u + 12345u}; for (int k = 0; k < 4; k++) r.f();
            V c{0, 0, 0};
            for (int s = 0; s < spp; s++) {
                float u = ((x + r.f()) / w * 2 - 1) * half, v = (1 - (y + r.f()) / h * 2) * half * h / w;
                V d = norm(fwd + right * u + up * v);
                if (!thermal) { V e = photo(eye, d, r); c = c + V{std::min(e.x, 2.5f), std::min(e.y, 2.5f), std::min(e.z, 2.5f)}; continue; }
                float t; int m;
                if (!march(eye, d, 90, t, m)) { c.x += skyTemp(d); continue; }
                V p = eye + d * t, n = normalAt(p); int open = 0; const int rays = 6;
                for (int k = 0; k < rays; k++) { float u2; int m2; V a = around(n, r); if (a.y > 0 && !march(p + n * .015f, a, 25, u2, m2, .004f)) open++; }
                c.x += temperature(p, n, d, m, float(open) / rays);
            }
            for (int k = 0; k < 3; k++) out[(size_t(y) * w + x) * 3 + k] = (k == 0 ? c.x : k == 1 ? c.y : c.z) / spp;
        }
    });
    for (auto& t : pool) t.join();
    FILE* f = std::fopen(argv[5], "wb"); if (!f) { std::perror(argv[5]); return 1; }
    if (!thermal) std::fprintf(f, "P6\n%d %d\n255\n", w, h);
    for (size_t i = 0; i < size_t(w) * h; i++) {
        if (thermal) { uint16_t k = uint16_t((out[i * 3] + 273.15f) * 100 + .5f); std::fputc(k & 255, f); std::fputc(k >> 8, f); }
        else for (int k = 0; k < 3; k++) std::fputc(int(film(out[i * 3 + k]) * 255 + .5f), f);
    }
    std::fclose(f);
}
