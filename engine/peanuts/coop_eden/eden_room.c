// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (src/network/room_member.cpp: the client this ports)
// The Eden room node: reads DM_EDEN_ROOM / DM_EDEN_NICK / DM_EDEN_PASS, resolves host IPv4 or domain names asynchronously on the network thread,
// joins any unicast IPv4 (LAN, Tailscale 100.*, VPN, public IP) without IP-range blocking, and exchanges LDN and proxy packets with the room.
#include "coop_eden.h"
#include <enet/enet.h>
#include <arpa/inet.h>
#include <errno.h>
#include <poll.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

void ce_log(coop_eden_node *n, const char *fmt, ...) {
    char line[512]; va_list a; va_start(a, fmt); vsnprintf(line, sizeof line, fmt, a); va_end(a);
    if (n->h.log) n->h.log(n->h.user, line);
}
void ce_sleep(coop_eden_node *n, int64_t ns) {
    if (n->h.sleep_ns) { n->h.sleep_ns(n->h.user, ns); return; }
    struct timespec t = {ns / 1000000000, ns % 1000000000}; nanosleep(&t, NULL);
}
void ce_lock(coop_eden_node *n) { pthread_mutex_lock(&n->mu); }
void ce_unlock(coop_eden_node *n) {
    int fire = n->fire, st = (int)n->ldn.state; n->fire = 0;
    pthread_mutex_unlock(&n->mu);
    if (fire && n->h.on_state) n->h.on_state(n->h.user, st);
}
int ce_local_ip(coop_eden_node *n, uint8_t ip[4]) { if (atomic_load(&n->room) != CE_ROOM_JOINED) return 0; memcpy(ip, n->fake_ip, 4); return 1; }

static void queue(coop_eden_node *n, const uint8_t *d, size_t len) {
    ce_msg *m = malloc(sizeof *m + len);
    if (!m) return;
    m->next = NULL; m->n = len; memcpy(m->d, d, len);
    pthread_mutex_lock(&n->send_mu);
    if (n->sq_n >= 4096) { pthread_mutex_unlock(&n->send_mu); free(m); return; }
    if (n->sq_tail) n->sq_tail->next = m; else n->sq_head = m;
    n->sq_tail = m; n->sq_n++;
    pthread_mutex_unlock(&n->send_mu);
}
int ce_send(coop_eden_node *n, const ce_w *w) {
    if (atomic_load(&n->room) != CE_ROOM_JOINED || w->bad || !w->n) return 0;
    queue(n, w->p, w->n);
    return 1;
}

static uint64_t now_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (uint64_t)t.tv_sec * 1000 + (uint64_t)t.tv_nsec / 1000000; }

// ---------- messages from the room ----------
static void on_room_information(coop_eden_node *n, const uint8_t *m, size_t len) {
    ce_r r = {m, len, 1, 0};
    char s[256];
    ce_cr_str(&r, s, sizeof s); ce_cr_str(&r, s, sizeof s);   // name, description
    ce_cr_u32(&r); ce_cr_u16(&r);                             // slots, port
    ce_cr_str(&r, s, sizeof s); ce_cr_str(&r, s, sizeof s);   // preferred game, host
    uint32_t count = ce_cr_u32(&r);
    uint8_t ips[CE_ROOM_MAX][4]; int k = 0;
    for (uint32_t i = 0; i < count && !r.bad; i++) {
        uint8_t ip[4];
        ce_cr_str(&r, s, sizeof s); ce_cr_raw(&r, ip, 4); ce_cr_str(&r, s, sizeof s); ce_cr_u64(&r); ce_cr_str(&r, s, sizeof s);
        ce_cr_str(&r, s, sizeof s); ce_cr_str(&r, s, sizeof s); ce_cr_str(&r, s, sizeof s);
        if (k < CE_ROOM_MAX) memcpy(ips[k++], ip, 4);
    }
    if (r.bad) { ce_log(n, "[RED] room: a room information message that does not parse (%zu bytes)", len); return; }
    ce_lock(n);
    if (k) memcpy(n->members, ips, (size_t)k * 4);
    n->nmembers = k;
    n->members_truncated = count > CE_ROOM_MAX ? 1 : 0;
    ce_ldn_on_members(n);
    ce_unlock(n);
}

static const char *refusal(uint8_t id) {
    switch (id) {
    case CE_ID_NAME_COLLISION: return "the nickname is taken or not valid (4 to 20 of A-Z a-z 0-9 space . _ -; DM_EDEN_NICK)";
    case CE_ID_IP_COLLISION: return "the address is taken";
    case CE_ID_VERSION_MISMATCH: return "the room speaks another protocol version";
    case CE_ID_WRONG_PASSWORD: return "wrong password (DM_EDEN_PASS)";
    case CE_ID_ROOM_IS_FULL: return "the room is full";
    case CE_ID_CLOSE_ROOM: return "the room was closed";
    case CE_ID_HOST_KICKED: return "kicked by the host";
    case CE_ID_HOST_BANNED: return "banned by the host";
    }
    return NULL;
}

typedef struct { ENetHost *client; ENetPeer *peer; int ipc_fd; int ipc_drop; uint64_t deadline, retry_at; void *srv; } net_t;

static void reset_room_state(coop_eden_node *n, const char *why) {
    ce_lock(n);
    int was = atomic_exchange(&n->room, CE_ROOM_IDLE);
    n->nmembers = 0;
    n->members_truncated = 0;
    if (was == CE_ROOM_JOINED) { ce_log(n, "room: left (%s)", why); ce_ldn_on_room_lost(n); }
    ce_unlock(n);
}

static void drop(coop_eden_node *n, net_t *t, const char *why) {
    if (t->peer) { enet_peer_reset(t->peer); t->peer = NULL; }
    if (t->ipc_fd >= 0) { close(t->ipc_fd); t->ipc_fd = -1; }
    reset_room_state(n, why);
    t->retry_at = now_ms() + (n->ipc[0] ? 500 : 3000);
}

static void on_receive(coop_eden_node *n, net_t *t, const uint8_t *m, size_t len) {
    if (!len) return;
    switch (m[0]) {
    case CE_ID_PROXY_PACKET: { ce_proxy p; if (!ce_parse_proxy(m, len, &p)) { ce_lock(n); ce_vnet_on_proxy(n, &p); ce_unlock(n); } break; }
    case CE_ID_LDN_PACKET: { ce_ldnp p; if (!ce_parse_ldn(m, len, &p)) { ce_lock(n); ce_ldn_on_packet(n, &p); ce_unlock(n); } break; }
    case CE_ID_ROOM_INFORMATION: on_room_information(n, m, len); break;
    case CE_ID_JOIN_SUCCESS: case CE_ID_JOIN_SUCCESS_AS_MOD: {
        ce_r r = {m, len, 1, 0}; uint8_t ip[4]; ce_cr_raw(&r, ip, 4);
        if (r.bad) break;
        ce_lock(n); memcpy(n->fake_ip, ip, 4); atomic_store(&n->room, CE_ROOM_JOINED); ce_unlock(n);
        n->error[0] = 0;
        ce_log(n, "room: joined %s:%u as %s, address %u.%u.%u.%u", n->server, n->port, n->nick, ip[0], ip[1], ip[2], ip[3]);
        break;
    }
    default: {
        const char *why = refusal(m[0]);
        if (!why) break;
        if (strcmp(n->error, why)) ce_log(n, "[RED] room: %s:%u refused or ended the session: %s", n->server, n->port, why);
        snprintf(n->error, sizeof n->error, "%s", why);
        if (n->ipc[0]) {
            reset_room_state(n, why);
            t->ipc_drop = 1;
        } else {
            drop(n, t, why);
        }
        t->retry_at = now_ms() + 10000;
    }
    }
}

static void send_join(coop_eden_node *n, net_t *t) {
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_JOIN_REQUEST); ce_cw_str(&w, n->nick);
    static const uint8_t none[4] = {255, 255, 255, 255}; ce_cw_raw(&w, none, 4);
    ce_cw_u32(&w, CE_ROOM_VERSION); ce_cw_str(&w, n->pass); ce_cw_str(&w, "");
    ce_w g = {0};
    ce_cw_u8(&g, CE_ID_SET_GAME_INFO); ce_cw_str(&g, n->game_name); ce_cw_u64(&g, n->title_id); ce_cw_str(&g, n->game_version);
    if (!w.bad && !g.bad) {
        enet_peer_send(t->peer, 0, enet_packet_create(w.p, w.n, ENET_PACKET_FLAG_RELIABLE));
        enet_peer_send(t->peer, 0, enet_packet_create(g.p, g.n, ENET_PACKET_FLAG_RELIABLE));
    }
    free(w.p); free(g.p);
}

static void note_err(coop_eden_node *n, const char *err_key, const char *fmt, const char *arg) {
    if (strcmp(n->error, err_key)) {
        snprintf(n->error, sizeof n->error, "%s", err_key);
        ce_log(n, fmt, arg);
    }
}

typedef struct { coop_eden_node *n; net_t *t; } ipc_ctx;
static void ipc_on_frame(void *u, const uint8_t *m, size_t len) {
    ipc_ctx *c = u;
    on_receive(c->n, c->t, m, len);
}

static ce_msg *take_sendq(coop_eden_node *n) {
    pthread_mutex_lock(&n->send_mu);
    ce_msg *m = n->sq_head; n->sq_head = n->sq_tail = NULL; n->sq_n = 0;
    pthread_mutex_unlock(&n->send_mu);
    return m;
}

static void free_msgs(ce_msg *m) {
    while (m) { ce_msg *next = m->next; free(m); m = next; }
}

static void *ipc_main(coop_eden_node *n) {
    net_t t = {0};
    t.ipc_fd = -1;
    ce_ipc_rx rx = {0};
    ipc_ctx ctx = {n, &t};
    while (!atomic_load(&n->stop)) {
        uint64_t now = now_ms();
        if (t.ipc_fd < 0 && now >= t.retry_at) {
            t.ipc_fd = ce_ipc_connect(n->ipc);
            if (t.ipc_fd < 0) {
                note_err(n, "ipc waiting", "room: waiting for persistent lobby bridge (%s)", n->ipc);
                t.retry_at = now + 250;
            } else {
                rx.len = 0;
            }
        }
        if (t.ipc_fd >= 0) {
            struct pollfd pfd = {t.ipc_fd, POLLIN, 0};
            int pr = poll(&pfd, 1, 5);
            if (pr > 0 && ((pfd.revents & (POLLIN | POLLERR | POLLHUP)) != 0)) {
                int rrc = ce_ipc_recv_frames(t.ipc_fd, &rx, ipc_on_frame, &ctx);
                if (t.ipc_drop) {
                    t.ipc_drop = 0;
                    rx.len = 0;
                    if (t.ipc_fd >= 0) { close(t.ipc_fd); t.ipc_fd = -1; }
                } else if (rrc != 0) {
                    rx.len = 0;
                    drop(n, &t, "lobby bridge disconnected");
                }
            } else if (pr < 0 && errno != EINTR) {
                rx.len = 0;
                drop(n, &t, "lobby bridge poll failed");
            }
        } else {
            ce_sleep(n, 5000000);
        }
        ce_msg *m = take_sendq(n);
        if (t.ipc_fd >= 0 && atomic_load(&n->room) == CE_ROOM_JOINED) {
            for (ce_msg *cur = m; cur; cur = cur->next) {
                if (ce_ipc_send_frame(t.ipc_fd, cur->d, (uint32_t)cur->n) != 0) {
                    rx.len = 0;
                    drop(n, &t, "lobby bridge write failed");
                    break;
                }
            }
        }
        free_msgs(m);
    }
    if (t.ipc_fd >= 0) close(t.ipc_fd);
    ce_ipc_rx_free(&rx);
    return NULL;
}

static void *net_main(void *arg) {
    coop_eden_node *n = arg;
    if (n->ipc[0]) return ipc_main(n);
    net_t t = {0}; t.ipc_fd = -1;
    t.client = enet_host_create(NULL, 1, 1, 0, 0);
    if (!t.client) { ce_log(n, "[RED] room: ENet could not make its client host: local wireless stays off"); return NULL; }
#ifdef COOP_EDEN_TEST_SERVER
    if (n->hosting) {
        t.srv = ce_srv_create(n, n->port);
        if (!t.srv) ce_log(n, "[RED] room: could not open a room on UDP port %u (taken?): joining it anyway, in case another app hosts it", n->port);
    }
#endif
    while (!atomic_load(&n->stop)) {
        uint64_t now = now_ms();
        if (!t.peer && now >= t.retry_at) {
            ENetAddress a; memset(&a, 0, sizeof a);
            if (enet_address_set_host(&a, n->server) != 0) {
                note_err(n, "dns failed", "[RED] room: could not resolve %s, trying again every 3 s", n->server);
            } else if (!ce_valid_unicast_ipv4(a.host)) {
                note_err(n, "bad addr", "[RED] room: %s resolved to an unusable IPv4 address", n->server);
            } else {
                a.port = n->port;
                t.peer = enet_host_connect(t.client, &a, 1, 0);
                if (t.peer) {
                    t.deadline = now + CE_ROOM_CONNECT_MS;
                    atomic_store(&n->room, CE_ROOM_CONNECTING);
                }
            }
            if (!t.peer) t.retry_at = now + 3000;
        }
        if (t.peer && atomic_load(&n->room) == CE_ROOM_CONNECTING && now > t.deadline) {
            if (strcmp(n->error, "no answer")) ce_log(n, "room: no answer from %s:%u, trying again every 3 s", n->server, n->port);
            snprintf(n->error, sizeof n->error, "no answer");
            drop(n, &t, "no answer");
        }
#ifdef COOP_EDEN_TEST_SERVER
        if (t.srv) ce_srv_service(t.srv);
#endif
        ENetEvent ev;
        int got = enet_host_service(t.client, &ev, t.srv ? 2 : 5);
        while (got > 0) {
            if (ev.type == ENET_EVENT_TYPE_CONNECT) send_join(n, &t);
            else if (ev.type == ENET_EVENT_TYPE_RECEIVE) { on_receive(n, &t, ev.packet->data, ev.packet->dataLength); enet_packet_destroy(ev.packet); }
            else if (ev.type == ENET_EVENT_TYPE_DISCONNECT) { t.peer = NULL; drop(n, &t, "the connection was lost"); }
            if (!t.client) break;
            got = enet_host_check_events(t.client, &ev);
        }
        ce_msg *m = take_sendq(n);
        for (ce_msg *cur = m; cur; cur = cur->next) {
            if (t.peer && atomic_load(&n->room) == CE_ROOM_JOINED) enet_peer_send(t.peer, 0, enet_packet_create(cur->d, cur->n, ENET_PACKET_FLAG_RELIABLE));
        }
        free_msgs(m);
        enet_host_flush(t.client);
    }
    if (t.peer) { enet_peer_disconnect_now(t.peer, 0); }
    enet_host_destroy(t.client);
#ifdef COOP_EDEN_TEST_SERVER
    if (t.srv) ce_srv_destroy(t.srv);
#endif
    return NULL;
}

// ---------- the settings ----------
static int parse_port(const char *s, uint16_t *out) {
    char *e; long v = strtol(s, &e, 10);
    if (!*s || *e || v < 1 || v > 65535) return 0;
    *out = (uint16_t)v; return 1;
}
static const char *nz(const char *v) { return v ? v : ""; }

static pthread_once_t g_enet_once = PTHREAD_ONCE_INIT;
static int g_enet_ok;
static void enet_once(void) { g_enet_ok = enet_initialize() == 0; }

coop_eden_node *coop_eden_env_node(const coop_eden_hooks *h) {
    const char *e = nz(getenv("DM_EDEN_ROOM"));
    if (!*e || !strcmp(e, "off") || !strcmp(e, "0")) return NULL;
    coop_eden_node *n = calloc(1, sizeof *n);
    if (!n) return NULL;
    if (h) n->h = *h;
    n->port = CE_ROOM_PORT;

    if (!strncmp(e, "ipc:", 4)) {
        const char *sock = e + 4;
        size_t sl = strlen(sock);
        if (!sl || sl >= sizeof n->ipc) goto bad;
        memcpy(n->ipc, sock, sl + 1);
    }
#ifdef COOP_EDEN_TEST_SERVER
    else if (!strcmp(e, "host") || !strncmp(e, "host:", 5)) {
        if (e[4] == ':' && !parse_port(e + 5, &n->port)) goto bad;
        n->hosting = 1;
        strcpy(n->server, "127.0.0.1");
    }
#endif
    else {
        const char *a = !strncmp(e, "join:", 5) ? e + 5 : e;
        const char *colon = strchr(a, ':');
        if (colon && strchr(colon + 1, ':')) goto bad;   // multiple colons (e.g. unbracketed IPv6)
        size_t k = colon ? (size_t)(colon - a) : strlen(a);
        if (!k || k >= sizeof n->server) goto bad;
        memcpy(n->server, a, k);
        n->server[k] = 0;
        if (!strcmp(n->server, "localhost")) strcpy(n->server, "127.0.0.1");
        if (colon && !parse_port(colon + 1, &n->port)) goto bad;
        if (!ce_valid_host_chars(n->server)) goto bad;
        struct in_addr in;
        if (inet_pton(AF_INET, n->server, &in) == 1 && !ce_valid_unicast_ipv4(in.s_addr)) goto bad;
    }

    const char *nick = nz(getenv("DM_EDEN_NICK"));
    if (*nick && ce_valid_nick(nick)) snprintf(n->nick, sizeof n->nick, "%s", nick);
    else {
        if (*nick && !n->ipc[0]) ce_log(n, "[RED] room: DM_EDEN_NICK is not 4 to 20 of A-Z a-z 0-9 space . _ -: a made-up nickname is used");
        struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
        snprintf(n->nick, sizeof n->nick, "Peanuts-%04x", (unsigned)((ts.tv_nsec ^ (long)getpid() * 2654435761u) & 0xFFFF));
    }
    snprintf(n->pass, sizeof n->pass, "%s", nz(getenv("DM_EDEN_PASS")));
#ifdef COOP_EDEN_TEST_SERVER
    snprintf(n->room_name, sizeof n->room_name, "%s's room", n->nick);
    n->slots = 16;
#endif
    if (n->h.game) n->h.game(n->h.user, n->game_name, sizeof n->game_name, &n->title_id, n->game_version, sizeof n->game_version);
    n->next_port = 49152;

    if (!n->ipc[0]) {
        pthread_once(&g_enet_once, enet_once);
        if (!g_enet_ok) { ce_log(n, "[RED] room: ENet did not initialize"); goto bad; }
    }
    pthread_mutex_init(&n->mu, NULL);
    pthread_mutex_init(&n->send_mu, NULL);
    if (pthread_create(&n->thread, NULL, net_main, n)) { ce_log(n, "[RED] room: no network thread"); goto bad; }
    if (n->ipc[0]) ce_log(n, "room: attaching via persistent lobby bridge (%s)", n->ipc);
    else if (n->hosting) ce_log(n, "room: hosting \"%s\" on UDP port %u (%d slots%s) as %s", n->room_name, n->port, n->slots, *n->pass ? ", with a password" : "", n->nick);
    else ce_log(n, "room: joining %s:%u as %s%s", n->server, n->port, n->nick, *n->pass ? " with a password" : "");
    return n;
bad:
    free(n);
    return NULL;
}

void coop_eden_destroy(coop_eden_node *n) {
    if (!n) return;
    atomic_store(&n->stop, 1);
    pthread_join(n->thread, NULL);
    ce_vnet_reset(n);
    while (n->sq_head) { ce_msg *m = n->sq_head; n->sq_head = m->next; free(m); }
    pthread_mutex_destroy(&n->send_mu);
    pthread_mutex_destroy(&n->mu);
    free(n);
}
