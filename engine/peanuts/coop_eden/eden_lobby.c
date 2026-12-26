// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (src/network/room_member.cpp)
// Persistent Eden Room lobby connection + AF_UNIX packet relay for :game (Phase 5).
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "eden_lobby.h"
#include <enet/enet.h>
#include <arpa/inet.h>
#include <errno.h>
#include <limits.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

typedef struct lmsg { struct lmsg *next; int kind; size_t n; uint8_t d[]; } lmsg_t;
enum { LMSG_ENET = 0, LMSG_GAME = 1 };

struct eden_lobby {
    eden_lobby_cb cb;
    void *user;

    pthread_mutex_t mu;
    uint64_t next_version;
    eden_lobby_snapshot_t snap;
    char pass[64];
    char ipc_name[108];
    char game_name[128];
    uint64_t title_id;
    char game_version[32];

    uint8_t *last_room_pkt;
    size_t last_room_len;

    char last_self_chat[512];
    uint64_t last_self_chat_ms;

    pthread_mutex_t q_mu;
    lmsg_t *q_head, *q_tail;
    int q_n;

    pthread_t thread;
    int thread_up;
    atomic_int stop;
};

static uint64_t now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000 + (uint64_t)t.tv_nsec / 1000000;
}

static void notify_cb(eden_lobby *l, uint64_t ver) {
    if (l->cb) l->cb(l->user, ver);
}

static uint64_t bump_locked(eden_lobby *l) {
    l->snap.version = ++l->next_version;
    return l->snap.version;
}

static void push_chat_locked(eden_lobby *l, int is_sys, const char *sender, const char *text) {
    eden_lobby_snapshot_t *s = &l->snap;
    if (s->nchat >= EDEN_LOBBY_CHAT_MAX) {
        memmove(&s->chat[0], &s->chat[1], sizeof(s->chat[0]) * (EDEN_LOBBY_CHAT_MAX - 1));
        s->nchat = EDEN_LOBBY_CHAT_MAX - 1;
    }
    eden_lobby_chat *c = &s->chat[s->nchat++];
    c->id = l->next_version + 1;
    c->is_system = is_sys ? 1 : 0;
    c->ts_sec = (int64_t)time(NULL);
    snprintf(c->sender, sizeof c->sender, "%s", sender ? sender : "");
    snprintf(c->text, sizeof c->text, "%s", text ? text : "");
}

static void enqueue(eden_lobby *l, int kind, const uint8_t *d, size_t n) {
    lmsg_t *m = malloc(sizeof *m + n);
    if (!m) return;
    m->next = NULL; m->kind = kind; m->n = n;
    if (n) memcpy(m->d, d, n);
    pthread_mutex_lock(&l->q_mu);
    if (l->q_n >= 4096) { pthread_mutex_unlock(&l->q_mu); free(m); return; }
    if (l->q_tail) l->q_tail->next = m; else l->q_head = m;
    l->q_tail = m; l->q_n++;
    pthread_mutex_unlock(&l->q_mu);
}

static lmsg_t *take_q(eden_lobby *l) {
    pthread_mutex_lock(&l->q_mu);
    lmsg_t *m = l->q_head; l->q_head = l->q_tail = NULL; l->q_n = 0;
    pthread_mutex_unlock(&l->q_mu);
    return m;
}

static void clear_q(eden_lobby *l) {
    lmsg_t *m = take_q(l);
    while (m) { lmsg_t *nx = m->next; free(m); m = nx; }
}

typedef struct {
    ENetHost *client;
    ENetPeer *peer;
    int ipc_listen_fd;
    int ipc_fd;
    ce_ipc_rx ipc_rx;
    int ever_joined;
    int fatal;
    uint64_t deadline;
    uint64_t retry_at;
    uint64_t rtt_next_ms;
} lnet_t;

static int read_peer_rtt(const ENetPeer *peer) {
    // ENet initializes roundTripTime to 500 and sets lastReceiveTime >= 1 only after timing a real ACK.
    if (!peer || peer->lastReceiveTime == 0) return -1;
    enet_uint32 r = peer->roundTripTime;
    if (r < 1) return 1;
    return r > (enet_uint32)INT_MAX ? INT_MAX : (int)r;
}

static void update_rtt(eden_lobby *l, lnet_t *t, uint64_t now) {
    if (now < t->rtt_next_ms) return;
    int rtt = read_peer_rtt(t->peer);
    if (rtt < 0) return;
    t->rtt_next_ms = now + 2000;
    int changed = 0;
    uint64_t ver = 0;
    pthread_mutex_lock(&l->mu);
    if (l->snap.state == EDEN_LOBBY_CONNECTED && l->snap.rtt_ms != rtt) {
        l->snap.rtt_ms = rtt;
        ver = l->snap.version;
        changed = 1;
    }
    pthread_mutex_unlock(&l->mu);
    if (changed) notify_cb(l, ver);
}

static void close_ipc_client(lnet_t *t) {
    if (t->ipc_fd >= 0) { close(t->ipc_fd); t->ipc_fd = -1; }
    t->ipc_rx.len = 0;
}

static void ipc_send_safe(lnet_t *t, const uint8_t *d, size_t len) {
    if (t->ipc_fd < 0 || !len || len > CE_IPC_MAX_FRAME) return;
    if (ce_ipc_send_frame(t->ipc_fd, d, (uint32_t)len) != 0) close_ipc_client(t);
}

static void send_ipc_bootstrap(eden_lobby *l, lnet_t *t) {
    if (t->ipc_fd < 0) return;
    uint8_t ip[4]; int joined = 0;
    uint8_t *rpkt = NULL; size_t rlen = 0;
    pthread_mutex_lock(&l->mu);
    if (l->snap.state == EDEN_LOBBY_CONNECTED) {
        joined = 1;
        memcpy(ip, l->snap.fake_ip, 4);
        if (l->last_room_pkt && l->last_room_len) {
            rpkt = malloc(l->last_room_len);
            if (rpkt) { memcpy(rpkt, l->last_room_pkt, l->last_room_len); rlen = l->last_room_len; }
        }
    }
    pthread_mutex_unlock(&l->mu);
    if (!joined) { free(rpkt); return; }
    if (rpkt) { ipc_send_safe(t, rpkt, rlen); free(rpkt); }
    uint8_t jpkt[5] = {CE_ID_JOIN_SUCCESS, ip[0], ip[1], ip[2], ip[3]};
    ipc_send_safe(t, jpkt, sizeof jpkt);
}

static void send_game_packet(ENetPeer *peer, const char *gname, uint64_t tid, const char *gver) {
    if (!peer) return;
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_SET_GAME_INFO);
    ce_cw_str(&w, gname ? gname : "");
    ce_cw_u64(&w, tid);
    ce_cw_str(&w, gver ? gver : "");
    if (!w.bad) enet_peer_send(peer, 0, enet_packet_create(w.p, w.n, ENET_PACKET_FLAG_RELIABLE));
    free(w.p);
}

static void send_join(eden_lobby *l, lnet_t *t) {
    char nick[24], pass[64], gname[128], gver[32]; uint64_t tid;
    pthread_mutex_lock(&l->mu);
    snprintf(nick, sizeof nick, "%s", l->snap.nick);
    snprintf(pass, sizeof pass, "%s", l->pass);
    snprintf(gname, sizeof gname, "%s", l->game_name);
    tid = l->title_id;
    snprintf(gver, sizeof gver, "%s", l->game_version);
    pthread_mutex_unlock(&l->mu);

    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_JOIN_REQUEST); ce_cw_str(&w, nick);
    static const uint8_t none[4] = {255, 255, 255, 255}; ce_cw_raw(&w, none, 4);
    ce_cw_u32(&w, CE_ROOM_VERSION); ce_cw_str(&w, pass); ce_cw_str(&w, "");
    if (!w.bad) enet_peer_send(t->peer, 0, enet_packet_create(w.p, w.n, ENET_PACKET_FLAG_RELIABLE));
    free(w.p);
    send_game_packet(t->peer, gname, tid, gver);
}

static void on_room_info(eden_lobby *l, lnet_t *t, const uint8_t *m, size_t len) {
    ce_r r = {m, len, 1, 0};
    char rname[128], desc[256], pref[128], host[64];
    ce_cr_str(&r, rname, sizeof rname);
    ce_cr_str(&r, desc, sizeof desc);
    uint32_t slots = ce_cr_u32(&r);
    ce_cr_u16(&r);   // port
    ce_cr_str(&r, pref, sizeof pref);
    ce_cr_str(&r, host, sizeof host);
    uint32_t count = ce_cr_u32(&r);

    eden_lobby_member *tmp = malloc(CE_ROOM_MAX * sizeof *tmp);
    if (!tmp) return;
    int nmem = 0;
    for (uint32_t i = 0; i < count && !r.bad; i++) {
        char nick[24], gname[128], ver[32], uname[64], av[256], tok[128];
        uint8_t ip[4];
        ce_cr_str(&r, nick, sizeof nick);
        ce_cr_raw(&r, ip, 4);
        ce_cr_str(&r, gname, sizeof gname);
        uint64_t gid = ce_cr_u64(&r);
        ce_cr_str(&r, ver, sizeof ver);
        ce_cr_str(&r, uname, sizeof uname);
        ce_cr_str(&r, av, sizeof av);
        ce_cr_str(&r, tok, sizeof tok);
        if (nmem < CE_ROOM_MAX) {
            eden_lobby_member *dst = &tmp[nmem++];
            memset(dst, 0, sizeof *dst);
            snprintf(dst->nick, sizeof dst->nick, "%s", nick);
            memcpy(dst->fake_ip, ip, 4);
            snprintf(dst->game_name, sizeof dst->game_name, "%s", gname);
            dst->game_id = gid;
            snprintf(dst->game_version, sizeof dst->game_version, "%s", ver);
        }
    }
    if (r.bad) { free(tmp); return; }

    uint8_t *copy = malloc(len);
    if (copy) memcpy(copy, m, len);

    pthread_mutex_lock(&l->mu);
    snprintf(l->snap.room_name, sizeof l->snap.room_name, "%s", rname);
    l->snap.slots = slots;
    l->snap.nmembers = nmem;
    if (nmem) memcpy(l->snap.members, tmp, (size_t)nmem * sizeof tmp[0]);
    if (copy) { free(l->last_room_pkt); l->last_room_pkt = copy; l->last_room_len = len; }
    uint64_t ver = bump_locked(l);
    pthread_mutex_unlock(&l->mu);
    free(tmp);

    ipc_send_safe(t, m, len);
    notify_cb(l, ver);
}

static const char *refusal_msg(uint8_t id) {
    switch (id) {
    case CE_ID_NAME_COLLISION: return "Nickname is already taken or invalid (4-20 chars).";
    case CE_ID_IP_COLLISION: return "Virtual IP address collision in room.";
    case CE_ID_VERSION_MISMATCH: return "Room protocol version mismatch.";
    case CE_ID_WRONG_PASSWORD: return "Wrong room password.";
    case CE_ID_ROOM_IS_FULL: return "Room is full.";
    case CE_ID_CLOSE_ROOM: return "Room was closed by the host.";
    case CE_ID_HOST_KICKED: return "You were kicked by the host.";
    case CE_ID_HOST_BANNED: return "You were banned by the host.";
    default: return NULL;
    }
}

static void fail_session(eden_lobby *l, lnet_t *t, const char *err) {
    if (t->peer) { enet_peer_reset(t->peer); t->peer = NULL; }
    uint8_t close_pkt[1] = {CE_ID_CLOSE_ROOM};
    ipc_send_safe(t, close_pkt, sizeof close_pkt);
    t->fatal = 1;
    t->rtt_next_ms = 0;
    pthread_mutex_lock(&l->mu);
    l->snap.state = EDEN_LOBBY_FAILED;
    l->snap.rtt_ms = -1;
    snprintf(l->snap.error, sizeof l->snap.error, "%s", err);
    push_chat_locked(l, 1, "", err);
    uint64_t ver = bump_locked(l);
    pthread_mutex_unlock(&l->mu);
    notify_cb(l, ver);
}

static void drop_session(eden_lobby *l, lnet_t *t, const char *why) {
    if (t->peer) { enet_peer_reset(t->peer); t->peer = NULL; }
    uint8_t close_pkt[1] = {CE_ID_CLOSE_ROOM};
    ipc_send_safe(t, close_pkt, sizeof close_pkt);
    if (!t->ever_joined) {
        fail_session(l, t, why);
        return;
    }
    t->rtt_next_ms = 0;
    pthread_mutex_lock(&l->mu);
    int was_joined = l->snap.state == EDEN_LOBBY_CONNECTED;
    l->snap.state = EDEN_LOBBY_RECONNECTING;
    l->snap.rtt_ms = -1;
    snprintf(l->snap.error, sizeof l->snap.error, "%s", why);
    if (was_joined) push_chat_locked(l, 1, "", why);
    uint64_t ver = bump_locked(l);
    pthread_mutex_unlock(&l->mu);
    notify_cb(l, ver);
    t->retry_at = now_ms() + 3000;
}

static void on_receive(eden_lobby *l, lnet_t *t, const uint8_t *m, size_t len) {
    if (!len) return;
    switch (m[0]) {
    case CE_ID_PROXY_PACKET:
    case CE_ID_LDN_PACKET:
        ipc_send_safe(t, m, len);
        break;
    case CE_ID_ROOM_INFORMATION:
        on_room_info(l, t, m, len);
        break;
    case CE_ID_JOIN_SUCCESS:
    case CE_ID_JOIN_SUCCESS_AS_MOD: {
        ce_r r = {m, len, 1, 0}; uint8_t ip[4]; ce_cr_raw(&r, ip, 4);
        if (r.bad) break;
        t->ever_joined = 1;
        int rtt = read_peer_rtt(t->peer);
        t->rtt_next_ms = rtt > 0 ? now_ms() + 2000 : 0;
        pthread_mutex_lock(&l->mu);
        memcpy(l->snap.fake_ip, ip, 4);
        int was_reconn = l->snap.state == EDEN_LOBBY_RECONNECTING;
        l->snap.state = EDEN_LOBBY_CONNECTED;
        l->snap.rtt_ms = rtt;
        l->snap.error[0] = 0;
        if (was_reconn) push_chat_locked(l, 1, "", "Reconnected to the room.");
        uint64_t ver = bump_locked(l);
        pthread_mutex_unlock(&l->mu);
        send_ipc_bootstrap(l, t);
        notify_cb(l, ver);
        break;
    }
    case CE_ID_CHAT_MESSAGE: {
        ce_r r = {m, len, 1, 0};
        char nick[64], uname[64], text[512];
        ce_cr_str(&r, nick, sizeof nick);
        ce_cr_str(&r, uname, sizeof uname);
        ce_cr_str(&r, text, sizeof text);
        if (r.bad || !text[0]) break;
        uint64_t now = now_ms();
        pthread_mutex_lock(&l->mu);
        int dup = !strcmp(nick, l->snap.nick) && !strcmp(text, l->last_self_chat) && (now - l->last_self_chat_ms) < 2500;
        if (dup) l->last_self_chat[0] = 0;
        uint64_t ver = l->snap.version;
        if (!dup) {
            push_chat_locked(l, 0, nick, text);
            ver = bump_locked(l);
        }
        pthread_mutex_unlock(&l->mu);
        if (!dup) notify_cb(l, ver);
        break;
    }
    case CE_ID_STATUS_MESSAGE: {
        ce_r r = {m, len, 1, 0};
        uint8_t type = ce_cr_u8(&r);
        char nick[64], uname[64];
        ce_cr_str(&r, nick, sizeof nick);
        ce_cr_str(&r, uname, sizeof uname);
        if (r.bad) break;
        char line[128];
        const char *who = nick[0] ? nick : (uname[0] ? uname : "A player");
        switch (type) {
        case CE_STATUS_MEMBER_JOIN: snprintf(line, sizeof line, "%s joined the room", who); break;
        case CE_STATUS_MEMBER_LEAVE: snprintf(line, sizeof line, "%s left the room", who); break;
        case CE_STATUS_MEMBER_KICKED: snprintf(line, sizeof line, "%s was kicked", who); break;
        case CE_STATUS_MEMBER_BANNED: snprintf(line, sizeof line, "%s was banned", who); break;
        default: snprintf(line, sizeof line, "%s updated status (%u)", who, type); break;
        }
        pthread_mutex_lock(&l->mu);
        push_chat_locked(l, 1, "", line);
        uint64_t ver = bump_locked(l);
        pthread_mutex_unlock(&l->mu);
        notify_cb(l, ver);
        break;
    }
    default: {
        const char *why = refusal_msg(m[0]);
        if (why) fail_session(l, t, why);
        break;
    }
    }
}

typedef struct { eden_lobby *l; lnet_t *t; } l_ipc_ctx;
static void on_ipc_frame(void *u, const uint8_t *m, size_t len) {
    l_ipc_ctx *c = u;
    if (!len || !c->t->peer) return;
    if (m[0] == CE_ID_LDN_PACKET || m[0] == CE_ID_PROXY_PACKET) {
        enet_peer_send(c->t->peer, 0, enet_packet_create(m, len, ENET_PACKET_FLAG_RELIABLE));
    }
}

static pthread_once_t g_lobby_enet_once = PTHREAD_ONCE_INIT;
static int g_lobby_enet_ok;
static void lobby_enet_once(void) { g_lobby_enet_ok = enet_initialize() == 0; }
static _Atomic uint64_t g_ping_gen;

static int resolve_host(const char *host, uint16_t port, ENetAddress *out, const char **err) {
    memset(out, 0, sizeof *out);
    char resolve[256];
    snprintf(resolve, sizeof resolve, "%s", !strcmp(host, "localhost") ? "127.0.0.1" : host);
    if (enet_address_set_host(out, resolve) != 0) {
        if (err) *err = "Could not resolve host name.";
        return -1;
    }
    if (!ce_valid_unicast_ipv4(out->host)) {
        if (err) *err = "Host resolved to an unusable IPv4 address.";
        return -2;
    }
    out->port = port;
    return 0;
}

static void *lobby_main(void *arg) {
    eden_lobby *l = arg;
    lnet_t t = {0};
    t.ipc_listen_fd = -1;
    t.ipc_fd = -1;

    t.client = enet_host_create(NULL, 1, 1, 0, 0);
    if (!t.client) {
        fail_session(l, &t, "Could not create ENet network host.");
        return NULL;
    }
    if (l->ipc_name[0]) t.ipc_listen_fd = ce_ipc_listen(l->ipc_name);

    char host[256]; uint16_t port;
    pthread_mutex_lock(&l->mu);
    snprintf(host, sizeof host, "%s", l->snap.host_addr);
    port = l->snap.port;
    pthread_mutex_unlock(&l->mu);

    while (!atomic_load(&l->stop) && !t.fatal) {
        uint64_t now = now_ms();
        if (!t.peer && now >= t.retry_at) {
            ENetAddress a;
            const char *rerr = NULL;
            int rc = resolve_host(host, port, &a, &rerr);
            if (rc != 0) {
                if (!t.ever_joined || rc != -1) { fail_session(l, &t, rerr); break; }
                t.retry_at = now + 3000;
            } else {
                t.peer = enet_host_connect(t.client, &a, 1, 0);
                if (!t.peer) {
                    if (!t.ever_joined) { fail_session(l, &t, "Could not open ENet connection."); break; }
                    t.retry_at = now + 3000;
                } else {
                    t.deadline = now + CE_ROOM_CONNECT_MS;
                }
            }
        }

        if (t.peer && !t.ever_joined && now > t.deadline) {
            char msg[192];
            snprintf(msg, sizeof msg, "No answer from %.140s:%u", host, port);
            fail_session(l, &t, msg);
            break;
        }
        if (t.peer && t.ever_joined) {
            int st;
            pthread_mutex_lock(&l->mu); st = l->snap.state; pthread_mutex_unlock(&l->mu);
            if (st == EDEN_LOBBY_RECONNECTING && now > t.deadline) {
                if (t.peer) { enet_peer_reset(t.peer); t.peer = NULL; }
                t.retry_at = now + 3000;
            }
        }

        struct pollfd pfds[3];
        int nfds = 0;
        pfds[nfds++] = (struct pollfd){t.client->socket, POLLIN, 0};
        if (t.ipc_listen_fd >= 0) pfds[nfds++] = (struct pollfd){t.ipc_listen_fd, POLLIN, 0};
        if (t.ipc_fd >= 0) pfds[nfds++] = (struct pollfd){t.ipc_fd, POLLIN, 0};
        poll(pfds, (nfds_t)nfds, 5);

        if (t.ipc_listen_fd >= 0) {
            int accepted = ce_ipc_accept(t.ipc_listen_fd);
            if (accepted >= 0) {
                close_ipc_client(&t);
                t.ipc_fd = accepted;
                send_ipc_bootstrap(l, &t);
            }
        }
        if (t.ipc_fd >= 0) {
            l_ipc_ctx ctx = {l, &t};
            if (ce_ipc_recv_frames(t.ipc_fd, &t.ipc_rx, on_ipc_frame, &ctx) != 0) {
                close_ipc_client(&t);
            }
        }

        ENetEvent ev;
        int got = enet_host_service(t.client, &ev, 0);
        while (got > 0) {
            if (ev.type == ENET_EVENT_TYPE_CONNECT) {
                send_join(l, &t);
            } else if (ev.type == ENET_EVENT_TYPE_RECEIVE) {
                on_receive(l, &t, ev.packet->data, ev.packet->dataLength);
                enet_packet_destroy(ev.packet);
            } else if (ev.type == ENET_EVENT_TYPE_DISCONNECT) {
                t.peer = NULL;
                drop_session(l, &t, "Disconnected from room, reconnecting...");
            }
            if (t.fatal || atomic_load(&l->stop)) break;
            got = enet_host_check_events(t.client, &ev);
        }
        if (!t.fatal && !atomic_load(&l->stop)) update_rtt(l, &t, now_ms());

        lmsg_t *m = take_q(l);
        for (lmsg_t *cur = m; cur; cur = cur->next) {
            if (!t.peer) continue;
            if (cur->kind == LMSG_GAME) {
                pthread_mutex_lock(&l->mu);
                int joined = l->snap.state == EDEN_LOBBY_CONNECTED;
                char gn[128], gv[32]; snprintf(gn, sizeof gn, "%s", l->game_name);
                uint64_t tid = l->title_id;
                snprintf(gv, sizeof gv, "%s", l->game_version);
                pthread_mutex_unlock(&l->mu);
                if (joined) send_game_packet(t.peer, gn, tid, gv);
            } else {
                pthread_mutex_lock(&l->mu);
                int joined = l->snap.state == EDEN_LOBBY_CONNECTED;
                pthread_mutex_unlock(&l->mu);
                if (joined) enet_peer_send(t.peer, 0, enet_packet_create(cur->d, cur->n, ENET_PACKET_FLAG_RELIABLE));
            }
        }
        while (m) { lmsg_t *nx = m->next; free(m); m = nx; }
        enet_host_flush(t.client);
    }

    if (t.peer) { enet_peer_disconnect_now(t.peer, 0); enet_host_flush(t.client); }
    close_ipc_client(&t);
    ce_ipc_rx_free(&t.ipc_rx);
    if (t.ipc_listen_fd >= 0) close(t.ipc_listen_fd);
    enet_host_destroy(t.client);
    return NULL;
}

static void stop_thread(eden_lobby *l) {
    if (!l->thread_up) return;
    atomic_store(&l->stop, 1);
    pthread_join(l->thread, NULL);
    l->thread_up = 0;
    clear_q(l);
}

eden_lobby *eden_lobby_create(eden_lobby_cb cb, void *user) {
    pthread_once(&g_lobby_enet_once, lobby_enet_once);
    if (!g_lobby_enet_ok) return NULL;
    eden_lobby *l = calloc(1, sizeof *l);
    if (!l) return NULL;
    l->cb = cb; l->user = user;
    l->snap.rtt_ms = -1;
    pthread_mutex_init(&l->mu, NULL);
    pthread_mutex_init(&l->q_mu, NULL);
    return l;
}

void eden_lobby_destroy(eden_lobby *l) {
    if (!l) return;
    stop_thread(l);
    free(l->last_room_pkt);
    pthread_mutex_destroy(&l->q_mu);
    pthread_mutex_destroy(&l->mu);
    free(l);
}

int eden_lobby_connect(eden_lobby *l, const char *host, uint16_t port, const char *nick, const char *pass, const char *ipc_name) {
    if (!l || !host || !*host || !port) return -1;
    if (!ce_valid_host_chars(host)) return -1;
    struct in_addr in;
    if (strcmp(host, "localhost") != 0 && inet_pton(AF_INET, host, &in) == 1 && !ce_valid_unicast_ipv4(in.s_addr)) return -1;

    stop_thread(l);

    pthread_mutex_lock(&l->mu);
    char saved_gname[128], saved_gver[32];
    snprintf(saved_gname, sizeof saved_gname, "%s", l->game_name);
    uint64_t saved_tid = l->title_id;
    snprintf(saved_gver, sizeof saved_gver, "%s", l->game_version);
    memset(&l->snap, 0, sizeof l->snap);
    l->snap.rtt_ms = -1;
    free(l->last_room_pkt); l->last_room_pkt = NULL; l->last_room_len = 0;
    l->last_self_chat[0] = 0;

    l->snap.state = EDEN_LOBBY_CONNECTING;
    snprintf(l->snap.host_addr, sizeof l->snap.host_addr, "%s", host);
    l->snap.port = port;
    if (nick && *nick && ce_valid_nick(nick)) {
        snprintf(l->snap.nick, sizeof l->snap.nick, "%s", nick);
    } else {
        struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
        snprintf(l->snap.nick, sizeof l->snap.nick, "Peanuts-%04x", (unsigned)((ts.tv_nsec ^ (long)getpid() * 2654435761u) & 0xFFFF));
    }
    snprintf(l->pass, sizeof l->pass, "%s", pass ? pass : "");
    snprintf(l->ipc_name, sizeof l->ipc_name, "%s", ipc_name ? ipc_name : "");
    snprintf(l->game_name, sizeof l->game_name, "%s", saved_gname);
    l->title_id = saved_tid;
    snprintf(l->game_version, sizeof l->game_version, "%s", saved_gver);
    uint64_t ver = bump_locked(l);
    pthread_mutex_unlock(&l->mu);

    atomic_store(&l->stop, 0);
    if (pthread_create(&l->thread, NULL, lobby_main, l) != 0) {
        pthread_mutex_lock(&l->mu);
        l->snap.state = EDEN_LOBBY_FAILED;
        snprintf(l->snap.error, sizeof l->snap.error, "Could not start network thread.");
        ver = bump_locked(l);
        pthread_mutex_unlock(&l->mu);
        notify_cb(l, ver);
        return -1;
    }
    l->thread_up = 1;
    notify_cb(l, ver);
    return 0;
}

void eden_lobby_disconnect(eden_lobby *l) {
    if (!l) return;
    stop_thread(l);
    pthread_mutex_lock(&l->mu);
    memset(&l->snap, 0, sizeof l->snap);
    l->snap.rtt_ms = -1;
    free(l->last_room_pkt); l->last_room_pkt = NULL; l->last_room_len = 0;
    l->snap.state = EDEN_LOBBY_OFF;
    uint64_t ver = bump_locked(l);
    pthread_mutex_unlock(&l->mu);
    notify_cb(l, ver);
}

void eden_lobby_set_game(eden_lobby *l, const char *game_name, uint64_t title_id, const char *game_version) {
    if (!l) return;
    pthread_mutex_lock(&l->mu);
    snprintf(l->game_name, sizeof l->game_name, "%s", game_name ? game_name : "");
    l->title_id = title_id;
    snprintf(l->game_version, sizeof l->game_version, "%s", game_version ? game_version : "");
    int up = l->thread_up && l->snap.state == EDEN_LOBBY_CONNECTED;
    pthread_mutex_unlock(&l->mu);
    if (up) enqueue(l, LMSG_GAME, NULL, 0);
}

int eden_lobby_send_chat(eden_lobby *l, const char *text) {
    if (!l || !text || !*text) return -1;
    char msg[501];
    snprintf(msg, sizeof msg, "%s", text);
    for (char *p = msg; *p; p++) if (*p == '\r' || *p == '\n') *p = ' ';
    size_t len = strlen(msg);
    while (len > 0 && msg[len - 1] == ' ') msg[--len] = 0;
    if (!len) return -1;

    uint64_t ver = 0;
    pthread_mutex_lock(&l->mu);
    if (l->snap.state != EDEN_LOBBY_CONNECTED) { pthread_mutex_unlock(&l->mu); return -1; }
    snprintf(l->last_self_chat, sizeof l->last_self_chat, "%s", msg);
    l->last_self_chat_ms = now_ms();
    push_chat_locked(l, 0, l->snap.nick, msg);
    ver = bump_locked(l);
    pthread_mutex_unlock(&l->mu);

    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_CHAT_MESSAGE);
    ce_cw_str(&w, msg);
    if (!w.bad) enqueue(l, LMSG_ENET, w.p, w.n);
    free(w.p);
    notify_cb(l, ver);
    return 0;
}

void eden_lobby_snapshot(eden_lobby *l, eden_lobby_snapshot_t *out) {
    if (!l || !out) return;
    pthread_mutex_lock(&l->mu);
    *out = l->snap;
    pthread_mutex_unlock(&l->mu);
}

void eden_lobby_ping_set_gen(uint64_t gen) {
    uint64_t cur = atomic_load(&g_ping_gen);
    while (gen > cur && !atomic_compare_exchange_weak(&g_ping_gen, &cur, gen)) {}
}

int eden_lobby_ping(const char *host, uint16_t port, int timeout_ms, uint64_t gen) {
    if (!host || !*host || !port || timeout_ms <= 0 || !ce_valid_host_chars(host)) return -1;
    pthread_once(&g_lobby_enet_once, lobby_enet_once);
    if (!g_lobby_enet_ok) return -1;
    if (atomic_load(&g_ping_gen) != gen) return -1;

    ENetAddress a;
    if (resolve_host(host, port, &a, NULL) != 0) return -1;
    if (atomic_load(&g_ping_gen) != gen) return -1;

    ENetHost *client = enet_host_create(NULL, 1, 1, 0, 0);
    if (!client) return -1;
    ENetPeer *peer = enet_host_connect(client, &a, 1, 0);
    if (!peer) { enet_host_destroy(client); return -1; }

    uint64_t t0 = now_ms();
    uint64_t deadline = t0 + (uint64_t)timeout_ms;
    int rtt = -1;
    while (atomic_load(&g_ping_gen) == gen) {
        uint64_t now = now_ms();
        if (now >= deadline) break;
        uint64_t left = deadline - now;
        enet_uint32 wait = left < 50 ? (enet_uint32)left : 50;
        ENetEvent ev;
        int rc = enet_host_service(client, &ev, wait);
        if (rc < 0) break;
        if (rc == 0) continue;
        if (ev.type == ENET_EVENT_TYPE_CONNECT) {
            uint64_t d = now_ms() - t0;
            rtt = d < 1 ? 1 : (d > INT_MAX ? INT_MAX : (int)d);
            enet_peer_disconnect_now(ev.peer, 0);
            break;
        }
        if (ev.type == ENET_EVENT_TYPE_RECEIVE) {
            enet_packet_destroy(ev.packet);
        } else if (ev.type == ENET_EVENT_TYPE_DISCONNECT) {
            break;
        }
    }
    enet_host_destroy(client);
    return rtt;
}
