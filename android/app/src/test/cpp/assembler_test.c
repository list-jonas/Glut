// Host test for uvc_assembler.h, compiled and run by UvcAssemblerTest with address sanitizer.
#include <stdio.h>
#include "../../main/cpp/uvc_assembler.h"

#define FS 1000
static int failures = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d %s\n", __func__, __LINE__, #c); failures++; } } while (0)

static size_t pkt(uint8_t *b, int fid, int flags, uint8_t v, size_t n) {
    b[0] = 12; b[1] = (uint8_t)(0x80 | fid | flags);
    memset(b + 2, 0, 10);
    memset(b + 12, v, n);
    return n + 12;
}

// Sends one frame in 100-byte payloads, `count` of them; EOF on the last if wanted.
static bool frame(uvc_asm *a, int fid, uint8_t v, int count, bool eof) {
    uint8_t b[200];
    bool r = false;
    for (int i = 0; i < count; i++) r |= uvc_asm_packet(a, b, pkt(b, fid, eof && i == count - 1 ? UVC_EOF : 0, v, 100));
    return r;
}

static void normal(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    for (int f = 0; f < 6; f++) { CHECK(frame(&a, f & 1, (uint8_t)f, 10, true)); CHECK(a.ready[0] == f && a.ready[FS - 1] == f); }
    CHECK(a.good == 6 && a.dropped == 0);
    uvc_asm_free(&a);
}
static void eof_lost(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    CHECK(!frame(&a, 0, 1, 10, false));
    uint8_t b[200];
    CHECK(uvc_asm_packet(&a, b, pkt(b, 1, 0, 2, 100)));  // toggle closes the previous frame
    CHECK(a.ready[0] == 1 && a.len == 100);
    uvc_asm_free(&a);
}
static void short_frame(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    CHECK(!frame(&a, 0, 1, 4, true));   // joined mid-frame: not counted as lost
    CHECK(a.dropped == 0);
    CHECK(!frame(&a, 1, 1, 9, true));
    CHECK(a.dropped == 1);
    CHECK(frame(&a, 0, 3, 10, true) && a.ready[500] == 3);
    uvc_asm_free(&a);
}
static void err_bit(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    uint8_t b[200];
    frame(&a, 1, 0, 10, true);
    for (int i = 0; i < 10; i++) CHECK(!uvc_asm_packet(&a, b, pkt(b, 0, (i == 5 ? UVC_ERR : 0) | (i == 9 ? UVC_EOF : 0), 1, 100)));
    CHECK(a.dropped == 1 && a.errors == 1);
    CHECK(frame(&a, 1, 2, 10, true));
    uvc_asm_free(&a);
}
static void lost_packet(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    uint8_t b[200];
    frame(&a, 1, 0, 10, true);
    for (int i = 0; i < 9; i++) uvc_asm_packet(&a, b, pkt(b, 0, 0, 1, 100));
    uvc_asm_lost(&a);
    CHECK(!uvc_asm_packet(&a, b, pkt(b, 0, UVC_EOF, 1, 100)));
    CHECK(a.good == 1 && a.dropped == 1);
    uvc_asm_free(&a);
}
static void oversize(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    frame(&a, 1, 0, 10, true);
    CHECK(!frame(&a, 0, 1, 14, true));
    CHECK(frame(&a, 1, 2, 10, true));
    uvc_asm_free(&a);
}
static void malformed(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    uint8_t b[4] = {0, 0, 0, 0};
    CHECK(!uvc_asm_packet(&a, b, 0));
    CHECK(!uvc_asm_packet(&a, b, 1));
    CHECK(!uvc_asm_packet(&a, b, 4));      // header length 0
    b[0] = 200; CHECK(!uvc_asm_packet(&a, b, 4));  // header longer than packet
    b[0] = 2; b[1] = UVC_EOF; CHECK(!uvc_asm_packet(&a, b, 2));
    CHECK(frame(&a, 1, 2, 10, true));
    uvc_asm_free(&a);
}
static void header_only(void) {  // empty payloads between frames and EOF in an empty payload
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    uint8_t b[200];
    CHECK(!frame(&a, 0, 7, 10, false));
    CHECK(!uvc_asm_packet(&a, b, pkt(b, 0, 0, 0, 0)));
    CHECK(uvc_asm_packet(&a, b, pkt(b, 0, UVC_EOF, 0, 0)));
    CHECK(!uvc_asm_packet(&a, b, pkt(b, 0, UVC_EOF, 0, 0)));
    CHECK(a.good == 1 && a.dropped == 0);
    uvc_asm_free(&a);
}
static void bulk(size_t max_payload, size_t urb, bool zlp) {
    uvc_asm a; uvc_asm_init(&a, FS, max_payload);
    uint8_t s[4096]; int good = 0;
    for (int f = 0; f < 4; f++) {
        size_t left = FS;
        while (left) {
            size_t n = left < max_payload - 12 ? left : max_payload - 12;
            left -= n;
            size_t total = pkt(s, f & 1, left ? 0 : UVC_EOF, (uint8_t)(f + 1), n);
            size_t pos = 0; bool full = true;
            while (pos < total) {
                size_t k = total - pos < urb ? total - pos : urb;
                full = k == urb;
                if (uvc_asm_bulk(&a, s + pos, k, full)) { good++; CHECK(a.ready[0] == f + 1 && a.ready[FS - 1] == f + 1); }
                pos += k;
            }
            if (full && zlp && uvc_asm_bulk(&a, s, 0, false)) good++;
        }
    }
    CHECK(good == 4);
    uvc_asm_free(&a);
}
// Payload size unknown (0), 16 KB transfers: a payload is the whole frame, or one payload per transfer.
static void bulk_unknown(size_t frame_size, size_t payload) {
    enum { URB = 16384 };
    uvc_asm a; uvc_asm_init(&a, frame_size, 0);
    uint8_t *s = malloc(payload + 12); int good = 0;
    for (int f = 0; f < 50; f++) {
        size_t left = frame_size;
        while (left) {
            size_t n = left < payload ? left : payload;
            left -= n;
            size_t total = pkt(s, f & 1, left ? 0 : UVC_EOF, (uint8_t)(f + 1), n), pos = 0;
            while (pos < total) {
                size_t k = total - pos < URB ? total - pos : URB;
                if (uvc_asm_bulk(&a, s + pos, k, k == URB)) { good++; CHECK(a.ready[0] == f + 1 && a.ready[frame_size - 1] == f + 1); }
                pos += k;
            }
            if (total % URB == 0) good += uvc_asm_bulk(&a, s, 0, false);  // zero-length packet
        }
    }
    CHECK(good == 50 && a.good == 50 && a.dropped == 0);
    free(s); uvc_asm_free(&a);
}
static void fuzz(void) {
    uvc_asm a; uvc_asm_init(&a, FS, 0);
    uvc_asm c; uvc_asm_init(&c, FS, 300);
    uint32_t r = 1; uint8_t b[256];
    for (int i = 0; i < 300000; i++) {
        size_t n = (r = r * 1664525 + 1013904223) >> 24;
        for (size_t k = 0; k < n; k++) b[k] = (uint8_t)((r = r * 1664525 + 1013904223) >> 24);
        if (n > 1 && (r & 0x10000)) b[0] = 12;
        uvc_asm_packet(&a, b, n);
        uvc_asm_bulk(&c, b, n, r & 0x20000);
        if (i % 97 == 0) uvc_asm_lost(&a);
        CHECK(a.len <= FS && c.len <= FS);
    }
    uvc_asm_free(&a); uvc_asm_free(&c);
}

int main(void) {
    normal(); eof_lost(); short_frame(); err_bit(); lost_packet(); oversize(); malformed(); header_only();
    bulk(1012, 512, false); bulk(512, 512, false); bulk(212, 512, false); bulk(1024, 256, true); bulk(400, 128, false);
    bulk_unknown(196608, 196608); bulk_unknown(196608, 3060); bulk_unknown(196608, 16000); bulk_unknown(196608, 16372);
    fuzz();
    printf(failures ? "%d failures\n" : "all ok\n", failures);
    return failures != 0;
}
