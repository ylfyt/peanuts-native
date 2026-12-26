// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// Persistent Eden Room lobby client + local AF_UNIX bridge (Phase 5).
#pragma once
#include "coop_eden.h"
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    EDEN_LOBBY_OFF = 0,
    EDEN_LOBBY_CONNECTING = 1,
    EDEN_LOBBY_CONNECTED = 2,
    EDEN_LOBBY_RECONNECTING = 3,
    EDEN_LOBBY_FAILED = 4
};

#define EDEN_LOBBY_CHAT_MAX 200

typedef struct {
    char nick[24];
    uint8_t fake_ip[4];
    char game_name[128];
    uint64_t game_id;
    char game_version[32];
} eden_lobby_member;

typedef struct {
    uint64_t id;
    int is_system;
    int64_t ts_sec;
    char sender[24];
    char text[512];
} eden_lobby_chat;

typedef struct {
    int state;
    char error[192];
    char room_name[128];
    char host_addr[256];
    uint16_t port;
    char nick[24];
    uint8_t fake_ip[4];
    uint32_t slots;
    int rtt_ms; // -1 when unavailable
    int nmembers;
    eden_lobby_member members[CE_ROOM_MAX];
    int nchat;
    eden_lobby_chat chat[EDEN_LOBBY_CHAT_MAX];
    uint64_t version;
} eden_lobby_snapshot_t;

typedef struct eden_lobby eden_lobby;
typedef void (*eden_lobby_cb)(void *user, uint64_t version);

eden_lobby *eden_lobby_create(eden_lobby_cb cb, void *user);
void eden_lobby_destroy(eden_lobby *l);

int eden_lobby_connect(eden_lobby *l, const char *host, uint16_t port, const char *nick, const char *pass, const char *ipc_name);
void eden_lobby_disconnect(eden_lobby *l);
void eden_lobby_set_game(eden_lobby *l, const char *game_name, uint64_t title_id, const char *game_version);
int eden_lobby_send_chat(eden_lobby *l, const char *text);
void eden_lobby_snapshot(eden_lobby *l, eden_lobby_snapshot_t *out);

void eden_lobby_ping_set_gen(uint64_t gen);
int eden_lobby_ping(const char *host, uint16_t port, int timeout_ms, uint64_t gen);

#ifdef __cplusplus
}
#endif
