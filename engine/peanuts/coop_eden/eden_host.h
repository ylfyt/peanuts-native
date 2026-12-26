// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// Standalone Eden-compatible room server (linked into libnxeden.so only, never libnxhost.so).
#pragma once
#include "coop_eden.h"
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    EDEN_HOST_MIN_SLOTS = 2,
    EDEN_HOST_MAX_SLOTS = 16,
    EDEN_HOST_DEFAULT_SLOTS = 8,
    EDEN_HOST_MAX_BANS = 64
};

typedef struct eden_host eden_host;

/**
 * Start a private Eden room server bound to UDP 0.0.0.0:<port> (port 0 binds an ephemeral port for tests).
 * Returns NULL on validation/bind error and writes a user-facing message into err_out.
 */
eden_host *eden_host_create(const char *room_name, uint16_t port, int slots, const char *pass,
                            char *err_out, size_t err_cap);
uint16_t eden_host_port(const eden_host *h);
void eden_host_destroy(eden_host *h);

/** Moderation commands are queued onto the server pthread (ENet is single-threaded). Return 0 if queued. */
int eden_host_kick(eden_host *h, const char *nick);
int eden_host_ban(eden_host *h, const char *nick);
int eden_host_unban(eden_host *h, const char *ipv4_str);
void eden_host_clear_bans(eden_host *h);
int eden_host_ban_list(const eden_host *h, char (*out)[16], int max);

#ifdef __cplusplus
}
#endif
