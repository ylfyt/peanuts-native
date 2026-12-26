// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (src/network/room.cpp: the room this ports)
// Standalone private Eden room server (network version 1, ENet over UDP).
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "eden_host.h"
#include <enet/enet.h>
#include <arpa/inet.h>
#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum {
    HOST_CMD_KICK = 1,
    HOST_CMD_BAN = 2,
    HOST_CMD_UNBAN = 3,
    HOST_CMD_CLEAR_BANS = 4,
    HOST_EXTRA_PEERS = 4,
    HOST_POLL_MS = 5
};

typedef struct host_cmd {
    struct host_cmd *next;
    int kind;
    char text[64];
    uint32_t ip;
} host_cmd_t;

typedef struct {
    ENetPeer *peer;
    char nick[24];
    uint8_t ip[4];
    char game[128];
    uint64_t game_id;
    char version[32];
} host_member_t;

struct eden_host {
    ENetHost *host;
    char room_name[65];
    char pass[64];
    uint16_t port;
    int slots;

    host_member_t m[EDEN_HOST_MAX_SLOTS];
    int count;
    ENetPeer *host_peer;
    char host_nick[24];
    char host_game[128];

    uint32_t bans[EDEN_HOST_MAX_BANS];
    int nban;

    pthread_mutex_t ban_mu;
    uint32_t ban_snap[EDEN_HOST_MAX_BANS];
    int nban_snap;

    pthread_mutex_t cmd_mu;
    host_cmd_t *cq_head, *cq_tail;
    int cq_n;

    pthread_t thread;
    atomic_int stop;
};

static pthread_once_t g_host_enet_once = PTHREAD_ONCE_INIT;
static int g_host_enet_ok;
static void host_enet_once(void) { g_host_enet_ok = enet_initialize() == 0; }

static void set_err(char *out, size_t cap, const char *msg) {
    if (out && cap) snprintf(out, cap, "%s", msg ? msg : "");
}

static void clean_single_line(char *dst, size_t cap, const char *src) {
    if (!cap) return;
    size_t i = 0, j = 0;
    for (; src && src[i] && j + 1 < cap; i++) {
        unsigned char b = (unsigned char)src[i];
        dst[j++] = (b == '\r' || b == '\n' || b == '\t') ? ' ' : (char)b;
    }
    dst[j] = 0;
    size_t start = 0;
    while (start < j && dst[start] == ' ') start++;
    while (j > start && dst[j - 1] == ' ') j--;
    if (start > 0 && j > start) memmove(dst, dst + start, j - start);
    dst[j - start] = 0;
}

static void to_peer(ENetPeer *p, const ce_w *w) {
    if (p && !w->bad && w->n) enet_peer_send(p, 0, enet_packet_create(w->p, w->n, ENET_PACKET_FLAG_RELIABLE));
}

static void to_all(eden_host *h, const ce_w *w, ENetPeer *except) {
    for (int i = 0; i < h->count; i++) {
        if (h->m[i].peer != except) to_peer(h->m[i].peer, w);
    }
}

static host_member_t *find_peer(eden_host *h, ENetPeer *p) {
    for (int i = 0; i < h->count; i++) if (h->m[i].peer == p) return &h->m[i];
    return NULL;
}

static host_member_t *find_nick(eden_host *h, const char *nick) {
    for (int i = 0; i < h->count; i++) if (!strcmp(h->m[i].nick, nick)) return &h->m[i];
    return NULL;
}

static host_member_t *find_ip(eden_host *h, const uint8_t ip[4]) {
    for (int i = 0; i < h->count; i++) if (!memcmp(h->m[i].ip, ip, 4)) return &h->m[i];
    return NULL;
}

static void reply(ENetPeer *p, uint8_t id) {
    ce_w w = {0};
    ce_cw_u8(&w, id);
    to_peer(p, &w);
    free(w.p);
}

// Vendored enet_peer_disconnect resets queues immediately; disconnect_later lets reliable refusal/kick/ban arrive.
static void refuse_peer(ENetPeer *p, uint8_t id) {
    reply(p, id);
    enet_peer_timeout(p, 4, 500, 1500);
    enet_peer_disconnect_later(p, 0);
}

static int is_loopback(const ENetPeer *p) {
    return p && p->address.host == htonl(INADDR_LOOPBACK);
}

static int is_banned(const eden_host *h, uint32_t net_ip) {
    for (int i = 0; i < h->nban; i++) if (h->bans[i] == net_ip) return 1;
    return 0;
}

static void sync_ban_snap(eden_host *h) {
    pthread_mutex_lock(&h->ban_mu);
    memcpy(h->ban_snap, h->bans, (size_t)h->nban * sizeof h->bans[0]);
    h->nban_snap = h->nban;
    pthread_mutex_unlock(&h->ban_mu);
}

static void add_ban(eden_host *h, uint32_t net_ip) {
    if (net_ip == htonl(INADDR_LOOPBACK) || is_banned(h, net_ip)) return;
    if (h->nban >= EDEN_HOST_MAX_BANS) {
        memmove(&h->bans[0], &h->bans[1], (EDEN_HOST_MAX_BANS - 1) * sizeof h->bans[0]);
        h->nban = EDEN_HOST_MAX_BANS - 1;
    }
    h->bans[h->nban++] = net_ip;
    sync_ban_snap(h);
}

static void remove_ban(eden_host *h, uint32_t net_ip) {
    for (int i = 0; i < h->nban; i++) {
        if (h->bans[i] == net_ip) {
            memmove(&h->bans[i], &h->bans[i + 1], (size_t)(h->nban - i - 1) * sizeof h->bans[0]);
            h->nban--;
            sync_ban_snap(h);
            return;
        }
    }
}

static void room_information(eden_host *h) {
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_ROOM_INFORMATION);
    ce_cw_str(&w, h->room_name);
    ce_cw_str(&w, "");
    ce_cw_u32(&w, (uint32_t)h->slots);
    ce_cw_u16(&w, h->port);
    ce_cw_str(&w, h->host_game);
    ce_cw_str(&w, h->host_nick);
    ce_cw_u32(&w, (uint32_t)h->count);
    for (int i = 0; i < h->count; i++) {
        host_member_t *m = &h->m[i];
        ce_cw_str(&w, m->nick);
        ce_cw_raw(&w, m->ip, 4);
        ce_cw_str(&w, m->game);
        ce_cw_u64(&w, m->game_id);
        ce_cw_str(&w, m->version);
        ce_cw_str(&w, "");
        ce_cw_str(&w, "");
        ce_cw_str(&w, "");
    }
    to_all(h, &w, NULL);
    free(w.p);
}

static void broadcast_status(eden_host *h, uint8_t type, const char *nick) {
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_STATUS_MESSAGE);
    ce_cw_u8(&w, type);
    ce_cw_str(&w, nick);
    ce_cw_str(&w, "");
    to_all(h, &w, NULL);
    free(w.p);
}

static void remove_member(eden_host *h, host_member_t *m, uint8_t status_type) {
    char nick[24];
    snprintf(nick, sizeof nick, "%s", m->nick);
    if (m->peer == h->host_peer) {
        h->host_peer = NULL;
        h->host_game[0] = 0;
    }
    *m = h->m[--h->count];
    broadcast_status(h, status_type, nick);
    room_information(h);
}

static void handle_join(eden_host *h, ENetPeer *p, const uint8_t *d, size_t len) {
    ce_r r = {d, len, 1, 0};
    char nick[64], pass[128], token[128];
    uint8_t ip[4];
    ce_cr_str(&r, nick, sizeof nick);
    ce_cr_raw(&r, ip, 4);
    uint32_t version = ce_cr_u32(&r);
    ce_cr_str(&r, pass, sizeof pass);
    ce_cr_str(&r, token, sizeof token);
    if (r.bad || find_peer(h, p)) return;

    int loop = is_loopback(p);
    // Check bans before ROOM_IS_FULL/WRONG_PASSWORD so banned peers cannot probe passwords.
    if (!loop && is_banned(h, p->address.host)) { refuse_peer(p, CE_ID_HOST_BANNED); return; }

    // Reserve one slot for the host's loopback client until it joins.
    int limit = (!h->host_peer && !loop) ? h->slots - 1 : h->slots;
    if (h->count >= limit) { refuse_peer(p, CE_ID_ROOM_IS_FULL); return; }

    if (strcmp(pass, h->pass)) { refuse_peer(p, CE_ID_WRONG_PASSWORD); return; }

    int taken = 0;
    for (int i = 0; i < h->count; i++) taken |= !strcmp(h->m[i].nick, nick);
    if (!ce_valid_nick(nick) || taken) { refuse_peer(p, CE_ID_NAME_COLLISION); return; }

    static const uint8_t none[4] = {255, 255, 255, 255};
    if (memcmp(ip, none, 4)) {
        uint32_t net_ip;
        memcpy(&net_ip, ip, 4);
        if (!ce_valid_unicast_ipv4(net_ip) || find_ip(h, ip)) { refuse_peer(p, CE_ID_IP_COLLISION); return; }
    } else {
        int found = 0;
        for (int i = 1; i < 255 && !found; i++) {
            for (int j = 1; j < 255 && !found; j++) {
                uint8_t a[4] = {192, 168, (uint8_t)i, (uint8_t)j};
                if (!find_ip(h, a)) { memcpy(ip, a, 4); found = 1; }
            }
        }
        if (!found) { refuse_peer(p, CE_ID_ROOM_IS_FULL); return; }
    }

    if (version != CE_ROOM_VERSION) { refuse_peer(p, CE_ID_VERSION_MISMATCH); return; }

    host_member_t *m = &h->m[h->count++];
    memset(m, 0, sizeof *m);
    m->peer = p;
    snprintf(m->nick, sizeof m->nick, "%.20s", nick);
    memcpy(m->ip, ip, 4);
    if (!h->host_peer && loop) {
        h->host_peer = p;
        snprintf(h->host_nick, sizeof h->host_nick, "%s", m->nick);
    }

    broadcast_status(h, CE_STATUS_MEMBER_JOIN, m->nick);
    room_information(h);
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_JOIN_SUCCESS);
    ce_cw_raw(&w, ip, 4);
    to_peer(p, &w);
    free(w.p);
}

static void handle_relay(eden_host *h, ENetPeer *from, const uint8_t *d, size_t len) {
    ce_r r = {d, len, 1, 0};
    uint8_t dest[4], tmp[4];
    if (d[0] == CE_ID_PROXY_PACKET) {
        ce_cr_raw(&r, tmp, 1); ce_cr_raw(&r, tmp, 4); ce_cr_u16(&r);
        ce_cr_raw(&r, tmp, 1); ce_cr_raw(&r, dest, 4); ce_cr_u16(&r);
        ce_cr_raw(&r, tmp, 1);
    } else {
        ce_cr_raw(&r, tmp, 1); ce_cr_raw(&r, tmp, 4); ce_cr_raw(&r, dest, 4);
    }
    int bcast = ce_cr_u8(&r) != 0;
    if (r.bad || !find_peer(h, from)) return;
    ce_w w = {(uint8_t *)d, len, len, 0};
    if (bcast) {
        to_all(h, &w, from);
    } else {
        host_member_t *m = find_ip(h, dest);
        if (m) to_peer(m->peer, &w);
    }
}

static void handle_packet(eden_host *h, ENetPeer *p, const uint8_t *d, size_t len) {
    if (!len) return;
    switch (d[0]) {
    case CE_ID_JOIN_REQUEST:
        handle_join(h, p, d, len);
        break;
    case CE_ID_SET_GAME_INFO: {
        host_member_t *m = find_peer(h, p);
        if (!m) break;
        ce_r r = {d, len, 1, 0};
        char gname[128], gver[32];
        ce_cr_str(&r, gname, sizeof gname);
        uint64_t gid = ce_cr_u64(&r);
        ce_cr_str(&r, gver, sizeof gver);
        if (r.bad) break;
        snprintf(m->game, sizeof m->game, "%s", gname);
        m->game_id = gid;
        snprintf(m->version, sizeof m->version, "%s", gver);
        if (p == h->host_peer) snprintf(h->host_game, sizeof h->host_game, "%s", m->game);
        room_information(h);
        break;
    }
    case CE_ID_PROXY_PACKET:
    case CE_ID_LDN_PACKET:
        handle_relay(h, p, d, len);
        break;
    case CE_ID_CHAT_MESSAGE: {
        host_member_t *m = find_peer(h, p);
        if (!m) break;
        ce_r r = {d, len, 1, 0};
        char text[501];
        ce_cr_str(&r, text, sizeof text);
        if (r.bad || !text[0]) break;
        ce_w w = {0};
        ce_cw_u8(&w, CE_ID_CHAT_MESSAGE);
        ce_cw_str(&w, m->nick);
        ce_cw_str(&w, "");   // match room_information username so Eden PC accepts the message
        ce_cw_str(&w, text);
        to_all(h, &w, p);
        free(w.p);
        break;
    }
    default:
        break;
    }
}

static int enqueue_cmd(eden_host *h, int kind, const char *text, uint32_t ip) {
    if (!h) return -1;
    host_cmd_t *c = calloc(1, sizeof *c);
    if (!c) return -1;
    c->kind = kind;
    c->ip = ip;
    if (text) snprintf(c->text, sizeof c->text, "%s", text);
    pthread_mutex_lock(&h->cmd_mu);
    if (h->cq_n >= 128) { pthread_mutex_unlock(&h->cmd_mu); free(c); return -1; }
    if (h->cq_tail) h->cq_tail->next = c; else h->cq_head = c;
    h->cq_tail = c;
    h->cq_n++;
    pthread_mutex_unlock(&h->cmd_mu);
    return 0;
}

static host_cmd_t *take_cmds(eden_host *h) {
    pthread_mutex_lock(&h->cmd_mu);
    host_cmd_t *c = h->cq_head;
    h->cq_head = h->cq_tail = NULL;
    h->cq_n = 0;
    pthread_mutex_unlock(&h->cmd_mu);
    return c;
}

static void free_cmds(host_cmd_t *c) {
    while (c) { host_cmd_t *nx = c->next; free(c); c = nx; }
}

static void process_cmds(eden_host *h) {
    host_cmd_t *list = take_cmds(h);
    for (host_cmd_t *c = list; c; c = c->next) {
        switch (c->kind) {
        case HOST_CMD_KICK: {
            host_member_t *m = find_nick(h, c->text);
            if (!m || is_loopback(m->peer)) break;
            ENetPeer *p = m->peer;
            refuse_peer(p, CE_ID_HOST_KICKED);
            remove_member(h, m, CE_STATUS_MEMBER_KICKED);
            break;
        }
        case HOST_CMD_BAN: {
            host_member_t *m = find_nick(h, c->text);
            if (!m || is_loopback(m->peer)) break;
            ENetPeer *p = m->peer;
            uint32_t net_ip = p->address.host;
            add_ban(h, net_ip);
            refuse_peer(p, CE_ID_HOST_BANNED);
            remove_member(h, m, CE_STATUS_MEMBER_BANNED);
            break;
        }
        case HOST_CMD_UNBAN:
            remove_ban(h, c->ip);
            break;
        case HOST_CMD_CLEAR_BANS:
            h->nban = 0;
            sync_ban_snap(h);
            break;
        default:
            break;
        }
    }
    free_cmds(list);
}

static void *host_main(void *arg) {
    eden_host *h = arg;
    ENetEvent ev;
    while (!atomic_load(&h->stop)) {
        process_cmds(h);
        int got = enet_host_service(h->host, &ev, HOST_POLL_MS);
        while (got > 0) {
            if (ev.type == ENET_EVENT_TYPE_RECEIVE) {
                handle_packet(h, ev.peer, ev.packet->data, ev.packet->dataLength);
                enet_packet_destroy(ev.packet);
            } else if (ev.type == ENET_EVENT_TYPE_DISCONNECT) {
                host_member_t *m = find_peer(h, ev.peer);
                if (m) remove_member(h, m, CE_STATUS_MEMBER_LEAVE);
            }
            got = enet_host_check_events(h->host, &ev);
        }
        enet_host_flush(h->host);
    }

    // Notify remote peers only so the host's own loopback client does not flash a closed-room error.
    for (int i = 0; i < h->count; i++) {
        if (!is_loopback(h->m[i].peer)) reply(h->m[i].peer, CE_ID_CLOSE_ROOM);
    }
    enet_host_flush(h->host);
    return NULL;
}

eden_host *eden_host_create(const char *room_name, uint16_t port, int slots, const char *pass,
                            char *err_out, size_t err_cap) {
    char rname[65];
    clean_single_line(rname, sizeof rname, room_name);
    if (!rname[0]) {
        set_err(err_out, err_cap, "Enter a room name (1 to 64 characters).");
        return NULL;
    }
    if (slots < EDEN_HOST_MIN_SLOTS || slots > EDEN_HOST_MAX_SLOTS) {
        set_err(err_out, err_cap, "Max players must be between 2 and 16.");
        return NULL;
    }
    char pbuf[64] = {0};
    if (pass) {
        if (strchr(pass, '\r') || strchr(pass, '\n')) {
            set_err(err_out, err_cap, "Password must be a single line.");
            return NULL;
        }
        if (strlen(pass) >= sizeof pbuf) {
            set_err(err_out, err_cap, "Password is too long (max 63 bytes).");
            return NULL;
        }
        snprintf(pbuf, sizeof pbuf, "%s", pass);
    }

    pthread_once(&g_host_enet_once, host_enet_once);
    if (!g_host_enet_ok) {
        set_err(err_out, err_cap, "ENet could not initialize.");
        return NULL;
    }

    eden_host *h = calloc(1, sizeof *h);
    if (!h) {
        set_err(err_out, err_cap, "Out of memory.");
        return NULL;
    }
    snprintf(h->room_name, sizeof h->room_name, "%s", rname);
    snprintf(h->pass, sizeof h->pass, "%s", pbuf);
    h->slots = slots;

    ENetAddress addr;
    memset(&addr, 0, sizeof addr);
    addr.host = ENET_HOST_ANY;
    addr.port = port;
    h->host = enet_host_create(&addr, (size_t)slots + HOST_EXTRA_PEERS, 1, 0, 0);
    if (!h->host) {
        char msg[96];
        snprintf(msg, sizeof msg, port ? "Could not bind UDP port %u (already in use or restricted)." : "Could not bind UDP port.", (unsigned)port);
        set_err(err_out, err_cap, msg);
        free(h);
        return NULL;
    }

    ENetAddress bound;
    memset(&bound, 0, sizeof bound);
    if (port == 0 && enet_socket_get_address(h->host->socket, &bound) == 0) h->port = bound.port;
    else h->port = port;

    pthread_mutex_init(&h->ban_mu, NULL);
    pthread_mutex_init(&h->cmd_mu, NULL);
    atomic_store(&h->stop, 0);
    if (pthread_create(&h->thread, NULL, host_main, h) != 0) {
        set_err(err_out, err_cap, "Could not start room server thread.");
        pthread_mutex_destroy(&h->cmd_mu);
        pthread_mutex_destroy(&h->ban_mu);
        enet_host_destroy(h->host);
        free(h);
        return NULL;
    }
    return h;
}

uint16_t eden_host_port(const eden_host *h) {
    return h ? h->port : 0;
}

void eden_host_destroy(eden_host *h) {
    if (!h) return;
    atomic_store(&h->stop, 1);
    pthread_join(h->thread, NULL);
    free_cmds(take_cmds(h));
    pthread_mutex_destroy(&h->cmd_mu);
    pthread_mutex_destroy(&h->ban_mu);
    enet_host_destroy(h->host);
    free(h);
}

int eden_host_kick(eden_host *h, const char *nick) {
    if (!h || !nick || !*nick) return -1;
    return enqueue_cmd(h, HOST_CMD_KICK, nick, 0);
}

int eden_host_ban(eden_host *h, const char *nick) {
    if (!h || !nick || !*nick) return -1;
    return enqueue_cmd(h, HOST_CMD_BAN, nick, 0);
}

int eden_host_unban(eden_host *h, const char *ipv4_str) {
    if (!h || !ipv4_str || !*ipv4_str) return -1;
    struct in_addr in;
    if (inet_pton(AF_INET, ipv4_str, &in) != 1) return -1;
    return enqueue_cmd(h, HOST_CMD_UNBAN, NULL, in.s_addr);
}

void eden_host_clear_bans(eden_host *h) {
    if (!h) return;
    enqueue_cmd(h, HOST_CMD_CLEAR_BANS, NULL, 0);
}

int eden_host_ban_list(const eden_host *h, char (*out)[16], int max) {
    if (!h || !out || max <= 0) return 0;
    eden_host *mh = (eden_host *)h;
    pthread_mutex_lock(&mh->ban_mu);
    int n = mh->nban_snap < max ? mh->nban_snap : max;
    for (int i = 0; i < n; i++) {
        struct in_addr in;
        in.s_addr = mh->ban_snap[i];
        if (!inet_ntop(AF_INET, &in, out[i], sizeof out[i])) out[i][0] = 0;
    }
    pthread_mutex_unlock(&mh->ban_mu);
    return n;
}
