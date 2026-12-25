// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (the protocol and the LDN logic this ports)
// Internal types and helpers for engine/peanuts/coop_eden. The host sees coop_eden_api.h only.
#pragma once
#include "coop_eden_api.h"
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stddef.h>

// ---------- LDN structures (packed; the guest passes them by pointer) ----------
#pragma pack(push, 1)
typedef struct { uint64_t high, low; } ce_ldn_session_id;
typedef struct { uint64_t local_communication_id; uint8_t r0[2]; uint16_t scene_id; uint8_t r1[4]; } ce_ldn_intent_id;
typedef struct { ce_ldn_intent_id intent; ce_ldn_session_id session; } ce_ldn_network_id;
typedef struct { uint8_t length; char raw[33]; } ce_ldn_ssid;
typedef struct { uint8_t raw[6]; } ce_ldn_mac;
typedef struct { ce_ldn_mac bssid; ce_ldn_ssid ssid; int16_t channel; int8_t link_level; uint8_t network_type; uint8_t r0[4]; } ce_ldn_common_info;
typedef struct {
    uint32_t ipv4;                 // host byte order (Eden stores the address bytes reversed)
    ce_ldn_mac mac;
    int8_t node_id;
    uint8_t is_connected;
    uint8_t user_name[33];
    uint8_t r0;
    int16_t local_communication_version;
    uint8_t r1[16];
} ce_ldn_node_info;
typedef struct {
    uint8_t security_parameter[16];
    uint16_t security_mode;
    uint8_t station_accept_policy;
    uint8_t has_action_frame;
    uint8_t r0[2];
    uint8_t node_count_max;
    uint8_t node_count;
    ce_ldn_node_info nodes[8];
    uint8_t r1[2];
    uint16_t advertise_data_size;
    uint8_t advertise_data[384];
    uint8_t r2[0x8C];
    uint64_t random_authentication_id;
} ce_ldn_ldn_info;
typedef struct { ce_ldn_network_id network_id; ce_ldn_common_info common; ce_ldn_ldn_info ldn; } ce_ldn_network_info;
typedef struct { ce_ldn_network_id network_id; uint32_t network_type; ce_ldn_mac mac; ce_ldn_ssid ssid; uint8_t r0[16]; uint32_t flag; } ce_ldn_scan_filter;
typedef struct { uint16_t security_mode; uint16_t passphrase_size; uint8_t passphrase[64]; } ce_ldn_security_config;
typedef struct { uint8_t user_name[33]; uint8_t r0[15]; } ce_ldn_user_config;
typedef struct { uint8_t data[16]; ce_ldn_session_id session_id; } ce_ldn_security_parameter;
typedef struct { ce_ldn_intent_id intent; int16_t channel; uint8_t node_count_max; uint8_t r0; uint16_t local_communication_version; uint8_t r1[10]; } ce_ldn_network_config;
#pragma pack(pop)
_Static_assert(sizeof(ce_ldn_common_info) == 0x30, "CommonNetworkInfo");
_Static_assert(sizeof(ce_ldn_node_info) == 0x40, "NodeInfo");
_Static_assert(sizeof(ce_ldn_ldn_info) == 0x430, "LdnNetworkInfo");
_Static_assert(sizeof(ce_ldn_network_info) == 0x480, "NetworkInfo");
_Static_assert(sizeof(ce_ldn_scan_filter) == 0x60, "ScanFilter");
_Static_assert(sizeof(ce_ldn_security_config) == 0x44, "SecurityConfig");
_Static_assert(sizeof(ce_ldn_user_config) == 0x30, "UserConfig");
_Static_assert(sizeof(ce_ldn_security_parameter) == 0x20, "SecurityParameter");
_Static_assert(sizeof(ce_ldn_network_config) == 0x20, "NetworkConfig");

enum { CE_LDN_NODES = 8 };
enum { CE_LDN_NONE, CE_LDN_INITIALIZED, CE_LDN_AP_OPENED, CE_LDN_AP_CREATED, CE_LDN_STATION_OPENED, CE_LDN_STATION_CONNECTED, CE_LDN_ERROR };
enum { CE_LDN_DR_NONE = 0, CE_LDN_DR_BY_USER = 1, CE_LDN_DR_BY_SYSTEM = 2, CE_LDN_DR_DESTROYED_BY_USER = 3, CE_LDN_DR_DESTROYED_BY_SYSTEM = 4, CE_LDN_DR_REJECTED = 5, CE_LDN_DR_SIGNAL_LOST = 6 };
enum { CE_LDN_FILTER_LCID = 1, CE_LDN_FILTER_SESSION = 2, CE_LDN_FILTER_NETWORK_TYPE = 4, CE_LDN_FILTER_SSID = 16, CE_LDN_FILTER_SCENE = 32 };
enum { CE_LDN_POLICY_ACCEPT_ALL, CE_LDN_POLICY_REJECT_ALL, CE_LDN_POLICY_BLACKLIST, CE_LDN_POLICY_WHITELIST };
#define CE_LDN_RESULT(d) (203u | ((uint32_t)(d) << 9))
#define CE_LDN_R_ADVERTISE_TOO_LARGE CE_LDN_RESULT(10)
#define CE_LDN_R_INVALID_NODE_COUNT CE_LDN_RESULT(30)
#define CE_LDN_R_CONNECTION_FAILED CE_LDN_RESULT(31)
#define CE_LDN_R_BAD_STATE CE_LDN_RESULT(32)
#define CE_LDN_R_NO_IP_ADDRESS CE_LDN_RESULT(33)
#define CE_LDN_R_AP_CONNECTION_FAILED CE_LDN_RESULT(65)
#define CE_LDN_R_MAXIMUM_NODE_COUNT CE_LDN_RESULT(67)
#define CE_LDN_R_BAD_INPUT CE_LDN_RESULT(96)

// ---------- the room protocol (Eden's network_version 1) ----------
enum { CE_ROOM_PORT = 24872, CE_ROOM_VERSION = 1, CE_ROOM_MAX = 256, CE_ROOM_CONNECT_MS = 5000 };
enum {
    CE_ID_JOIN_REQUEST = 1, CE_ID_JOIN_SUCCESS, CE_ID_ROOM_INFORMATION, CE_ID_SET_GAME_INFO, CE_ID_PROXY_PACKET, CE_ID_LDN_PACKET, CE_ID_CHAT_MESSAGE,
    CE_ID_NAME_COLLISION, CE_ID_IP_COLLISION, CE_ID_VERSION_MISMATCH, CE_ID_WRONG_PASSWORD, CE_ID_CLOSE_ROOM, CE_ID_ROOM_IS_FULL, CE_ID_STATUS_MESSAGE,
    CE_ID_HOST_KICKED, CE_ID_HOST_BANNED, CE_ID_JOIN_SUCCESS_AS_MOD = 24
};
enum { CE_STATUS_MEMBER_JOIN = 1, CE_STATUS_MEMBER_LEAVE, CE_STATUS_MEMBER_KICKED, CE_STATUS_MEMBER_BANNED };
enum { CE_LDNP_SCAN, CE_LDNP_SCAN_RESP, CE_LDNP_CONNECT, CE_LDNP_SYNC_NETWORK, CE_LDNP_DISCONNECT, CE_LDNP_DESTROY_NETWORK };
enum { CE_EDEN_PROTO_UNSPECIFIED = 0, CE_EDEN_PROTO_UDP = 4 };
enum { CE_EDEN_DOMAIN_INET = 1 };

typedef struct { uint8_t *p; size_t n, cap; int bad; } ce_w;
typedef struct { const uint8_t *p; size_t n, at; int bad; } ce_r;
void ce_cw_u8(ce_w *w, uint8_t v);
void ce_cw_u16(ce_w *w, uint16_t v);
void ce_cw_u32(ce_w *w, uint32_t v);
void ce_cw_u64(ce_w *w, uint64_t v);
void ce_cw_raw(ce_w *w, const void *d, size_t n);
void ce_cw_str(ce_w *w, const char *s);
void ce_cw_vec(ce_w *w, const void *d, size_t n);
uint8_t ce_cr_u8(ce_r *r);
uint16_t ce_cr_u16(ce_r *r);
uint32_t ce_cr_u32(ce_r *r);
uint64_t ce_cr_u64(ce_r *r);
void ce_cr_raw(ce_r *r, void *d, size_t n);
void ce_cr_str(ce_r *r, char *out, size_t cap);
const uint8_t *ce_cr_vec(ce_r *r, uint32_t *len);

int ce_valid_unicast_ipv4(uint32_t net_ip);
int ce_valid_nick(const char *s);
int ce_valid_host_chars(const char *s);

#define CE_IPC_MAX_FRAME (1024u * 1024u)
typedef struct { uint8_t *buf; size_t cap, len; } ce_ipc_rx;
int ce_ipc_listen(const char *abs_name);
int ce_ipc_accept(int listen_fd);
int ce_ipc_connect(const char *abs_name);
int ce_ipc_send_frame(int fd, const uint8_t *d, uint32_t len);
int ce_ipc_recv_frames(int fd, ce_ipc_rx *rx, void (*cb)(void *u, const uint8_t *m, size_t len), void *u);
void ce_ipc_rx_free(ce_ipc_rx *rx);

typedef struct { uint8_t lfam, lip[4]; uint16_t lport; uint8_t rfam, rip[4]; uint16_t rport; uint8_t proto, bcast; const uint8_t *data; uint32_t len; } ce_proxy;
typedef struct { uint8_t type, lip[4], rip[4], bcast; const uint8_t *data; uint32_t len; } ce_ldnp;
int ce_parse_proxy(const uint8_t *m, size_t n, ce_proxy *out);
int ce_parse_ldn(const uint8_t *m, size_t n, ce_ldnp *out);
size_t ce_zstd_store(uint8_t *out, size_t cap, const void *src, size_t n);
long ce_zstd_load(uint8_t *out, size_t cap, const void *src, size_t n);
#define CE_ZSTD_BOUND(n) ((n) + 9 + 3 * ((n) / 131072 + 1))

// ---------- the node ----------
typedef struct ce_msg { struct ce_msg *next; size_t n; uint8_t d[]; } ce_msg;
typedef struct ce_dgram { struct ce_dgram *next; uint8_t ip[4]; uint16_t port; uint32_t len; uint8_t d[]; } ce_dgram;
typedef struct {
    int used, closed, nonblock, broadcast, reuse, bound, connected;
    uint8_t proto;
    uint8_t ip[4]; uint16_t port;
    uint8_t peer_ip[4]; uint16_t peer_port;
    int64_t rcvtimeo_ns;
    ce_dgram *head, *tail; int queued;
} ce_sock;
typedef struct {
    int inited; uint32_t state; int16_t reason;
    ce_ldn_network_info info;
    ce_ldn_node_info self;
    int have_host; uint8_t host_ip[4];
    int connecting; uint8_t connect_ip[4];
    uint8_t clients[CE_LDN_NODES - 1][4]; int nclients;
    uint8_t station_on[CE_LDN_NODES];
    uint8_t last_conn[CE_LDN_NODES], changes[CE_LDN_NODES];
    ce_ldn_network_info scan[16]; int nscan;
    ce_ldn_mac filter[32]; int nfilter;
    uint8_t want_session[16]; int want;
} ce_ldn;

enum { CE_ROOM_IDLE, CE_ROOM_CONNECTING, CE_ROOM_JOINED };
struct coop_eden_node {
    coop_eden_hooks h;
    pthread_mutex_t mu;
    int fire;
    int hosting; char server[256]; char ipc[108]; uint16_t port; char nick[24]; char pass[64]; char room_name[64]; int slots;
    char game_name[128]; uint64_t title_id; char game_version[32];
    atomic_int room; uint8_t fake_ip[4]; uint8_t members[CE_ROOM_MAX][4]; int nmembers; int members_truncated; char error[128];
    ce_ldn ldn;
    ce_sock socks[COOP_EDEN_FD_MAX]; uint16_t next_port;
    uint8_t vnet_rx[65507];   // per-node receive scratch buffer (called only on network thread under mu)
    pthread_mutex_t send_mu; ce_msg *sq_head, *sq_tail; int sq_n;
    pthread_t thread; atomic_int stop;
};

void ce_log(coop_eden_node *n, const char *fmt, ...) __attribute__((format(printf, 2, 3)));
void ce_sleep(coop_eden_node *n, int64_t ns);
void ce_lock(coop_eden_node *n);
void ce_unlock(coop_eden_node *n);
int ce_send(coop_eden_node *n, const ce_w *w);
int ce_local_ip(coop_eden_node *n, uint8_t ip[4]);
void ce_ldn_on_packet(coop_eden_node *n, const ce_ldnp *p);
void ce_ldn_on_members(coop_eden_node *n);
void ce_ldn_on_room_lost(coop_eden_node *n);
void ce_vnet_on_proxy(coop_eden_node *n, const ce_proxy *p);
void ce_vnet_reset(coop_eden_node *n);

#ifdef COOP_EDEN_TEST_SERVER
void *ce_srv_create(coop_eden_node *n, uint16_t port);
void ce_srv_service(void *s);
void ce_srv_destroy(void *s);
#endif
