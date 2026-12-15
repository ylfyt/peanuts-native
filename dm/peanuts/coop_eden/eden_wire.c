// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (src/network/packet.cpp, room_member.cpp: the format)
// The room protocol's byte format and the zstd frames of proxy payloads.
#include "coop_eden.h"
#include <stdlib.h>
#include <string.h>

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
