// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// Native test for eden_host: bind, host-slot reservation, malformed packets, kick, ban/unban by transport IP,
// self-kick/ban guard, extra peer refusal delivery, and CE_ID_CLOSE_ROOM skipping loopback.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "../eden_host.h"
#include <enet/enet.h>
#include <arpa/inet.h>
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static uint64_t mnow(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000 + (uint64_t)t.tv_nsec / 1000000;
}

static void msleep(int ms) {
    struct timespec t = {ms / 1000, (long)(ms % 1000) * 1000000L};
    nanosleep(&t, NULL);
}

typedef struct {
    ENetHost *cli;
    ENetPeer *peer;
    int got_id[32];
    int got_status[8];
    int got_chat;
    char last_chat[64];
    char last_chat_uname[32];
    char last_game[64];
    int disconnected;
    uint8_t assigned_ip[4];
} test_cli;

static test_cli cli_open(const char *bind_ip) {
    test_cli c;
    memset(&c, 0, sizeof c);
    ENetAddress a;
    memset(&a, 0, sizeof a);
    if (bind_ip) {
        assert(inet_pton(AF_INET, bind_ip, &a.host) == 1);
        a.port = 0;
        c.cli = enet_host_create(&a, 1, 1, 0, 0);
    } else {
        c.cli = enet_host_create(NULL, 1, 1, 0, 0);
    }
    assert(c.cli != NULL);
    return c;
}

static void cli_close(test_cli *c) {
    if (c->peer) enet_peer_reset(c->peer);
    if (c->cli) enet_host_destroy(c->cli);
    memset(c, 0, sizeof *c);
}

static void cli_connect(test_cli *c, uint16_t port) {
    if (c->peer) { enet_peer_reset(c->peer); c->peer = NULL; }
    memset(c->got_id, 0, sizeof c->got_id);
    memset(c->got_status, 0, sizeof c->got_status);
    c->disconnected = 0;
    ENetAddress a;
    memset(&a, 0, sizeof a);
    a.host = htonl(INADDR_LOOPBACK);
    a.port = port;
    c->peer = enet_host_connect(c->cli, &a, 1, 0);
    assert(c->peer != NULL);
}

static void cli_send(test_cli *c, const ce_w *w) {
    assert(!w->bad && c->peer);
    enet_peer_send(c->peer, 0, enet_packet_create(w->p, w->n, ENET_PACKET_FLAG_RELIABLE));
    enet_host_flush(c->cli);
}

static void cli_send_join(test_cli *c, const char *nick, const char *pass, const uint8_t ip[4]) {
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_JOIN_REQUEST);
    ce_cw_str(&w, nick);
    ce_cw_raw(&w, ip, 4);
    ce_cw_u32(&w, CE_ROOM_VERSION);
    ce_cw_str(&w, pass);
    ce_cw_str(&w, "");
    cli_send(c, &w);
    free(w.p);
}

static void cli_pump(test_cli *c, int ms) {
    uint64_t end = mnow() + (uint64_t)ms;
    ENetEvent ev;
    do {
        while (enet_host_service(c->cli, &ev, 5) > 0) {
            if (ev.type == ENET_EVENT_TYPE_RECEIVE) {
                const uint8_t *d = ev.packet->data;
                size_t len = ev.packet->dataLength;
                if (len && d[0] < 32) c->got_id[d[0]]++;
                if (len && d[0] == CE_ID_JOIN_SUCCESS) {
                    ce_r r = {d, len, 1, 0};
                    ce_cr_raw(&r, c->assigned_ip, 4);
                } else if (len && d[0] == CE_ID_STATUS_MESSAGE) {
                    ce_r r = {d, len, 1, 0};
                    uint8_t t = ce_cr_u8(&r);
                    if (!r.bad && t < 8) c->got_status[t]++;
                } else if (len && d[0] == CE_ID_CHAT_MESSAGE) {
                    ce_r r = {d, len, 1, 0};
                    char s[32];
                    ce_cr_str(&r, s, sizeof s);
                    ce_cr_str(&r, c->last_chat_uname, sizeof c->last_chat_uname);
                    ce_cr_str(&r, c->last_chat, sizeof c->last_chat);
                    if (!r.bad) c->got_chat++;
                } else if (len && d[0] == CE_ID_ROOM_INFORMATION) {
                    ce_r r = {d, len, 1, 0};
                    char tmp[128];
                    ce_cr_str(&r, tmp, sizeof tmp);
                    ce_cr_str(&r, tmp, sizeof tmp);
                    ce_cr_u32(&r); ce_cr_u16(&r);
                    ce_cr_str(&r, c->last_game, sizeof c->last_game);
                }
                enet_packet_destroy(ev.packet);
            } else if (ev.type == ENET_EVENT_TYPE_DISCONNECT) {
                c->disconnected = 1;
                c->peer = NULL;
            }
        }
    } while (mnow() < end);
}

static void pump_all(test_cli *arr, int n, int ms) {
    uint64_t end = mnow() + (uint64_t)ms;
    do {
        for (int i = 0; i < n; i++) cli_pump(&arr[i], 5);
    } while (mnow() < end);
}

static int wait_connected(test_cli *c, int ms) {
    uint64_t end = mnow() + (uint64_t)ms;
    ENetEvent ev;
    while (mnow() < end) {
        while (enet_host_service(c->cli, &ev, 5) > 0) {
            if (ev.type == ENET_EVENT_TYPE_CONNECT) return 1;
            if (ev.type == ENET_EVENT_TYPE_DISCONNECT) return 0;
            if (ev.type == ENET_EVENT_TYPE_RECEIVE) enet_packet_destroy(ev.packet);
        }
    }
    return 0;
}

static int wait_id(test_cli *c, uint8_t id, int ms) {
    uint64_t end = mnow() + (uint64_t)ms;
    while (mnow() < end) {
        cli_pump(c, 10);
        if (c->got_id[id] > 0) return 1;
    }
    return 0;
}

int main(void) {
    assert(enet_initialize() == 0);
    static const uint8_t auto_ip[4] = {255, 255, 255, 255};
    static const uint8_t bad_ip[4] = {0, 0, 0, 0};

    // 1. Validation errors
    char err[128] = {0};
    assert(eden_host_create("   ", 0, 4, "", err, sizeof err) == NULL && err[0] != 0);
    assert(eden_host_create("Room", 0, 1, "", err, sizeof err) == NULL && err[0] != 0);
    assert(eden_host_create("Room", 0, 17, "", err, sizeof err) == NULL && err[0] != 0);
    assert(eden_host_create("Room", 0, 4, "bad\npass", err, sizeof err) == NULL && err[0] != 0);
    char long_pw[65]; memset(long_pw, 'x', 64); long_pw[64] = 0;
    assert(eden_host_create("Room", 0, 4, long_pw, err, sizeof err) == NULL && err[0] != 0);

    // 2. Bind ephemeral 2-slot room (host + 1 guest) with a tab in the password (preserved verbatim)
    eden_host *h = eden_host_create("Test Host Room", 0, 2, "pw\t123", err, sizeof err);
    assert(h != NULL);
    uint16_t port = eden_host_port(h);
    assert(port > 0);

    // Duplicate port bind fails with user-facing error
    assert(eden_host_create("Dup", port, 4, "", err, sizeof err) == NULL);
    assert(strstr(err, "use") != NULL);

    // 3. Host-slot reservation: guest on 127.0.0.2 can take 1 slot, second guest 127.0.0.3 gets ROOM_IS_FULL
    test_cli clis[3];
    clis[0] = cli_open("127.0.0.1");
    clis[1] = cli_open("127.0.0.2");
    clis[2] = cli_open("127.0.0.3");

    cli_connect(&clis[1], port);
    assert(wait_connected(&clis[1], 2000));
    cli_send_join(&clis[1], "GuestOne", "pw\t123", auto_ip);
    assert(wait_id(&clis[1], CE_ID_JOIN_SUCCESS, 2000));

    cli_connect(&clis[2], port);
    assert(wait_connected(&clis[2], 2000));
    cli_send_join(&clis[2], "GuestTwo", "pw\t123", auto_ip);
    assert(wait_id(&clis[2], CE_ID_ROOM_IS_FULL, 2000));
    pump_all(clis, 3, 150);
    assert(clis[2].disconnected);

    // 4. Loopback host STILL joins its reserved slot!
    cli_connect(&clis[0], port);
    assert(wait_connected(&clis[0], 2000));
    cli_send_join(&clis[0], "RoomHost", "pw\t123", auto_ip);
    assert(wait_id(&clis[0], CE_ID_JOIN_SUCCESS, 2000));

    // Self-kick/ban on loopback must be ignored
    assert(eden_host_kick(h, "RoomHost") == 0);
    assert(eden_host_ban(h, "RoomHost") == 0);
    pump_all(clis, 2, 100);
    assert(!clis[0].disconnected);
    assert(clis[0].got_id[CE_ID_HOST_KICKED] == 0 && clis[0].got_id[CE_ID_HOST_BANNED] == 0);

    // Truncated SET_GAME_INFO and CHAT_MESSAGE must be ignored (no wipe/empty chat)
    ce_w sg = {0};
    ce_cw_u8(&sg, CE_ID_SET_GAME_INFO); ce_cw_str(&sg, "Mario Kart"); ce_cw_u64(&sg, 1); ce_cw_str(&sg, "1.0.0");
    cli_send(&clis[0], &sg);
    free(sg.p);
    pump_all(clis, 2, 60);
    assert(strcmp(clis[1].last_game, "Mario Kart") == 0);

    uint8_t trunc_game[3] = {CE_ID_SET_GAME_INFO, 0, 0};
    ce_w tg = {trunc_game, sizeof trunc_game, sizeof trunc_game, 0};
    cli_send(&clis[0], &tg);
    uint8_t trunc_chat[3] = {CE_ID_CHAT_MESSAGE, 0, 0};
    ce_w tc = {trunc_chat, sizeof trunc_chat, sizeof trunc_chat, 0};
    cli_send(&clis[0], &tc);
    pump_all(clis, 2, 60);
    assert(strcmp(clis[1].last_game, "Mario Kart") == 0);
    assert(clis[1].got_chat == 0);

    // Valid chat relays
    ce_w ch = {0};
    ce_cw_u8(&ch, CE_ID_CHAT_MESSAGE); ce_cw_str(&ch, "hello guest");
    cli_send(&clis[0], &ch);
    free(ch.p);
    pump_all(clis, 2, 100);
    assert(clis[1].got_chat == 1 && strcmp(clis[1].last_chat, "hello guest") == 0);
    assert(strcmp(clis[1].last_chat_uname, "") == 0);

    // 5. Kick GuestOne -> CE_ID_HOST_KICKED + CE_STATUS_MEMBER_KICKED + disconnect
    assert(eden_host_kick(h, "GuestOne") == 0);
    assert(wait_id(&clis[1], CE_ID_HOST_KICKED, 2000));
    pump_all(clis, 2, 150);
    assert(clis[1].disconnected);
    assert(clis[0].got_status[CE_STATUS_MEMBER_KICKED] >= 1);

    // Invalid requested virtual IP rejected with IP_COLLISION
    cli_connect(&clis[1], port);
    assert(wait_connected(&clis[1], 2000));
    cli_send_join(&clis[1], "GuestOne", "pw\t123", bad_ip);
    assert(wait_id(&clis[1], CE_ID_IP_COLLISION, 2000));
    pump_all(clis, 2, 100);

    // Rejoin GuestOne, then ban by real transport IP (127.0.0.2)
    cli_connect(&clis[1], port);
    assert(wait_connected(&clis[1], 2000));
    cli_send_join(&clis[1], "GuestOne", "pw\t123", auto_ip);
    assert(wait_id(&clis[1], CE_ID_JOIN_SUCCESS, 2000));

    assert(eden_host_ban(h, "GuestOne") == 0);
    assert(wait_id(&clis[1], CE_ID_HOST_BANNED, 2000));
    pump_all(clis, 2, 150);
    assert(clis[1].disconnected);
    assert(clis[0].got_status[CE_STATUS_MEMBER_BANNED] >= 1);

    char bans[8][16];
    int nb = eden_host_ban_list(h, bans, 8);
    assert(nb == 1 && strcmp(bans[0], "127.0.0.2") == 0);

    // Rejoin from banned IP with WRONG password & different virtual IP still returns HOST_BANNED first
    uint8_t alt_ip[4] = {192, 168, 99, 99};
    cli_connect(&clis[1], port);
    assert(wait_connected(&clis[1], 2000));
    cli_send_join(&clis[1], "NewNick", "wrongpw", alt_ip);
    assert(wait_id(&clis[1], CE_ID_HOST_BANNED, 2000));
    pump_all(clis, 2, 100);

    // Unban -> rejoin succeeds
    assert(eden_host_unban(h, "127.0.0.2") == 0);
    msleep(30);
    assert(eden_host_ban_list(h, bans, 8) == 0);

    cli_connect(&clis[1], port);
    assert(wait_connected(&clis[1], 2000));
    cli_send_join(&clis[1], "GuestOne", "pw\t123", auto_ip);
    assert(wait_id(&clis[1], CE_ID_JOIN_SUCCESS, 2000));

    // Clear bans API
    assert(eden_host_ban(h, "GuestOne") == 0);
    assert(wait_id(&clis[1], CE_ID_HOST_BANNED, 2000));
    pump_all(clis, 2, 100);
    assert(eden_host_ban_list(h, bans, 8) == 1);
    eden_host_clear_bans(h);
    msleep(30);
    assert(eden_host_ban_list(h, bans, 8) == 0);
    cli_connect(&clis[1], port);
    assert(wait_connected(&clis[1], 2000));
    cli_send_join(&clis[1], "GuestOne", "pw\t123", auto_ip);
    assert(wait_id(&clis[1], CE_ID_JOIN_SUCCESS, 2000));

    // 6. Destroy sends CE_ID_CLOSE_ROOM to remote guest (127.0.0.2) and skips loopback host (127.0.0.1)
    eden_host_destroy(h);
    pump_all(clis, 2, 120);
    assert(clis[1].got_id[CE_ID_CLOSE_ROOM] >= 1);
    assert(clis[0].got_id[CE_ID_CLOSE_ROOM] == 0);

    for (int i = 0; i < 3; i++) cli_close(&clis[i]);
    enet_deinitialize();
    printf("OK: t_eden_host all assertions passed (port=%u)\n", (unsigned)port);
    return 0;
}
