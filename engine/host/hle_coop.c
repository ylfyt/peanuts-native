// The host side of local wireless over IP (hle_coop.h): selects either Eden Room (DM_EDEN_ROOM) or Peanuts Co-op (DM_COOP) and shares nn::ldn / nn::socket hooks.
#include "hle.h"
#include "dm.h"
#define HLE_COOP_NO_MACROS
#include "hle_coop.h"
#if NX_COOP_EDEN
#include "coop_eden_api.h"
#endif
#include "../peanuts/peanuts_local.h"
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if NX_COOP_VENDOR || NX_COOP_EDEN
void dm_guest_sleep_ns(int64_t ns);   // hle_thread.c

static _Atomic uint64_t g_ldn_binding;
static coop_node *g_node;
static pthread_once_t g_node_once = PTHREAD_ONCE_INIT;
static _Atomic(coop_node *) g_node_made;
#if NX_COOP_EDEN
static _Atomic int g_eden_mode;   // 1 when active backend is coop_eden
#endif

void dm_coop_set_event(void *ev) { atomic_store(&g_ldn_binding, ev ? hle_system_event_binding(ev) : 0); }

static void c_log(void *u, const char *line) {
    (void)u;
    flockfile(stderr);
    int red = !strncmp(line, "[RED] ", 6);
    fputs(red ? "[dm] [RED] coop: " : "[dm] coop: ", stderr);
    if (red) line += 6;
    for (const char *p = line; *p;) {
        size_t n = pn_local_ipv4_at(line, p);
        if (n) { fputs("<lan>", stderr); p += n; } else fputc(*p++, stderr);
    }
    fputc('\n', stderr);
    funlockfile(stderr);
}
static void c_sleep(void *u, int64_t ns) { (void)u; dm_guest_sleep_ns(ns); }
static void c_state(void *u, int st) { (void)u; (void)st; uint64_t binding = atomic_load(&g_ldn_binding); if (binding) hle_signal_system_event_binding(binding); }
static const char *c_build(void *u) { (void)u; return dm_main_build(); }
static uint64_t c_mods(void *u, char *what, size_t n) {
    (void)u; const char *e = getenv("DM_COOP_MODS");
    uint64_t v = e && strlen(e) == 16 && strspn(e, "0123456789abcdefABCDEF") == 16 ? strtoull(e, NULL, 16) : 0;
    if (what && n) snprintf(what, n, "%s", v ? "DM_COOP_MODS" : "");
    return v;
}
#if NX_COOP_EDEN
static void c_game(void *u, char *name, size_t n, uint64_t *id, char *ver, size_t vn) {
    (void)u; if (vn) ver[0] = 0;
#if defined(DM_GAME_NAME) && defined(DM_GAME_PROGRAM_ID)
    snprintf(name, n, "%s", DM_GAME_NAME);
    *id = DM_GAME_PROGRAM_ID;
#else
    if (n) name[0] = 0;
    *id = 0;
#endif
}
#endif

static int env_on(const char *e) { return e && *e && strcmp(e, "off") && strcmp(e, "0"); }

static void node_make(void) {
#if NX_COOP_EDEN
    const char *ed = getenv("DM_EDEN_ROOM");
    if (env_on(ed)) {
        coop_eden_hooks eh; memset(&eh, 0, sizeof eh);
        eh.log = c_log; eh.sleep_ns = c_sleep; eh.on_state = c_state; eh.build = c_build; eh.mods = c_mods; eh.game = c_game;
        coop_eden_node *en = coop_eden_env_node(&eh);
        if (en) {
            atomic_store(&g_eden_mode, 1);
            g_node = (coop_node *)en;
            atomic_store(&g_node_made, g_node);
            LOG("coop: eden room node up (DM_EDEN_ROOM set), main build %.16s", dm_main_build());
        } else {
            LOG("[RED] coop: DM_EDEN_ROOM is set but not valid (<host|IPv4>[:port]): no eden room node, local wireless stays off");
        }
        return;
    }
#endif
#if NX_COOP_VENDOR
    const char *e = getenv("DM_COOP");
    if (!env_on(e)) return;
    coop_hooks h; memset(&h, 0, sizeof h);
    h.log = c_log; h.sleep_ns = c_sleep; h.on_state = c_state; h.build = c_build; h.mods = c_mods;
    g_node = coop_env_node(&h);
    atomic_store(&g_node_made, g_node);
    if (g_node) LOG("coop: co-op node up (DM_COOP set), main build %.16s", dm_main_build());
    else LOG("[RED] coop: DM_COOP is set but not valid (auto[:port] | join:<IPv4>[:port] | host:<port>): no co-op node, local wireless stays off");
#endif
}

coop_node *dm_coop_node(void) { pthread_once(&g_node_once, node_make); return g_node; }
coop_node *dm_coop_node_made(void) { return atomic_load(&g_node_made); }

static int bsd_to_linux(int e) {
    static const unsigned char lx[31] = {11, 115, 114, 88, 89, 90, 91, 92, 93, 94, 95, 96, 97, 98, 99, 100, 101, 102, 103, 104, 105, 106, 107, 108, 109, 110, 111, 40, 36, 112, 113};
    return e >= 35 && e <= 65 ? lx[e - 35] : e;
}

int dm_coop_ret(int64_t r) {
    if (r < 0) {
#if NX_COOP_EDEN
        int err = atomic_load(&g_eden_mode) ? (int)-r : bsd_to_linux((int)-r);
#else
        int err = bsd_to_linux((int)-r);
#endif
        dm_sk_seterr(err);
        return -1;
    }
    return (int)r;
}

#if NX_COOP_EDEN
static int is_eden(void) { return atomic_load(&g_eden_mode); }
#define EDEN_N(n) ((coop_eden_node *)(n))

coop_node *dm_coop_local_node_made(void) {
    coop_node *n = atomic_load(&g_node_made);
    return is_eden() ? NULL : n;
}

int dm_coop_room_ip(uint32_t *ip, uint32_t *mask) {
    coop_node *n = dm_coop_node();
    if (!n || !is_eden()) return 0;
    uint32_t a = 0, m = 0;
    if (coop_eden_ldn_ipv4(EDEN_N(n), &a, &m) != 0) return 0;
    if (ip) *ip = __builtin_bswap32(a);
    if (mask) *mask = __builtin_bswap32(m);
    return 1;
}

static int parse_eden_uid(const char *s, uint8_t out[16]) {
    if (!s || strlen(s) != 32) return 0;
    uint64_t w[2] = {0, 0};
    for (int i = 0; i < 32; i++) {
        char c = s[i];
        int h = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
        if (h < 0) return 0;
        w[i / 16] = (w[i / 16] << 4) | (uint64_t)h;
    }
    if (!w[0] && !w[1]) return 0;
    for (int i = 0; i < 8; i++) {
        out[i] = (uint8_t)(w[0] >> (8 * i));
        out[8 + i] = (uint8_t)(w[1] >> (8 * i));
    }
    return 1;
}

int dm_coop_env_uid(uint8_t out[16]) {
    if (is_eden() || env_on(getenv("DM_EDEN_ROOM"))) return parse_eden_uid(getenv("DM_UID"), out);
#if NX_COOP_VENDOR
    return coop_env_uid(out);
#else
    (void)out; return 0;
#endif
}

int dm_coop_vfd(int fd) {
    coop_node *n = dm_coop_node();
    if (!n || fd < COOP_FD_BASE) return 0;
    if (is_eden()) return coop_eden_vnet_is(EDEN_N(n), fd);
#if NX_COOP_VENDOR
    return coop_vnet_is(n, fd);
#else
    return 0;
#endif
}

#if NX_COOP_VENDOR
#define DISPATCH(eden_call, vendor_call) return is_eden() ? eden_call : vendor_call
#else
#define DISPATCH(eden_call, vendor_call) return is_eden() ? eden_call : (COOP_LDN_DEVICE_DISABLED)
#endif

uint32_t dm_coop_ldn_initialize(coop_node *n) { DISPATCH(coop_eden_ldn_initialize(EDEN_N(n)), coop_ldn_initialize(n)); }
void dm_coop_ldn_finalize(coop_node *n) {
    if (is_eden()) coop_eden_ldn_finalize(EDEN_N(n));
#if NX_COOP_VENDOR
    else coop_ldn_finalize(n);
#endif
}
int dm_coop_ldn_state(coop_node *n) {
#if NX_COOP_VENDOR
    DISPATCH(coop_eden_ldn_state(EDEN_N(n)), coop_ldn_state(n));
#else
    return is_eden() ? coop_eden_ldn_state(EDEN_N(n)) : 0;
#endif
}
uint32_t dm_coop_ldn_open_ap(coop_node *n) { DISPATCH(coop_eden_ldn_open_ap(EDEN_N(n)), coop_ldn_open_ap(n)); }
uint32_t dm_coop_ldn_close_ap(coop_node *n) { DISPATCH(coop_eden_ldn_close_ap(EDEN_N(n)), coop_ldn_close_ap(n)); }
uint32_t dm_coop_ldn_create_network(coop_node *n, const void *nc, const void *sc, const void *uc) { DISPATCH(coop_eden_ldn_create_network(EDEN_N(n), nc, sc, uc), coop_ldn_create_network(n, nc, sc, uc)); }
uint32_t dm_coop_ldn_create_network_private(coop_node *n, const void *nc, const void *sc, const void *sp, const void *uc, int c, const void *a) {
    DISPATCH(coop_eden_ldn_create_network_private(EDEN_N(n), nc, sc, sp, uc, c, a), coop_ldn_create_network_private(n, nc, sc, sp, uc, c, a));
}
uint32_t dm_coop_ldn_destroy_network(coop_node *n) { DISPATCH(coop_eden_ldn_destroy_network(EDEN_N(n)), coop_ldn_destroy_network(n)); }
uint32_t dm_coop_ldn_set_advertise(coop_node *n, const void *d, uint64_t sz) { DISPATCH(coop_eden_ldn_set_advertise(EDEN_N(n), d, sz), coop_ldn_set_advertise(n, d, sz)); }
uint32_t dm_coop_ldn_open_station(coop_node *n) { DISPATCH(coop_eden_ldn_open_station(EDEN_N(n)), coop_ldn_open_station(n)); }
uint32_t dm_coop_ldn_close_station(coop_node *n) { DISPATCH(coop_eden_ldn_close_station(EDEN_N(n)), coop_ldn_close_station(n)); }
uint32_t dm_coop_ldn_scan(coop_node *n, void *out, int *cnt, int max, const void *f, int ch) { DISPATCH(coop_eden_ldn_scan(EDEN_N(n), out, cnt, max, f, ch), coop_ldn_scan(n, out, cnt, max, f, ch)); }
uint32_t dm_coop_ldn_connect(coop_node *n, const void *ni, const void *sc, const void *uc, int v, int o) { DISPATCH(coop_eden_ldn_connect(EDEN_N(n), ni, sc, uc, v, o), coop_ldn_connect(n, ni, sc, uc, v, o)); }
uint32_t dm_coop_ldn_connect_private(coop_node *n, const void *nc, const void *sc, const void *sp, const void *uc, int v, int o) {
    DISPATCH(coop_eden_ldn_connect_private(EDEN_N(n), nc, sc, sp, uc, v, o), coop_ldn_connect_private(n, nc, sc, sp, uc, v, o));
}
uint32_t dm_coop_ldn_disconnect(coop_node *n) { DISPATCH(coop_eden_ldn_disconnect(EDEN_N(n)), coop_ldn_disconnect(n)); }
uint32_t dm_coop_ldn_network_info(coop_node *n, void *out) { DISPATCH(coop_eden_ldn_network_info(EDEN_N(n), out), coop_ldn_network_info(n, out)); }
uint32_t dm_coop_ldn_ipv4(coop_node *n, uint32_t *ip, uint32_t *mask) { DISPATCH(coop_eden_ldn_ipv4(EDEN_N(n), ip, mask), coop_ldn_ipv4(n, ip, mask)); }
uint32_t dm_coop_ldn_network_config(coop_node *n, void *out) { DISPATCH(coop_eden_ldn_network_config(EDEN_N(n), out), coop_ldn_network_config(n, out)); }
uint32_t dm_coop_ldn_security_parameter(coop_node *n, void *out) { DISPATCH(coop_eden_ldn_security_parameter(EDEN_N(n), out), coop_ldn_security_parameter(n, out)); }
int dm_coop_ldn_disconnect_reason(coop_node *n) {
#if NX_COOP_VENDOR
    DISPATCH(coop_eden_ldn_disconnect_reason(EDEN_N(n)), coop_ldn_disconnect_reason(n));
#else
    return is_eden() ? coop_eden_ldn_disconnect_reason(EDEN_N(n)) : 0;
#endif
}
uint32_t dm_coop_ldn_set_accept_policy(coop_node *n, int p) { DISPATCH(coop_eden_ldn_set_accept_policy(EDEN_N(n), p), coop_ldn_set_accept_policy(n, p)); }
uint32_t dm_coop_ldn_add_accept_filter(coop_node *n, const uint8_t mac[6]) { DISPATCH(coop_eden_ldn_add_accept_filter(EDEN_N(n), mac), coop_ldn_add_accept_filter(n, mac)); }
uint32_t dm_coop_ldn_reject(coop_node *n, uint32_t ip) { DISPATCH(coop_eden_ldn_reject(EDEN_N(n), ip), coop_ldn_reject(n, ip)); }

#if NX_COOP_VENDOR
#define VDISPATCH(eden_call, vendor_call) return is_eden() ? (eden_call) : (vendor_call)
#else
#define VDISPATCH(eden_call, vendor_call) return is_eden() ? (eden_call) : (-100)
#endif

int dm_coop_vnet_is(coop_node *n, int fd) {
#if NX_COOP_VENDOR
    return is_eden() ? coop_eden_vnet_is(EDEN_N(n), fd) : coop_vnet_is(n, fd);
#else
    return is_eden() ? coop_eden_vnet_is(EDEN_N(n), fd) : 0;
#endif
}
int dm_coop_vnet_socket(coop_node *n, int fam, int type, int proto) { VDISPATCH((int)coop_eden_vnet_socket(EDEN_N(n), fam, type, proto), coop_vnet_socket(n, fam, type, proto)); }
int dm_coop_vnet_bind(coop_node *n, int fd, const void *sa, uint32_t len) { VDISPATCH((int)coop_eden_vnet_bind(EDEN_N(n), fd, sa, len), coop_vnet_bind(n, fd, sa, len)); }
int dm_coop_vnet_close(coop_node *n, int fd) { VDISPATCH((int)coop_eden_vnet_close(EDEN_N(n), fd), coop_vnet_close(n, fd)); }
int dm_coop_vnet_setsockopt(coop_node *n, int fd, int l, int o, const void *v, uint32_t len) { VDISPATCH((int)coop_eden_vnet_setsockopt(EDEN_N(n), fd, l, o, v, len), coop_vnet_setsockopt(n, fd, l, o, v, len)); }
int dm_coop_vnet_getsockopt(coop_node *n, int fd, int l, int o, void *v, uint32_t *len) { VDISPATCH((int)coop_eden_vnet_getsockopt(EDEN_N(n), fd, l, o, v, len), coop_vnet_getsockopt(n, fd, l, o, v, len)); }
int dm_coop_vnet_getsockname(coop_node *n, int fd, void *sa, uint32_t *len) { VDISPATCH((int)coop_eden_vnet_getsockname(EDEN_N(n), fd, sa, len), coop_vnet_getsockname(n, fd, sa, len)); }
int dm_coop_vnet_connect(coop_node *n, int fd, const void *sa, uint32_t len) { VDISPATCH((int)coop_eden_vnet_connect(EDEN_N(n), fd, sa, len), coop_vnet_connect(n, fd, sa, len)); }
int dm_coop_vnet_getpeername(coop_node *n, int fd, void *sa, uint32_t *len) { VDISPATCH((int)coop_eden_vnet_getpeername(EDEN_N(n), fd, sa, len), coop_vnet_getpeername(n, fd, sa, len)); }
int dm_coop_vnet_ioctl(coop_node *n, int fd, uint32_t req, void *data) { VDISPATCH((int)coop_eden_vnet_ioctl(EDEN_N(n), fd, req, data), coop_vnet_ioctl(n, fd, req, data)); }
int dm_coop_vnet_fcntl(coop_node *n, int fd, int cmd, int v) { VDISPATCH((int)coop_eden_vnet_fcntl(EDEN_N(n), fd, cmd, v), coop_vnet_fcntl(n, fd, cmd, v)); }
int64_t dm_coop_vnet_sendto(coop_node *n, int fd, const void *buf, uint64_t len, int flags, const void *sa, uint32_t salen) {
    VDISPATCH(coop_eden_vnet_sendto(EDEN_N(n), fd, buf, len, flags, sa, salen), coop_vnet_sendto(n, fd, buf, len, flags, sa, salen));
}
int64_t dm_coop_vnet_recvfrom(coop_node *n, int fd, void *buf, uint64_t len, int flags, void *sa, uint32_t *salen) {
    VDISPATCH(coop_eden_vnet_recvfrom(EDEN_N(n), fd, buf, len, flags, sa, salen), coop_vnet_recvfrom(n, fd, buf, len, flags, sa, salen));
}
int dm_coop_vnet_poll(coop_node *n, coop_pollfd *fds, uint64_t nfds, int timeout_ms) {
#if NX_COOP_VENDOR
    return is_eden() ? coop_eden_vnet_poll(EDEN_N(n), (coop_eden_pollfd *)fds, nfds, timeout_ms) : coop_vnet_poll(n, fds, nfds, timeout_ms);
#else
    return is_eden() ? coop_eden_vnet_poll(EDEN_N(n), (coop_eden_pollfd *)fds, nfds, timeout_ms) : 0;
#endif
}
#else
int dm_coop_room_ip(uint32_t *ip, uint32_t *mask) { (void)ip; (void)mask; return 0; }
int dm_coop_vfd(int fd) { coop_node *n = dm_coop_node(); return n && fd >= COOP_FD_BASE && coop_vnet_is(n, fd); }
#endif

void dm_coop_trace(const char *fn, int64_t r) {
    static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
    static const char *seen_fn[64]; static int64_t seen_r[64]; static int lines[64];
    if (!dm_coop_node()) return;
    pthread_mutex_lock(&mu);
    int i = 0;
    while (i < 64 && seen_fn[i] && seen_fn[i] != fn) i++;
    int log = i < 64 && !(seen_fn[i] == fn && seen_r[i] == r) && lines[i] < 16;
    if (i < 64) { seen_fn[i] = fn; seen_r[i] = r; lines[i] += log; }
    pthread_mutex_unlock(&mu);
    if (log) LOG("coop: %s -> %#llx", fn, (unsigned long long)r);
}
#endif
