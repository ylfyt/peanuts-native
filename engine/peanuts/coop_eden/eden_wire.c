// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (src/network/packet.cpp, room_member.cpp: the format)
// The room protocol's byte format, host/nick validation, abstract Unix IPC framing, and proxy zstd frames.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "coop_eden.h"
#include <arpa/inet.h>
#include <errno.h>
#include <poll.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

static void grow(ce_w *w, size_t more) {
    if (w->bad || w->n + more <= w->cap) return;
    size_t cap = w->cap ? w->cap : 256;
    while (cap < w->n + more) cap *= 2;
    uint8_t *p = realloc(w->p, cap);
    if (!p) { w->bad = 1; return; }
    w->p = p; w->cap = cap;
}
void ce_cw_raw(ce_w *w, const void *d, size_t n) { grow(w, n); if (w->bad) return; if (n) memcpy(w->p + w->n, d, n); w->n += n; }
void ce_cw_u8(ce_w *w, uint8_t v) { ce_cw_raw(w, &v, 1); }
void ce_cw_u16(ce_w *w, uint16_t v) { uint8_t b[2] = {(uint8_t)(v >> 8), (uint8_t)v}; ce_cw_raw(w, b, 2); }
void ce_cw_u32(ce_w *w, uint32_t v) { uint8_t b[4] = {(uint8_t)(v >> 24), (uint8_t)(v >> 16), (uint8_t)(v >> 8), (uint8_t)v}; ce_cw_raw(w, b, 4); }
void ce_cw_u64(ce_w *w, uint64_t v) { ce_cw_u32(w, (uint32_t)(v >> 32)); ce_cw_u32(w, (uint32_t)v); }
void ce_cw_str(ce_w *w, const char *s) { size_t n = s ? strlen(s) : 0; ce_cw_u32(w, (uint32_t)n); ce_cw_raw(w, s, n); }
void ce_cw_vec(ce_w *w, const void *d, size_t n) { ce_cw_u32(w, (uint32_t)n); ce_cw_raw(w, d, n); }

static const uint8_t *take(ce_r *r, size_t n) {
    if (r->bad || n > r->n - r->at) { r->bad = 1; return NULL; }
    const uint8_t *p = r->p + r->at; r->at += n; return p;
}
void ce_cr_raw(ce_r *r, void *d, size_t n) { const uint8_t *p = take(r, n); if (p) memcpy(d, p, n); else memset(d, 0, n); }
uint8_t ce_cr_u8(ce_r *r) { const uint8_t *p = take(r, 1); return p ? p[0] : 0; }
uint16_t ce_cr_u16(ce_r *r) { const uint8_t *p = take(r, 2); return p ? (uint16_t)(p[0] << 8 | p[1]) : 0; }
uint32_t ce_cr_u32(ce_r *r) { const uint8_t *p = take(r, 4); return p ? (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3] : 0; }
uint64_t ce_cr_u64(ce_r *r) { uint64_t hi = ce_cr_u32(r); return hi << 32 | ce_cr_u32(r); }
void ce_cr_str(ce_r *r, char *out, size_t cap) {
    uint32_t n = ce_cr_u32(r); const uint8_t *p = take(r, n);
    size_t k = p ? (n < cap - 1 ? n : cap - 1) : 0;
    if (k) memcpy(out, p, k);
    out[k] = 0;
}
const uint8_t *ce_cr_vec(ce_r *r, uint32_t *len) { uint32_t n = ce_cr_u32(r); const uint8_t *p = take(r, n); *len = p ? n : 0; return p; }

int ce_parse_proxy(const uint8_t *m, size_t n, ce_proxy *o) {
    ce_r r = {m, n, 0, 0};
    if (ce_cr_u8(&r) != CE_ID_PROXY_PACKET) return -1;
    o->lfam = ce_cr_u8(&r); ce_cr_raw(&r, o->lip, 4); o->lport = ce_cr_u16(&r);
    o->rfam = ce_cr_u8(&r); ce_cr_raw(&r, o->rip, 4); o->rport = ce_cr_u16(&r);
    o->proto = ce_cr_u8(&r); o->bcast = ce_cr_u8(&r) != 0;
    o->data = ce_cr_vec(&r, &o->len);
    return r.bad ? -1 : 0;
}
int ce_parse_ldn(const uint8_t *m, size_t n, ce_ldnp *o) {
    ce_r r = {m, n, 0, 0};
    if (ce_cr_u8(&r) != CE_ID_LDN_PACKET) return -1;
    o->type = ce_cr_u8(&r); ce_cr_raw(&r, o->lip, 4); ce_cr_raw(&r, o->rip, 4); o->bcast = ce_cr_u8(&r) != 0;
    o->data = ce_cr_vec(&r, &o->len);
    return r.bad ? -1 : 0;
}

#ifndef CE_NO_ZSTD
size_t ce_zstd_store(uint8_t *out, size_t cap, const void *src, size_t n) {
    if (cap < CE_ZSTD_BOUND(n) || n > 0xFFFFFFFFu) return 0;
    uint8_t *o = out;
    o[0] = 0x28; o[1] = 0xB5; o[2] = 0x2F; o[3] = 0xFD;
    o[4] = 0xA0;
    o[5] = (uint8_t)n; o[6] = (uint8_t)(n >> 8); o[7] = (uint8_t)(n >> 16); o[8] = (uint8_t)(n >> 24);
    o += 9;
    const uint8_t *s = src; size_t left = n;
    do {
        size_t k = left < 131072 ? left : 131072;
        uint32_t hdr = (uint32_t)(k << 3) | (left == k ? 1u : 0u);
        o[0] = (uint8_t)hdr; o[1] = (uint8_t)(hdr >> 8); o[2] = (uint8_t)(hdr >> 16);
        if (k) memcpy(o + 3, s, k);
        o += 3 + k; s += k; left -= k;
    } while (left);
    return (size_t)(o - out);
}

unsigned long long ZSTD_getFrameContentSize(const void *src, size_t n);
size_t ZSTD_decompress(void *dst, size_t cap, const void *src, size_t n);
unsigned ZSTD_isError(size_t code);
long ce_zstd_load(uint8_t *out, size_t cap, const void *src, size_t n) {
    unsigned long long want = ZSTD_getFrameContentSize(src, n);
    if (want >= 0xFFFFFFFFFFFFFFFEull || want > cap) return -1;
    size_t got = ZSTD_decompress(out, (size_t)want, src, n);
    return ZSTD_isError(got) || got != want ? -1 : (long)got;
}
#endif

// ---------- validation ----------
int ce_valid_unicast_ipv4(uint32_t net_ip) {
    uint32_t ip = ntohl(net_ip);
    return ip != 0 && ip != 0xFFFFFFFFu && (ip >> 28) != 14;
}
int ce_valid_nick(const char *s) {
    size_t k = strlen(s);
    if (k < 4 || k > 20) return 0;
    for (; *s; s++) if (!((*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z') || (*s >= '0' && *s <= '9') || *s == ' ' || *s == '.' || *s == '_' || *s == '-')) return 0;
    return 1;
}
int ce_valid_host_chars(const char *s) {
    size_t k = strlen(s);
    if (!k || k > 253) return 0;
    for (size_t i = 0; i < k; i++) {
        char c = s[i];
        int ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '-';
        if (!ok) return 0;
    }
    return s[0] != '.' && s[0] != '-' && s[k - 1] != '-' && strcmp(s, ".") != 0;
}

// ---------- abstract AF_UNIX IPC framing ----------
static socklen_t unix_addr(struct sockaddr_un *sa, const char *abs_name) {
    size_t n = abs_name ? strlen(abs_name) : 0;
    if (!n || n + 1 >= sizeof sa->sun_path) return 0;
    memset(sa, 0, sizeof *sa);
    sa->sun_family = AF_UNIX;
    sa->sun_path[0] = 0;
    memcpy(sa->sun_path + 1, abs_name, n);
    return (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + n);
}

static int peer_uid_ok(int fd) {
#ifdef SO_PEERCRED
    struct ucred cred;
    socklen_t cl = sizeof cred;
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &cl) != 0) return 0;
    return cred.uid == getuid();
#else
    (void)fd;
    return 1;
#endif
}

int ce_ipc_listen(const char *abs_name) {
    struct sockaddr_un sa; socklen_t sl = unix_addr(&sa, abs_name);
    if (!sl) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    if (bind(fd, (struct sockaddr *)&sa, sl) != 0 || listen(fd, 4) != 0) { close(fd); return -1; }
    return fd;
}

int ce_ipc_accept(int listen_fd) {
    int fd = accept4(listen_fd, NULL, NULL, SOCK_NONBLOCK | SOCK_CLOEXEC);
    if (fd < 0) return -1;
    if (!peer_uid_ok(fd)) { close(fd); return -1; }
    return fd;
}

int ce_ipc_connect(const char *abs_name) {
    struct sockaddr_un sa; socklen_t sl = unix_addr(&sa, abs_name);
    if (!sl) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    if (connect(fd, (struct sockaddr *)&sa, sl) != 0 || !peer_uid_ok(fd)) { close(fd); return -1; }
    return fd;
}

static int write_all(int fd, const uint8_t *p, size_t n) {
    size_t sent = 0;
    while (sent < n) {
        ssize_t w = send(fd, p + sent, n - sent, MSG_NOSIGNAL);
        if (w > 0) { sent += (size_t)w; continue; }
        if (w < 0 && errno == EINTR) continue;
        if (w < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            struct pollfd pfd = {fd, POLLOUT, 0};
            if (poll(&pfd, 1, 200) <= 0) return -1;
            continue;
        }
        return -1;
    }
    return 0;
}

int ce_ipc_send_frame(int fd, const uint8_t *d, uint32_t len) {
    if (fd < 0 || !len || len > CE_IPC_MAX_FRAME) return -1;
    uint8_t hdr[4] = {(uint8_t)(len >> 24), (uint8_t)(len >> 16), (uint8_t)(len >> 8), (uint8_t)len};
    struct iovec iov[2] = {{hdr, 4}, {(void *)d, len}};
    struct msghdr msg = {0};
    msg.msg_iov = iov;
    msg.msg_iovlen = 2;
    ssize_t w = sendmsg(fd, &msg, MSG_NOSIGNAL);
    if (w == (ssize_t)(4 + len)) return 0;
    if (w < 0 && errno != EINTR && errno != EAGAIN && errno != EWOULDBLOCK) return -1;
    size_t off = w > 0 ? (size_t)w : 0;
    if (off < 4) {
        if (write_all(fd, hdr + off, 4 - off) != 0) return -1;
        return write_all(fd, d, len);
    }
    return write_all(fd, d + (off - 4), len - (off - 4));
}

int ce_ipc_recv_frames(int fd, ce_ipc_rx *rx, void (*cb)(void *u, const uint8_t *m, size_t len), void *u) {
    for (;;) {
        if (rx->cap - rx->len < 8192) {
            size_t nc = rx->cap ? rx->cap * 2 : 16384;
            if (nc > CE_IPC_MAX_FRAME + 4096) nc = CE_IPC_MAX_FRAME + 4096;
            if (nc > rx->cap) {
                uint8_t *np = realloc(rx->buf, nc);
                if (!np) return -1;
                rx->buf = np; rx->cap = nc;
            }
        }
        ssize_t r = recv(fd, rx->buf + rx->len, rx->cap - rx->len, MSG_DONTWAIT);
        if (r == 0) return -1;
        if (r < 0) {
            if (errno == EINTR) continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK) break;
            return -1;
        }
        rx->len += (size_t)r;
        size_t at = 0;
        while (rx->len - at >= 4) {
            const uint8_t *h = rx->buf + at;
            uint32_t flen = (uint32_t)h[0] << 24 | (uint32_t)h[1] << 16 | (uint32_t)h[2] << 8 | h[3];
            if (!flen || flen > CE_IPC_MAX_FRAME) return -1;
            if (rx->len - at < 4u + flen) break;
            if (cb) cb(u, rx->buf + at + 4, flen);
            at += 4u + flen;
        }
        if (at) {
            rx->len -= at;
            if (rx->len) memmove(rx->buf, rx->buf + at, rx->len);
        }
    }
    return 0;
}

void ce_ipc_rx_free(ce_ipc_rx *rx) {
    free(rx->buf);
    rx->buf = NULL; rx->cap = rx->len = 0;
}
