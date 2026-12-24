// Turns UVC payloads into complete video frames. No platform dependencies, tested on the host.
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define UVC_FID 0x01
#define UVC_EOF 0x02
#define UVC_ERR 0x40

typedef struct {
    uint8_t *cur;    // frame being filled
    uint8_t *ready;  // last complete frame
    size_t frame_size;
    size_t len;
    int fid;         // toggle bit of the current frame, -1 = none seen yet
    bool bad;        // current frame has a lost or broken payload
    bool synced;     // false until the first frame boundary: we may have started mid-frame
    bool started;    // current frame has received data
    uint32_t good, dropped, errors;
    // bulk streams: a payload may span several transfers
    size_t max_payload;
    size_t payload_pos;
    bool skip_payload;
    bool eof_pending;
} uvc_asm;

static inline bool uvc_asm_init(uvc_asm *a, size_t frame_size, size_t max_payload) {
    memset(a, 0, sizeof *a);
    a->cur = malloc(frame_size);
    a->ready = malloc(frame_size);
    a->frame_size = frame_size;
    a->max_payload = max_payload;
    a->fid = -1;
    if (a->cur && a->ready) return true;
    free(a->cur);
    free(a->ready);
    a->cur = a->ready = NULL;
    return false;
}

static inline void uvc_asm_free(uvc_asm *a) {
    free(a->cur);
    free(a->ready);
    a->cur = a->ready = NULL;
}

// Ends the current frame. Returns true when it was complete and is now in a->ready.
static inline bool uvc_asm_finish(uvc_asm *a) {
    bool ok = a->started && !a->bad && a->len == a->frame_size;
    if (ok) {
        uint8_t *t = a->ready;
        a->ready = a->cur;
        a->cur = t;
        a->good++;
    } else if (a->synced && a->started) {
        a->dropped++;
    }
    a->synced = true;
    a->started = false;
    a->bad = false;
    a->len = 0;
    return ok;
}

// A transfer or packet was lost: the current frame cannot be trusted any more.
static inline void uvc_asm_lost(uvc_asm *a) {
    a->errors++;
    a->started = true;
    a->bad = true;
}

static inline void uvc_asm_append(uvc_asm *a, const uint8_t *p, size_t n) {
    if (n == 0) return;
    a->started = true;
    if (n > a->frame_size - a->len) {  // longer than a frame: not our picture
        a->bad = true;
        n = a->frame_size - a->len;
    }
    memcpy(a->cur + a->len, p, n);
    a->len += n;
}

// Looks at a payload header. Returns its length or 0 when the payload must be ignored.
// *complete is set when a toggled frame id closed the previous frame.
static inline size_t uvc_asm_header(uvc_asm *a, const uint8_t *p, size_t n, bool *eof, bool *complete) {
    *eof = false;
    if (n < 2) return 0;
    size_t h = p[0];
    if (h < 2 || h > n) {
        uvc_asm_lost(a);
        return 0;
    }
    int fid = p[1] & UVC_FID;
    if (a->fid >= 0 && fid != a->fid && a->started) *complete |= uvc_asm_finish(a);
    a->fid = fid;
    if (p[1] & UVC_ERR) uvc_asm_lost(a);
    *eof = (p[1] & UVC_EOF) != 0;
    return h;
}

// One isochronous packet = one payload. Returns true when a->ready holds a new frame.
static inline bool uvc_asm_packet(uvc_asm *a, const uint8_t *p, size_t n) {
    bool complete = false, eof;
    size_t h = uvc_asm_header(a, p, n, &eof, &complete);
    if (h == 0) return complete;
    uvc_asm_append(a, p + h, n - h);
    if (eof && a->started) complete |= uvc_asm_finish(a);
    return complete;
}

// One bulk transfer. `full` = the transfer was filled completely (no short packet).
static inline bool uvc_asm_bulk(uvc_asm *a, const uint8_t *p, size_t n, bool full) {
    bool complete = false;
    size_t limit = a->max_payload ? a->max_payload : SIZE_MAX;
    while (n > 0) {
        size_t take = n < limit - a->payload_pos ? n : limit - a->payload_pos;
        const uint8_t *d = p;
        size_t dn = take;
        if (a->payload_pos == 0) {
            size_t h = uvc_asm_header(a, p, take, &a->eof_pending, &complete);
            a->skip_payload = h == 0;
            d += h;
            dn -= h;
        }
        if (!a->skip_payload) uvc_asm_append(a, d, dn);
        a->payload_pos += take;
        p += take;
        n -= take;
        if (a->payload_pos >= limit || (n == 0 && !full)) {
            if (a->eof_pending && a->started) complete |= uvc_asm_finish(a);
            a->payload_pos = 0;
            a->eof_pending = false;
        }
    }
    if (!full && a->payload_pos) {  // zero-length packet closes a payload of a round size
        if (a->eof_pending && a->started) complete |= uvc_asm_finish(a);
        a->payload_pos = 0;
        a->eof_pending = false;
    }
    return complete;
}
