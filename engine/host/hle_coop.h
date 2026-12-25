// Local wireless over IP through Peanuts Co-op (engine/peanuts/coop) or side-by-side Eden Room (engine/peanuts/coop_eden).
// Off unless DM_COOP or DM_EDEN_ROOM is set: unset, dm_coop_node() is NULL and nn::ldn / nn::socket / nn::pctl / nn::nifm keep their offline answers.
// When NX_COOP_EDEN is enabled, callers keep calling coop_ldn_* / coop_vnet_* / coop_env_uid, which route through dm_coop_* to whichever backend is active.
#pragma once
#include <stdint.h>
#include <stddef.h>
#if NX_COOP_VENDOR
#include "coop.h"
#elif NX_COOP_EDEN
typedef struct coop_node coop_node;
typedef struct { int32_t fd; int16_t events, revents; } coop_pollfd;
#define COOP_FD_BASE 0x100
#define COOP_FD_MAX 64
#define COOP_LDN_DEVICE_DISABLED 0x2CCBu
#else
typedef struct coop_node coop_node;
typedef struct { int32_t fd; int16_t events, revents; } coop_pollfd;
#define COOP_FD_BASE 0x100
#define COOP_LDN_DEVICE_DISABLED 0x2CCBu
#define coop_ldn_initialize(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_finalize(...) ((void)0)
#define coop_ldn_state(...) (0)
#define coop_ldn_open_ap(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_close_ap(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_create_network(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_destroy_network(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_set_advertise(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_open_station(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_close_station(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_scan(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_connect(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_disconnect(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_network_info(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_ipv4(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_network_config(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_security_parameter(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_disconnect_reason(...) (0)
#define coop_ldn_set_accept_policy(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_reject(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_create_network_private(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_connect_private(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_ldn_add_accept_filter(...) (COOP_LDN_DEVICE_DISABLED)
#define coop_env_uid(...) (0)
#define coop_vnet_is(...) (0)
#define coop_vnet_socket(...) (-50)
#define coop_vnet_bind(...) (-50)
#define coop_vnet_close(...) (-50)
#define coop_vnet_setsockopt(...) (-50)
#define coop_vnet_getsockopt(...) (-50)
#define coop_vnet_getsockname(...) (-50)
#define coop_vnet_fcntl(...) (-50)
#define coop_vnet_sendto(...) (-50)
#define coop_vnet_recvfrom(...) (-50)
#define coop_vnet_connect(...) (-50)
#define coop_vnet_getpeername(...) (-50)
#define coop_vnet_ioctl(...) (-50)
#define coop_vnet_poll(...) (0)
#endif

void dm_sk_seterr(int e);
int dm_sk_geterr(void);
void dm_nifm_local_mode(int on);

#if NX_COOP_VENDOR || NX_COOP_EDEN
coop_node *dm_coop_node(void);                 // NULL when neither DM_EDEN_ROOM nor DM_COOP is active
coop_node *dm_coop_node_made(void);            // active node if made already, else NULL; never creates it
int dm_coop_vfd(int fd);                       // whether fd is an allocated virtual socket
int dm_coop_ret(int64_t r);                    // -errno (FreeBSD -> Linux for Peanuts Co-op; direct Linux for Eden) -> -1 + dm_sk_seterr
void dm_coop_set_event(void *ev);
void dm_coop_trace(const char *fn, int64_t r);
int dm_coop_room_ip(uint32_t *ip, uint32_t *mask);   // network-order IPv4 and mask while in an Eden room; 0 otherwise
#if NX_COOP_EDEN
#define DM_COOP_FD_MAX 64
coop_node *dm_coop_local_node_made(void);      // Peanuts Local's own coop_node * when made; NULL in Eden mode
int dm_coop_env_uid(uint8_t out[16]);
uint32_t dm_coop_ldn_initialize(coop_node *n);
void dm_coop_ldn_finalize(coop_node *n);
int dm_coop_ldn_state(coop_node *n);
uint32_t dm_coop_ldn_open_ap(coop_node *n);
uint32_t dm_coop_ldn_close_ap(coop_node *n);
uint32_t dm_coop_ldn_create_network(coop_node *n, const void *netcfg, const void *sec, const void *user);
uint32_t dm_coop_ldn_create_network_private(coop_node *n, const void *netcfg, const void *sec, const void *secparam, const void *user, int count, const void *addrs);
uint32_t dm_coop_ldn_destroy_network(coop_node *n);
uint32_t dm_coop_ldn_set_advertise(coop_node *n, const void *data, uint64_t size);
uint32_t dm_coop_ldn_open_station(coop_node *n);
uint32_t dm_coop_ldn_close_station(coop_node *n);
uint32_t dm_coop_ldn_scan(coop_node *n, void *out, int *count, int max, const void *filter, int channel);
uint32_t dm_coop_ldn_connect(coop_node *n, const void *info, const void *sec, const void *user, int version, int option);
uint32_t dm_coop_ldn_connect_private(coop_node *n, const void *netcfg, const void *sec, const void *secparam, const void *user, int version, int option);
uint32_t dm_coop_ldn_disconnect(coop_node *n);
uint32_t dm_coop_ldn_network_info(coop_node *n, void *out);
uint32_t dm_coop_ldn_ipv4(coop_node *n, uint32_t *ip, uint32_t *mask);
uint32_t dm_coop_ldn_network_config(coop_node *n, void *out);
uint32_t dm_coop_ldn_security_parameter(coop_node *n, void *out);
int dm_coop_ldn_disconnect_reason(coop_node *n);
uint32_t dm_coop_ldn_set_accept_policy(coop_node *n, int policy);
uint32_t dm_coop_ldn_add_accept_filter(coop_node *n, const uint8_t mac[6]);
uint32_t dm_coop_ldn_reject(coop_node *n, uint32_t ip);
int dm_coop_vnet_is(coop_node *n, int fd);
int dm_coop_vnet_socket(coop_node *n, int family, int type, int proto);
int dm_coop_vnet_bind(coop_node *n, int fd, const void *sa, uint32_t len);
int dm_coop_vnet_close(coop_node *n, int fd);
int dm_coop_vnet_setsockopt(coop_node *n, int fd, int level, int opt, const void *v, uint32_t len);
int dm_coop_vnet_getsockopt(coop_node *n, int fd, int level, int opt, void *v, uint32_t *len);
int dm_coop_vnet_getsockname(coop_node *n, int fd, void *sa, uint32_t *len);
int dm_coop_vnet_connect(coop_node *n, int fd, const void *sa, uint32_t len);
int dm_coop_vnet_getpeername(coop_node *n, int fd, void *sa, uint32_t *len);
int dm_coop_vnet_ioctl(coop_node *n, int fd, uint32_t request, void *data);
int dm_coop_vnet_fcntl(coop_node *n, int fd, int cmd, int v);
int64_t dm_coop_vnet_sendto(coop_node *n, int fd, const void *buf, uint64_t len, int flags, const void *sa, uint32_t salen);
int64_t dm_coop_vnet_recvfrom(coop_node *n, int fd, void *buf, uint64_t len, int flags, void *sa, uint32_t *salen);
int dm_coop_vnet_poll(coop_node *n, coop_pollfd *fds, uint64_t nfds, int timeout_ms);
#ifndef HLE_COOP_NO_MACROS
#define coop_env_uid dm_coop_env_uid
#define coop_ldn_initialize dm_coop_ldn_initialize
#define coop_ldn_finalize dm_coop_ldn_finalize
#define coop_ldn_state dm_coop_ldn_state
#define coop_ldn_open_ap dm_coop_ldn_open_ap
#define coop_ldn_close_ap dm_coop_ldn_close_ap
#define coop_ldn_create_network dm_coop_ldn_create_network
#define coop_ldn_create_network_private dm_coop_ldn_create_network_private
#define coop_ldn_destroy_network dm_coop_ldn_destroy_network
#define coop_ldn_set_advertise dm_coop_ldn_set_advertise
#define coop_ldn_open_station dm_coop_ldn_open_station
#define coop_ldn_close_station dm_coop_ldn_close_station
#define coop_ldn_scan dm_coop_ldn_scan
#define coop_ldn_connect dm_coop_ldn_connect
#define coop_ldn_connect_private dm_coop_ldn_connect_private
#define coop_ldn_disconnect dm_coop_ldn_disconnect
#define coop_ldn_network_info dm_coop_ldn_network_info
#define coop_ldn_ipv4 dm_coop_ldn_ipv4
#define coop_ldn_network_config dm_coop_ldn_network_config
#define coop_ldn_security_parameter dm_coop_ldn_security_parameter
#define coop_ldn_disconnect_reason dm_coop_ldn_disconnect_reason
#define coop_ldn_set_accept_policy dm_coop_ldn_set_accept_policy
#define coop_ldn_add_accept_filter dm_coop_ldn_add_accept_filter
#define coop_ldn_reject dm_coop_ldn_reject
#define coop_vnet_is dm_coop_vnet_is
#define coop_vnet_socket dm_coop_vnet_socket
#define coop_vnet_bind dm_coop_vnet_bind
#define coop_vnet_close dm_coop_vnet_close
#define coop_vnet_setsockopt dm_coop_vnet_setsockopt
#define coop_vnet_getsockopt dm_coop_vnet_getsockopt
#define coop_vnet_getsockname dm_coop_vnet_getsockname
#define coop_vnet_connect dm_coop_vnet_connect
#define coop_vnet_getpeername dm_coop_vnet_getpeername
#define coop_vnet_ioctl dm_coop_vnet_ioctl
#define coop_vnet_fcntl dm_coop_vnet_fcntl
#define coop_vnet_sendto dm_coop_vnet_sendto
#define coop_vnet_recvfrom dm_coop_vnet_recvfrom
#define coop_vnet_poll dm_coop_vnet_poll
#endif
#else
#define DM_COOP_FD_MAX COOP_FD_MAX
static inline coop_node *dm_coop_local_node_made(void) { return dm_coop_node_made(); }
#endif
#else
static inline coop_node *dm_coop_node(void) { return NULL; }
static inline coop_node *dm_coop_node_made(void) { return NULL; }
static inline coop_node *dm_coop_local_node_made(void) { return NULL; }
static inline int dm_coop_vfd(int fd) { (void)fd; return 0; }
static inline int dm_coop_ret(int64_t r) { (void)r; return -1; }
static inline void dm_coop_set_event(void *ev) { (void)ev; }
static inline void dm_coop_trace(const char *fn, int64_t r) { (void)fn; (void)r; }
static inline int dm_coop_room_ip(uint32_t *ip, uint32_t *mask) { (void)ip; (void)mask; return 0; }
#define DM_COOP_FD_MAX 0
#endif
