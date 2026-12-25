// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (src/network/room.cpp: the room this ports)
// Test-only Eden room server (compiled only with -DCOOP_EDEN_TEST_SERVER for t_coop_eden loopback tests; not linked into libnxhost.so in v1).
#include "../coop_eden.h"
#include <enet/enet.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef struct { ENetPeer *peer; char nick[24]; uint8_t ip[4]; char game[128]; uint64_t game_id; char version[32]; uint8_t self_warned; } member_t;
enum { CE_SRV_MAX = 16 };
typedef struct { coop_eden_node *n; ENetHost *host; uint16_t port; member_t m[CE_SRV_MAX]; int count; } srv_t;

static void to_peer(ENetPeer *p, const ce_w *w) { if (!w->bad) enet_peer_send(p, 0, enet_packet_create(w->p, w->n, ENET_PACKET_FLAG_RELIABLE)); }
static void to_all(srv_t *s, const ce_w *w, ENetPeer *except) {
    for (int i = 0; i < s->count; i++) if (s->m[i].peer != except) to_peer(s->m[i].peer, w);
}
static member_t *find_peer(srv_t *s, ENetPeer *p) { for (int i = 0; i < s->count; i++) if (s->m[i].peer == p) return &s->m[i]; return NULL; }
static member_t *find_ip(srv_t *s, const uint8_t ip[4]) { for (int i = 0; i < s->count; i++) if (!memcmp(s->m[i].ip, ip, 4)) return &s->m[i]; return NULL; }

static void room_information(srv_t *s) {
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_ROOM_INFORMATION); ce_cw_str(&w, s->n->room_name); ce_cw_str(&w, ""); ce_cw_u32(&w, (uint32_t)s->n->slots); ce_cw_u16(&w, s->port);
    ce_cw_str(&w, s->n->game_name); ce_cw_str(&w, s->n->nick); ce_cw_u32(&w, (uint32_t)s->count);
    for (int i = 0; i < s->count; i++) {
        member_t *m = &s->m[i];
        ce_cw_str(&w, m->nick); ce_cw_raw(&w, m->ip, 4); ce_cw_str(&w, m->game); ce_cw_u64(&w, m->game_id); ce_cw_str(&w, m->version);
        ce_cw_str(&w, ""); ce_cw_str(&w, ""); ce_cw_str(&w, "");
    }
    to_all(s, &w, NULL);
    free(w.p);
}
static void status(srv_t *s, uint8_t type, const char *nick) {
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_STATUS_MESSAGE); ce_cw_u8(&w, type); ce_cw_str(&w, nick); ce_cw_str(&w, "");
    to_all(s, &w, NULL);
    free(w.p);
}
static void reply(ENetPeer *p, uint8_t id) { ce_w w = {0}; ce_cw_u8(&w, id); to_peer(p, &w); free(w.p); }

static int valid_nick(const char *s) {
    size_t k = strlen(s);
    if (k < 4 || k > 20) return 0;
    for (; *s; s++) if (!((*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z') || (*s >= '0' && *s <= '9') || *s == ' ' || *s == '.' || *s == '_' || *s == '-')) return 0;
    return 1;
}

static void join(srv_t *s, ENetPeer *p, const uint8_t *d, size_t len) {
    ce_r r = {d, len, 1, 0};
    char nick[64], pass[128], token[128]; uint8_t ip[4];
    ce_cr_str(&r, nick, sizeof nick); ce_cr_raw(&r, ip, 4); uint32_t version = ce_cr_u32(&r); ce_cr_str(&r, pass, sizeof pass); ce_cr_str(&r, token, sizeof token);
    if (r.bad) return;
    if (find_peer(s, p)) return;
    if (s->count >= s->n->slots) { reply(p, CE_ID_ROOM_IS_FULL); return; }
    if (strcmp(pass, s->n->pass)) { reply(p, CE_ID_WRONG_PASSWORD); return; }
    int taken = 0; for (int i = 0; i < s->count; i++) taken |= !strcmp(s->m[i].nick, nick);
    if (!valid_nick(nick) || taken) { reply(p, CE_ID_NAME_COLLISION); return; }
    static const uint8_t none[4] = {255, 255, 255, 255};
    if (memcmp(ip, none, 4)) { if (find_ip(s, ip)) { reply(p, CE_ID_IP_COLLISION); return; } }
    else {
        int found = 0;
        for (int i = 1; i < 255 && !found; i++) for (int j = 1; j < 255 && !found; j++) {
            uint8_t a[4] = {192, 168, (uint8_t)i, (uint8_t)j};
            if (!find_ip(s, a)) { memcpy(ip, a, 4); found = 1; }
        }
    }
    if (version != CE_ROOM_VERSION) { reply(p, CE_ID_VERSION_MISMATCH); return; }
    member_t *m = &s->m[s->count++];
    memset(m, 0, sizeof *m); m->peer = p; snprintf(m->nick, sizeof m->nick, "%.20s", nick); memcpy(m->ip, ip, 4);
    status(s, CE_STATUS_MEMBER_JOIN, m->nick);
    room_information(s);
    ce_w w = {0}; ce_cw_u8(&w, CE_ID_JOIN_SUCCESS); ce_cw_raw(&w, ip, 4); to_peer(p, &w); free(w.p);
    ce_log(s->n, "room server: %s joined as %u.%u.%u.%u (%d of %d)", m->nick, ip[0], ip[1], ip[2], ip[3], s->count, s->n->slots);
}

static void leave(srv_t *s, ENetPeer *p) {
    member_t *m = find_peer(s, p);
    if (!m) return;
    char nick[24]; snprintf(nick, sizeof nick, "%s", m->nick);
    *m = s->m[--s->count];
    ce_log(s->n, "room server: %s left (%d of %d)", nick, s->count, s->n->slots);
    status(s, CE_STATUS_MEMBER_LEAVE, nick);
    room_information(s);
}

static void relay(srv_t *s, ENetPeer *from, const uint8_t *d, size_t len) {
    ce_r r = {d, len, 1, 0}; uint8_t dest[4], tmp[4];
    if (d[0] == CE_ID_PROXY_PACKET) { ce_cr_u8(&r); ce_cr_raw(&r, tmp, 4); ce_cr_u16(&r); ce_cr_u8(&r); ce_cr_raw(&r, dest, 4); ce_cr_u16(&r); ce_cr_u8(&r); }
    else { ce_cr_u8(&r); ce_cr_raw(&r, tmp, 4); ce_cr_raw(&r, dest, 4); }
    int bcast = ce_cr_u8(&r) != 0;
    if (r.bad || !find_peer(s, from)) return;
    ce_w w = {(uint8_t *)d, len, len, 0};
    if (bcast) to_all(s, &w, from);
    else {
        member_t *m = find_ip(s, dest);
        if (m && m->peer == from && d[0] == CE_ID_PROXY_PACKET && !m->self_warned) {
            m->self_warned = 1;
            ce_log(s->n, "[RED] room server: %s sends game data to its own address %u.%u.%u.%u", m->nick, dest[0], dest[1], dest[2], dest[3]);
        }
        if (m) to_peer(m->peer, &w);
    }
}

static void handle(srv_t *s, ENetPeer *p, const uint8_t *d, size_t len) {
    if (!len) return;
    switch (d[0]) {
    case CE_ID_JOIN_REQUEST: join(s, p, d, len); break;
    case CE_ID_SET_GAME_INFO: {
        member_t *m = find_peer(s, p); ce_r r = {d, len, 1, 0};
        if (!m) break;
        ce_cr_str(&r, m->game, sizeof m->game); m->game_id = ce_cr_u64(&r); ce_cr_str(&r, m->version, sizeof m->version);
        room_information(s);
        break;
    }
    case CE_ID_PROXY_PACKET: case CE_ID_LDN_PACKET: relay(s, p, d, len); break;
    case CE_ID_CHAT_MESSAGE: {
        member_t *m = find_peer(s, p); ce_r r = {d, len, 1, 0}; char text[501];
        if (!m) break;
        ce_cr_str(&r, text, sizeof text);
        ce_w w = {0}; ce_cw_u8(&w, CE_ID_CHAT_MESSAGE); ce_cw_str(&w, m->nick); ce_cw_str(&w, m->nick); ce_cw_str(&w, text);
        to_all(s, &w, p); free(w.p);
        break;
    }
    }
}

void *ce_srv_create(coop_eden_node *n, uint16_t port) {
    srv_t *s = calloc(1, sizeof *s);
    if (!s) return NULL;
    ENetAddress a; memset(&a, 0, sizeof a); a.host = ENET_HOST_ANY; a.port = port;
    s->host = enet_host_create(&a, CE_SRV_MAX, 1, 0, 0);
    if (!s->host) { free(s); return NULL; }
    s->n = n; s->port = port;
    return s;
}
void ce_srv_service(void *v) {
    srv_t *s = v; ENetEvent ev;
    while (enet_host_service(s->host, &ev, 0) > 0) {
        if (ev.type == ENET_EVENT_TYPE_RECEIVE) { handle(s, ev.peer, ev.packet->data, ev.packet->dataLength); enet_packet_destroy(ev.packet); }
        else if (ev.type == ENET_EVENT_TYPE_DISCONNECT) leave(s, ev.peer);
    }
    enet_host_flush(s->host);
}
void ce_srv_destroy(void *v) {
    srv_t *s = v;
    for (int i = 0; i < s->count; i++) reply(s->m[i].peer, CE_ID_CLOSE_ROOM);
    enet_host_flush(s->host);
    enet_host_destroy(s->host);
    free(s);
}
