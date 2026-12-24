// UVC streaming on the file descriptor of an android.hardware.usb.UsbDeviceConnection.
// Android's Java API has no isochronous transfers, so URBs go straight to usbdevfs.
//
// Threading: one Kotlin thread owns a stream and makes every call. The kernel writes into our
// buffers only inside REAPURB, so after the last reap nothing refers to them any more.
#include <android/log.h>
#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <stdio.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

#include "uvc_assembler.h"

#define TAG "glutusb"
#define ISO_PACKETS 8
#define MAX_URBS 64
#define BULK_URBS 16
#define BULK_SIZE 16384
#define MAX_CONSECUTIVE_ERRORS 64

enum { R_TIMEOUT = 0, R_FRAME = 1, R_GONE = -1, R_FAILED = -2 };

typedef struct {
    int fd;
    bool iso;
    int packet_size;
    int urb_count;
    int in_flight;
    int consecutive_errors;
    int last_errno;
    uint32_t urb_errors;
    uint64_t bytes;
    struct usbdevfs_urb *urbs[MAX_URBS];
    bool submitted[MAX_URBS];
    uint8_t *memory;
    uvc_asm assembler;
} stream;

static int64_t now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static int retry_ioctl(int fd, unsigned long req, void *arg) {
    int r;
    do r = ioctl(fd, req, arg);
    while (r < 0 && errno == EINTR);
    return r;
}

static int submit(stream *s, int i) {
    struct usbdevfs_urb *u = s->urbs[i];
    u->status = 0;
    u->actual_length = 0;
    u->error_count = 0;
    u->start_frame = 0;
    if (s->iso) {
        u->flags = USBDEVFS_URB_ISO_ASAP;
        u->number_of_packets = ISO_PACKETS;
        for (int k = 0; k < ISO_PACKETS; k++) {
            u->iso_frame_desc[k].length = (unsigned)s->packet_size;
            u->iso_frame_desc[k].actual_length = 0;
            u->iso_frame_desc[k].status = 0;
        }
    }
    if (retry_ioctl(s->fd, USBDEVFS_SUBMITURB, u) < 0) {
        s->last_errno = errno;
        return -1;
    }
    s->submitted[i] = true;
    s->in_flight++;
    return 0;
}

// Reaps one finished URB without blocking. Returns its index, -1 if none is ready, -2 if the device is gone.
static int reap(stream *s) {
    struct usbdevfs_urb *u = NULL;
    if (retry_ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &u) < 0) {
        if (errno == EAGAIN) return -1;
        s->last_errno = errno;
        return -2;
    }
    if (!u) return -1;
    int i = (int)(intptr_t)u->usercontext;
    if (i < 0 || i >= s->urb_count || s->urbs[i] != u) return -1;
    s->submitted[i] = false;
    s->in_flight--;
    return i;
}

static void destroy(stream *s) {
    if (!s) return;
    for (int i = 0; i < s->urb_count; i++)
        if (s->submitted[i]) retry_ioctl(s->fd, USBDEVFS_DISCARDURB, s->urbs[i]);
    bool gone = false;
    int64_t end = now_ms() + 500;
    while (s->in_flight > 0 && now_ms() < end) {
        int r = reap(s);
        if (r == -2) {
            gone = true;
            break;
        }
        if (r == -1) {
            struct pollfd p = {.fd = s->fd, .events = POLLOUT};
            poll(&p, 1, 10);
        }
    }
    if (!s->iso && !gone && s->urb_count > 0) {  // leaves the data toggle in step for the next start
        unsigned ep = s->urbs[0]->endpoint;
        retry_ioctl(s->fd, USBDEVFS_CLEAR_HALT, &ep);
    }
    for (int i = 0; i < s->urb_count; i++) free(s->urbs[i]);
    free(s->memory);
    uvc_asm_free(&s->assembler);
    free(s);
}

// Feeds the data of URB i. Returns true when a new frame is ready.
static bool consume(stream *s, int i) {
    struct usbdevfs_urb *u = s->urbs[i];
    uint8_t *data = u->buffer;
    bool frame = false;
    if (s->iso) {
        for (int k = 0; k < ISO_PACKETS; k++) {
            struct usbdevfs_iso_packet_desc *d = &u->iso_frame_desc[k];
            unsigned n = d->actual_length;
            if (d->status != 0) {
                uvc_asm_lost(&s->assembler);
            } else if (n > 0 && n <= (unsigned)s->packet_size) {
                s->bytes += n;
                frame |= uvc_asm_packet(&s->assembler, data + (size_t)k * (size_t)s->packet_size, n);
            }
        }
    } else if (u->status == 0) {
        s->bytes += (unsigned)u->actual_length;
        frame = uvc_asm_bulk(&s->assembler, data, (size_t)u->actual_length, u->actual_length == u->buffer_length);
    }
    return frame;
}

JNIEXPORT jlong JNICALL
Java_dev_listjonas_glut_source_UsbNative_open(JNIEnv *env, jclass cls, jint fd, jint endpoint, jboolean iso,
                                              jint packet_size, jint max_payload, jint frame_size) {
    (void)env;
    (void)cls;
    if (packet_size <= 0 || packet_size > 49152 || frame_size <= 0) return 0;
    stream *s = calloc(1, sizeof *s);
    if (!s) return 0;
    s->fd = fd;
    s->iso = iso;
    s->packet_size = packet_size;
    // Unknown payload size (0): only a short packet ends a payload.
    size_t payload = !iso && max_payload > 0 ? (size_t)max_payload : 0;
    int wanted = iso ? MAX_URBS : BULK_URBS;
    size_t urb_size = iso ? (size_t)packet_size * ISO_PACKETS : BULK_SIZE;
    if (!uvc_asm_init(&s->assembler, (size_t)frame_size, payload)) {
        free(s);
        return 0;
    }
    s->memory = malloc(urb_size * (size_t)wanted);
    if (!s->memory) {
        destroy(s);
        return 0;
    }
    for (int i = 0; i < wanted; i++) {
        struct usbdevfs_urb *u =
            calloc(1, sizeof *u + (iso ? ISO_PACKETS * sizeof(struct usbdevfs_iso_packet_desc) : 0));
        if (!u) break;
        u->type = iso ? USBDEVFS_URB_TYPE_ISO : USBDEVFS_URB_TYPE_BULK;
        u->endpoint = (unsigned char)endpoint;
        u->buffer = s->memory + urb_size * (size_t)i;
        u->buffer_length = (int)urb_size;
        u->usercontext = (void *)(intptr_t)i;
        s->urbs[i] = u;
        s->urb_count++;
        if (s->last_errno == 0) submit(s, i);
    }
    // Fewer URBs than wanted (usbfs memory limit) still stream; the rest is retried while reading.
    if (s->in_flight < 2) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "submit failed: %s", strerror(s->last_errno));
        jlong err = -(jlong)(s->last_errno ? s->last_errno : EIO);
        destroy(s);
        return err;
    }
    return (jlong)(intptr_t)s;
}

// Waits for the next complete frame and copies it into the direct buffer `out`.
JNIEXPORT jint JNICALL
Java_dev_listjonas_glut_source_UsbNative_read(JNIEnv *env, jclass cls, jlong handle, jobject out, jint timeout_ms) {
    (void)cls;
    stream *s = (stream *)(intptr_t)handle;
    uint8_t *dst = (*env)->GetDirectBufferAddress(env, out);
    if (!s || !dst || (size_t)(*env)->GetDirectBufferCapacity(env, out) < s->assembler.frame_size) return R_FAILED;
    int64_t end = now_ms() + timeout_ms;
    for (;;) {
        // URBs that could not be queued before get another chance; stop at the first refusal.
        for (int k = 0; k < s->urb_count && s->in_flight < s->urb_count; k++)
            if (!s->submitted[k] && submit(s, k) < 0) break;
        int i = reap(s);
        if (i == -2) return s->last_errno == ENODEV || s->last_errno == ESHUTDOWN ? R_GONE : R_FAILED;
        if (i == -1) {
            int64_t left = end - now_ms();
            if (left <= 0) return R_TIMEOUT;
            struct pollfd p = {.fd = s->fd, .events = POLLOUT};
            int r = poll(&p, 1, (int)left);
            if (r < 0 && errno != EINTR) return R_FAILED;
            if (r > 0 && (p.revents & (POLLERR | POLLHUP | POLLNVAL)) && !(p.revents & POLLOUT)) {
                // Unplugged. Finished URBs, if any, no longer matter.
                s->last_errno = ENODEV;
                return R_GONE;
            }
            continue;
        }
        struct usbdevfs_urb *u = s->urbs[i];
        if (u->status == -ENODEV || u->status == -ESHUTDOWN) {
            s->last_errno = -u->status;
            return R_GONE;
        }
        bool frame = false;
        if (u->status != 0 && !(s->iso && u->status == -EXDEV)) {
            s->urb_errors++;
            uvc_asm_lost(&s->assembler);
            s->last_errno = -u->status;
            if (u->status == -EPIPE) {
                unsigned ep = u->endpoint;
                retry_ioctl(s->fd, USBDEVFS_CLEAR_HALT, &ep);
            }
            if (++s->consecutive_errors > MAX_CONSECUTIVE_ERRORS) return R_FAILED;
        } else {
            s->consecutive_errors = 0;
            frame = consume(s, i);
        }
        if (submit(s, i) < 0) {
            if (s->last_errno == ENODEV || s->last_errno == ESHUTDOWN) return R_GONE;
            s->urb_errors++;
            if (s->in_flight == 0) return R_FAILED;
        }
        if (frame) {
            memcpy(dst, s->assembler.ready, s->assembler.frame_size);
            return R_FRAME;
        }
    }
}

// out: good, dropped, payload errors, urb errors, last errno, kilobytes, urbs in flight
JNIEXPORT void JNICALL
Java_dev_listjonas_glut_source_UsbNative_stats(JNIEnv *env, jclass cls, jlong handle, jintArray out) {
    (void)cls;
    stream *s = (stream *)(intptr_t)handle;
    if (!s || (*env)->GetArrayLength(env, out) < 7) return;
    jint v[7] = {(jint)s->assembler.good, (jint)s->assembler.dropped, (jint)s->assembler.errors, (jint)s->urb_errors,
                 s->last_errno, (jint)(s->bytes >> 10), s->in_flight};
    (*env)->SetIntArrayRegion(env, out, 0, 7, v);
}

JNIEXPORT void JNICALL
Java_dev_listjonas_glut_source_UsbNative_close(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    destroy((stream *)(intptr_t)handle);
}
