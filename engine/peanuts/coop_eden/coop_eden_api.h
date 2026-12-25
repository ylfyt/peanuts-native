// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// Public interface of the side-by-side Eden room co-op client (engine/peanuts/coop_eden, wired by engine/host/hle_coop.c when DM_EDEN_ROOM is set).
// Symbols are prefixed coop_eden_* / COOP_EDEN_* so this module links alongside engine/peanuts/coop without symbol collisions.
// Results of coop_eden_ldn_* are Horizon Result values (0 = success); coop_eden_vnet_* return >= 0 or -errno with Linux error numbers (EAGAIN 11, ENETDOWN 100).
#pragma once
#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct coop_eden_node coop_eden_node;
typedef struct { int32_t fd; int16_t events, revents; } coop_eden_pollfd;

#define COOP_EDEN_FD_BASE 0x100
#define COOP_EDEN_FD_MAX 64
#define COOP_EDEN_EAGAIN 11
#define COOP_EDEN_LDN_DEVICE_DISABLED 0x2CCBu

typedef struct coop_eden_hooks {
    void *user;
    void (*log)(void *u, const char *line);
    void (*sleep_ns)(void *u, int64_t ns);
    void (*on_state)(void *u, int state);
    const char *(*build)(void *u);
    uint64_t (*mods)(void *u, char *what, size_t n);
    void (*game)(void *u, char *name, size_t n, uint64_t *title_id, char *version, size_t vn);
} coop_eden_hooks;

// DM_EDEN_ROOM = [join:]<IPv4|domain>[:port] (port 24872 default; in COOP_EDEN_TEST_SERVER builds also host[:port]); DM_EDEN_NICK, DM_EDEN_PASS.
// Accepts any unicast IPv4 (LAN, Tailscale 100.*, VPN, public IP) and DNS domain names. NULL when DM_EDEN_ROOM is unset, empty, "off", "0", or invalid.
coop_eden_node *coop_eden_env_node(const coop_eden_hooks *h);
void coop_eden_destroy(coop_eden_node *n);

uint32_t coop_eden_ldn_initialize(coop_eden_node *n);
void coop_eden_ldn_finalize(coop_eden_node *n);
int coop_eden_ldn_state(coop_eden_node *n);
uint32_t coop_eden_ldn_open_ap(coop_eden_node *n);
uint32_t coop_eden_ldn_close_ap(coop_eden_node *n);
uint32_t coop_eden_ldn_create_network(coop_eden_node *n, const void *network_config, const void *security_config, const void *user_config);
uint32_t coop_eden_ldn_create_network_private(coop_eden_node *n, const void *network_config, const void *security_config, const void *security_parameter,
                                              const void *user_config, int address_count, const void *addresses);
uint32_t coop_eden_ldn_destroy_network(coop_eden_node *n);
uint32_t coop_eden_ldn_set_advertise(coop_eden_node *n, const void *data, uint64_t size);
uint32_t coop_eden_ldn_open_station(coop_eden_node *n);
uint32_t coop_eden_ldn_close_station(coop_eden_node *n);
uint32_t coop_eden_ldn_scan(coop_eden_node *n, void *out, int *count, int max, const void *filter, int channel);
uint32_t coop_eden_ldn_connect(coop_eden_node *n, const void *network_info, const void *security_config, const void *user_config, int version, int option);
uint32_t coop_eden_ldn_connect_private(coop_eden_node *n, const void *network_config, const void *security_config, const void *security_parameter,
                                       const void *user_config, int version, int option);
uint32_t coop_eden_ldn_disconnect(coop_eden_node *n);
uint32_t coop_eden_ldn_network_info(coop_eden_node *n, void *out);
uint32_t coop_eden_ldn_ipv4(coop_eden_node *n, uint32_t *address, uint32_t *mask);
uint32_t coop_eden_ldn_network_config(coop_eden_node *n, void *out);
uint32_t coop_eden_ldn_security_parameter(coop_eden_node *n, void *out);
int coop_eden_ldn_disconnect_reason(coop_eden_node *n);
uint32_t coop_eden_ldn_set_accept_policy(coop_eden_node *n, int policy);
uint32_t coop_eden_ldn_add_accept_filter(coop_eden_node *n, const uint8_t mac[6]);
uint32_t coop_eden_ldn_reject(coop_eden_node *n, uint32_t address);

int coop_eden_vnet_is(coop_eden_node *n, int fd);
int64_t coop_eden_vnet_socket(coop_eden_node *n, int domain, int type, int protocol);
int64_t coop_eden_vnet_bind(coop_eden_node *n, int fd, const void *addr, unsigned len);
int64_t coop_eden_vnet_connect(coop_eden_node *n, int fd, const void *addr, unsigned len);
int64_t coop_eden_vnet_close(coop_eden_node *n, int fd);
int64_t coop_eden_vnet_setsockopt(coop_eden_node *n, int fd, int level, int option, const void *value, unsigned len);
int64_t coop_eden_vnet_getsockopt(coop_eden_node *n, int fd, int level, int option, void *value, unsigned *len);
int64_t coop_eden_vnet_getsockname(coop_eden_node *n, int fd, void *addr, unsigned *len);
int64_t coop_eden_vnet_getpeername(coop_eden_node *n, int fd, void *addr, unsigned *len);
int64_t coop_eden_vnet_fcntl(coop_eden_node *n, int fd, int cmd, int arg);
int64_t coop_eden_vnet_ioctl(coop_eden_node *n, int fd, uint32_t request, void *data);
int64_t coop_eden_vnet_sendto(coop_eden_node *n, int fd, const void *buf, size_t len, int flags, const void *addr, unsigned alen);
int64_t coop_eden_vnet_recvfrom(coop_eden_node *n, int fd, void *buf, size_t len, int flags, void *addr, unsigned *alen);
int coop_eden_vnet_poll(coop_eden_node *n, coop_eden_pollfd *fds, uint64_t count, int ms);

#ifdef __cplusplus
}
#endif
