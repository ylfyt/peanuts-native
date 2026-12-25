// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// SPDX-FileCopyrightText: Eden Emulator Project, yuzu Emulator Project, Citra Emulator Project (src/core/hle/service/ldn/lan_discovery.cpp: the logic this ports)
// Local wireless (nn::ldn) over an Eden-compatible room: Scan/ScanPrivate, Connect/ConnectPrivate, CreateNetwork/CreateNetworkPrivate, DestroyNetwork,
// SetAdvertiseData, Disconnect, queries, accept policy/filter, Reject, and dropping stations that leave the room.
#include "coop_eden.h"
#include <stdlib.h>
#include <string.h>
#include <time.h>

static const char k_ssid[] = "YuzuFakeSsidForLdn";

static void set_state(coop_eden_node *n, uint32_t s) { if (n->ldn.state != s) { n->ldn.state = s; n->fire = 1; } }
static uint32_t ip_host(const uint8_t ip[4]) { return (uint32_t)ip[0] << 24 | (uint32_t)ip[1] << 16 | (uint32_t)ip[2] << 8 | ip[3]; }
static void ip_bytes(uint32_t v, uint8_t ip[4]) { ip[0] = (uint8_t)(v >> 24); ip[1] = (uint8_t)(v >> 16); ip[2] = (uint8_t)(v >> 8); ip[3] = (uint8_t)v; }
static void fake_mac(coop_eden_node *n, ce_ldn_mac *m) {
    uint8_t ip[4] = {255, 255, 255, 255}; ce_local_ip(n, ip);
    m->raw[0] = 0x02; m->raw[1] = 0x00; memcpy(m->raw + 2, ip, 4);
}

static void send_ldn(coop_eden_node *n, int type, const uint8_t *to, const void *data, size_t len) {
    uint8_t me[4] = {255, 255, 255, 255}; ce_local_ip(n, me);
    static const uint8_t zero[4];
    ce_w w = {0};
    ce_cw_u8(&w, CE_ID_LDN_PACKET); ce_cw_u8(&w, (uint8_t)type); ce_cw_raw(&w, me, 4); ce_cw_raw(&w, to ? to : zero, 4); ce_cw_u8(&w, to ? 0 : 1);
    ce_cw_vec(&w, data, data ? len : 0);
    ce_send(n, &w);
    free(w.p);
}

static void note_changes(coop_eden_node *n) {
    for (int i = 0; i < CE_LDN_NODES; i++) {
        uint8_t c = n->ldn.info.ldn.nodes[i].is_connected;
        if (c != n->ldn.last_conn[i]) { n->ldn.changes[i] |= c ? 1 : 2; n->ldn.last_conn[i] = c; n->fire = 1; }
    }
}
static void update_nodes(coop_eden_node *n) {
    ce_ldn *l = &n->ldn; int count = 0;
    for (int i = 1; i < CE_LDN_NODES; i++) {
        l->info.ldn.nodes[i].node_id = (int8_t)i;
        l->info.ldn.nodes[i].is_connected = l->station_on[i];
        count += l->station_on[i];
    }
    l->info.ldn.node_count = (uint8_t)(count + 1);
    for (int i = 0; i < l->nclients; i++) send_ldn(n, CE_LDNP_SYNC_NETWORK, l->clients[i], &l->info, sizeof l->info);
    note_changes(n);
}
static void reset_stations(coop_eden_node *n) { memset(n->ldn.station_on, 0, sizeof n->ldn.station_on); n->ldn.nclients = 0; }
static void init_node_changes(coop_eden_node *n) { memset(n->ldn.changes, 0, sizeof n->ldn.changes); memset(n->ldn.last_conn, 0, sizeof n->ldn.last_conn); }

static uint32_t make_node(coop_eden_node *n, ce_ldn_node_info *node, const ce_ldn_user_config *u, uint16_t version) {
    uint8_t ip[4];
    if (!ce_local_ip(n, ip)) return CE_LDN_R_NO_IP_ADDRESS;
    memset(node, 0, sizeof *node);
    fake_mac(n, &node->mac);
    node->is_connected = 1;
    memcpy(node->user_name, u->user_name, sizeof node->user_name);
    node->local_communication_version = (int16_t)version;
    node->ipv4 = ip_host(ip);
    return 0;
}

static void drop_client(coop_eden_node *n, const uint8_t ip[4]) {
    ce_ldn *l = &n->ldn;
    for (int i = 0; i < l->nclients; i++) if (!memcmp(l->clients[i], ip, 4)) { memmove(l->clients[i], l->clients[i + 1], (size_t)(l->nclients - i - 1) * 4); l->nclients--; break; }
    ce_ldn_mac m = {{0x02, 0x00, ip[0], ip[1], ip[2], ip[3]}};
    for (int i = 1; i < CE_LDN_NODES; i++) if (l->station_on[i] && !memcmp(l->info.ldn.nodes[i].mac.raw, m.raw, 6)) l->station_on[i] = 0;
}

static void station_lost(coop_eden_node *n, int16_t reason) {
    n->ldn.have_host = 0;
    n->ldn.connecting = 0;
    if (n->ldn.state == CE_LDN_STATION_CONNECTED) { n->ldn.reason = reason; set_state(n, CE_LDN_STATION_OPENED); n->fire = 1; }
}

// ---------- from the room (network thread, mu held) ----------
void ce_ldn_on_packet(coop_eden_node *n, const ce_ldnp *p) {
    ce_ldn *l = &n->ldn;
    if (!l->inited) return;
    switch (p->type) {
    case CE_LDNP_SCAN:
        if (l->state == CE_LDN_AP_CREATED) send_ldn(n, CE_LDNP_SCAN_RESP, p->lip, &l->info, sizeof l->info);
        break;
    case CE_LDNP_SCAN_RESP: {
        if (p->len < sizeof(ce_ldn_network_info)) break;
        ce_ldn_network_info info; memcpy(&info, p->data, sizeof info);
        int at = 0;
        while (at < l->nscan && memcmp(l->scan[at].common.bssid.raw, info.common.bssid.raw, 6)) at++;
        if (at == l->nscan) { if (l->nscan == 16) break; l->nscan++; }
        l->scan[at] = info;
        break;
    }
    case CE_LDNP_CONNECT: {
        if (l->state != CE_LDN_AP_CREATED || p->len < sizeof(ce_ldn_node_info)) break;
        ce_ldn_node_info node; memcpy(&node, p->data, sizeof node);
        int listed = 0;
        for (int i = 0; i < l->nfilter; i++) listed |= !memcmp(l->filter[i].raw, node.mac.raw, 6);
        int pol = l->info.ldn.station_accept_policy;
        if (pol == CE_LDN_POLICY_REJECT_ALL || (pol == CE_LDN_POLICY_BLACKLIST && listed) || (pol == CE_LDN_POLICY_WHITELIST && !listed)) {
            ce_log(n, "ldn: a station's Connect refused by the accept policy (%d)", pol);
            break;
        }
        drop_client(n, p->lip);
        int slot = 0;
        for (int i = 1; i < CE_LDN_NODES && i < l->info.ldn.node_count_max; i++) if (!l->station_on[i]) { slot = i; break; }
        if (!slot || l->nclients == CE_LDN_NODES - 1) { ce_log(n, "ldn: a station's Connect refused: the network is full"); break; }
        memcpy(l->clients[l->nclients++], p->lip, 4);
        l->info.ldn.nodes[slot] = node;
        l->station_on[slot] = 1;
        ce_log(n, "ldn: station %u.%u.%u.%u connected as node %d", p->lip[0], p->lip[1], p->lip[2], p->lip[3], slot);
        update_nodes(n);
        break;
    }
    case CE_LDNP_DISCONNECT:
        if (l->state != CE_LDN_AP_CREATED) break;
        drop_client(n, p->lip);
        update_nodes(n);
        break;
    case CE_LDNP_DESTROY_NETWORK:
        if (l->have_host && memcmp(l->host_ip, p->lip, 4)) break;
        station_lost(n, CE_LDN_DR_DESTROYED_BY_USER);
        break;
    case CE_LDNP_SYNC_NETWORK: {
        if ((l->state != CE_LDN_STATION_OPENED && l->state != CE_LDN_STATION_CONNECTED) || p->len < sizeof(ce_ldn_network_info)) break;
        ce_ldn_network_info info; memcpy(&info, p->data, sizeof info);
        if (l->state == CE_LDN_STATION_OPENED) {
            // Only accept a transition to Connected while connect_to() is awaiting this host.
            if (!l->connecting || memcmp(l->connect_ip, p->lip, 4)) break;
            if (l->want && memcmp(&info.network_id.session, l->want_session, 16)) break;
        }
        if (l->have_host && memcmp(l->host_ip, p->lip, 4)) break;
        l->info = info;
        if (l->state == CE_LDN_STATION_OPENED) {
            memcpy(l->host_ip, p->lip, 4); l->have_host = 1; l->connecting = 0;
            set_state(n, CE_LDN_STATION_CONNECTED);
        }
        note_changes(n);
        break;
    }
    }
}

void ce_ldn_on_members(coop_eden_node *n) {
    ce_ldn *l = &n->ldn;
    if (!l->inited || n->members_truncated) return;
    if (l->state == CE_LDN_AP_CREATED) {
        int changed = 0;
        for (int i = l->nclients - 1; i >= 0; i--) {
            int present = 0;
            for (int k = 0; k < n->nmembers; k++) present |= !memcmp(n->members[k], l->clients[i], 4);
            if (!present) { uint8_t ip[4]; memcpy(ip, l->clients[i], 4); drop_client(n, ip); changed = 1; }
        }
        if (changed) update_nodes(n);
    } else if (l->state == CE_LDN_STATION_CONNECTED && l->have_host) {
        int present = 0;
        for (int k = 0; k < n->nmembers; k++) present |= !memcmp(n->members[k], l->host_ip, 4);
        if (!present) station_lost(n, CE_LDN_DR_SIGNAL_LOST);
    }
}

void ce_ldn_on_room_lost(coop_eden_node *n) {
    ce_ldn *l = &n->ldn;
    if (!l->inited) return;
    if (l->state == CE_LDN_AP_CREATED) { reset_stations(n); update_nodes(n); }
    station_lost(n, CE_LDN_DR_SIGNAL_LOST);
}

// ---------- the game's calls ----------
uint32_t coop_eden_ldn_initialize(coop_eden_node *n) {
    ce_lock(n);
    if (!n->ldn.inited) {
        memset(&n->ldn, 0, sizeof n->ldn);
        n->ldn.inited = 1;
        n->ldn.state = CE_LDN_INITIALIZED;
    }
    ce_unlock(n);
    return 0;
}

static void destroy_network(coop_eden_node *n) {
    ce_ldn *l = &n->ldn;
    for (int i = 0; i < l->nclients; i++) send_ldn(n, CE_LDNP_DESTROY_NETWORK, l->clients[i], NULL, 0);
    reset_stations(n);
    memset(l->info.ldn.nodes, 0, sizeof l->info.ldn.nodes);
    note_changes(n);
    set_state(n, CE_LDN_AP_OPENED);
    n->fire = 1;
}
static void disconnect_station(coop_eden_node *n) {
    ce_ldn *l = &n->ldn;
    if (l->have_host) send_ldn(n, CE_LDNP_DISCONNECT, l->host_ip, &l->self, sizeof l->self);
    l->have_host = 0;
    l->connecting = 0;
    l->reason = CE_LDN_DR_BY_USER;
    set_state(n, CE_LDN_STATION_OPENED);
    n->fire = 1;
}

void coop_eden_ldn_finalize(coop_eden_node *n) {
    ce_lock(n);
    if (n->ldn.inited) {
        if (n->ldn.state == CE_LDN_AP_CREATED) destroy_network(n);
        if (n->ldn.state == CE_LDN_STATION_CONNECTED) disconnect_station(n);
        reset_stations(n);
        n->ldn.inited = 0;
    }
    n->ldn.state = CE_LDN_NONE;
    n->fire = 0;
    ce_vnet_reset(n);
    ce_unlock(n);
}

int coop_eden_ldn_state(coop_eden_node *n) { ce_lock(n); int s = n->ldn.inited ? (int)n->ldn.state : CE_LDN_NONE; ce_unlock(n); return s; }

#define NEED_INIT() do { if (!n->ldn.inited || n->ldn.state == CE_LDN_NONE) { ce_unlock(n); return CE_LDN_R_BAD_STATE; } } while (0)

uint32_t coop_eden_ldn_open_ap(coop_eden_node *n) {
    ce_lock(n); NEED_INIT();
    if (n->ldn.state == CE_LDN_STATION_CONNECTED) disconnect_station(n);
    n->ldn.reason = CE_LDN_DR_NONE; reset_stations(n); set_state(n, CE_LDN_AP_OPENED);
    ce_unlock(n); return 0;
}
uint32_t coop_eden_ldn_close_ap(coop_eden_node *n) {
    ce_lock(n); NEED_INIT();
    if (n->ldn.state == CE_LDN_AP_CREATED) destroy_network(n);
    reset_stations(n); set_state(n, CE_LDN_INITIALIZED);
    ce_unlock(n); return 0;
}
uint32_t coop_eden_ldn_open_station(coop_eden_node *n) {
    ce_lock(n); NEED_INIT();
    if (n->ldn.state == CE_LDN_AP_CREATED) destroy_network(n);
    n->ldn.reason = CE_LDN_DR_NONE; reset_stations(n); set_state(n, CE_LDN_STATION_OPENED);
    ce_unlock(n); return 0;
}
uint32_t coop_eden_ldn_close_station(coop_eden_node *n) {
    ce_lock(n); NEED_INIT();
    if (n->ldn.state == CE_LDN_STATION_CONNECTED) disconnect_station(n);
    reset_stations(n); set_state(n, CE_LDN_INITIALIZED);
    ce_unlock(n); return 0;
}

static uint64_t random64(void) {
    static _Atomic uint64_t s;
    uint64_t x = atomic_load(&s);
    if (!x) { struct timespec t; clock_gettime(CLOCK_REALTIME, &t); x = (uint64_t)t.tv_sec * 1000000007u ^ (uint64_t)t.tv_nsec ^ (uint64_t)(uintptr_t)&s; }
    x ^= x << 13; x ^= x >> 7; x ^= x << 17;
    atomic_store(&s, x);
    return x;
}

static uint32_t create_net(coop_eden_node *n, const ce_ldn_network_config *nc, const ce_ldn_security_config *sc, const ce_ldn_user_config *uc, const ce_ldn_security_parameter *sp) {
    ce_ldn *l = &n->ldn;
    if (!l->inited || l->state != CE_LDN_AP_OPENED) return CE_LDN_R_BAD_STATE;
    if (nc->node_count_max < 1 || nc->node_count_max > CE_LDN_NODES) return CE_LDN_R_INVALID_NODE_COUNT;
    uint16_t adv_size = l->info.ldn.advertise_data_size; uint8_t adv[sizeof l->info.ldn.advertise_data];
    memcpy(adv, l->info.ldn.advertise_data, sizeof adv);
    memset(&l->info, 0, sizeof l->info);
    l->info.ldn.advertise_data_size = adv_size; memcpy(l->info.ldn.advertise_data, adv, sizeof adv);
    fake_mac(n, &l->info.common.bssid);
    l->info.common.ssid.length = (uint8_t)strlen(k_ssid); memcpy(l->info.common.ssid.raw, k_ssid, sizeof k_ssid);
    l->info.common.channel = nc->channel ? nc->channel : 6;
    l->info.common.link_level = 2;
    l->info.common.network_type = 2;
    for (int i = 0; i < CE_LDN_NODES; i++) l->info.ldn.nodes[i].node_id = (int8_t)i;
    l->info.ldn.node_count_max = nc->node_count_max;
    l->info.ldn.security_mode = sc->security_mode;
    l->info.network_id.intent = nc->intent;
    if (sp) { l->info.network_id.session = sp->session_id; memcpy(l->info.ldn.security_parameter, sp->data, 16); }
    else {
        l->info.network_id.session.high = random64(); l->info.network_id.session.low = random64();
        for (int i = 0; i < 16; i += 8) { uint64_t r = random64(); memcpy(l->info.ldn.security_parameter + i, &r, 8); }
    }
    l->info.ldn.random_authentication_id = random64();
    uint32_t rc = make_node(n, &l->info.ldn.nodes[0], uc, nc->local_communication_version);
    if (rc) return CE_LDN_R_AP_CONNECTION_FAILED;
    l->info.ldn.nodes[0].node_id = 0;
    init_node_changes(n);
    reset_stations(n);
    set_state(n, CE_LDN_AP_CREATED);
    update_nodes(n);
    uint8_t ip[4]; ce_local_ip(n, ip);
    ce_log(n, "ldn: network created on %u.%u.%u.%u: local communication %016llx, scene %u, up to %u nodes", ip[0], ip[1], ip[2], ip[3],
           (unsigned long long)nc->intent.local_communication_id, nc->intent.scene_id, nc->node_count_max);
    return 0;
}
uint32_t coop_eden_ldn_create_network(coop_eden_node *n, const void *nc, const void *sc, const void *uc) {
    ce_lock(n); uint32_t r = create_net(n, nc, sc, uc, NULL); ce_unlock(n); return r;
}
uint32_t coop_eden_ldn_create_network_private(coop_eden_node *n, const void *nc, const void *sc, const void *sp, const void *uc, int count, const void *addresses) {
    (void)count; (void)addresses;
    ce_lock(n); uint32_t r = create_net(n, nc, sc, uc, sp); ce_unlock(n); return r;
}

uint32_t coop_eden_ldn_destroy_network(coop_eden_node *n) {
    ce_lock(n);
    if (!n->ldn.inited || n->ldn.state != CE_LDN_AP_CREATED) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    destroy_network(n);
    ce_unlock(n); return 0;
}

uint32_t coop_eden_ldn_set_advertise(coop_eden_node *n, const void *d, uint64_t size) {
    if (size > sizeof n->ldn.info.ldn.advertise_data) return CE_LDN_R_ADVERTISE_TOO_LARGE;
    ce_lock(n); NEED_INIT();
    if (size) memcpy(n->ldn.info.ldn.advertise_data, d, (size_t)size);
    n->ldn.info.ldn.advertise_data_size = (uint16_t)size;
    if (n->ldn.state == CE_LDN_AP_CREATED) update_nodes(n);
    ce_unlock(n); return 0;
}

static int matches(const ce_ldn_scan_filter *f, const ce_ldn_network_info *i) {
    if ((f->flag & CE_LDN_FILTER_LCID) && f->network_id.intent.local_communication_id != i->network_id.intent.local_communication_id) return 0;
    if ((f->flag & CE_LDN_FILTER_SESSION) && memcmp(&f->network_id.session, &i->network_id.session, 16)) return 0;
    if ((f->flag & CE_LDN_FILTER_NETWORK_TYPE) && f->network_type != 3 && f->network_type != i->common.network_type) return 0;
    if ((f->flag & CE_LDN_FILTER_SSID) && (f->ssid.length != i->common.ssid.length || memcmp(f->ssid.raw, i->common.ssid.raw, f->ssid.length))) return 0;
    if ((f->flag & CE_LDN_FILTER_SCENE) && f->network_id.intent.scene_id != i->network_id.intent.scene_id) return 0;
    return 1;
}

static void scan_wait(coop_eden_node *n) {
    n->ldn.nscan = 0;
    send_ldn(n, CE_LDNP_SCAN, NULL, NULL, 0);
    ce_unlock(n);
    for (int i = 0; i < 20; i++) ce_sleep(n, 50000000);
    ce_lock(n);
}
uint32_t coop_eden_ldn_scan(coop_eden_node *n, void *out, int *count, int max, const void *filter, int channel) {
    (void)channel;
    if (count) *count = 0;
    ce_lock(n); NEED_INIT();
    if (n->ldn.state != CE_LDN_STATION_OPENED && n->ldn.state != CE_LDN_AP_OPENED && n->ldn.state != CE_LDN_AP_CREATED) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    scan_wait(n);
    int k = 0;
    ce_ldn_scan_filter f; memcpy(&f, filter, sizeof f);
    for (int i = 0; i < n->ldn.nscan && k < max; i++) if (matches(&f, &n->ldn.scan[i])) memcpy((ce_ldn_network_info *)out + k++, &n->ldn.scan[i], sizeof(ce_ldn_network_info));
    if (count) *count = k;
    ce_unlock(n);
    return 0;
}

static uint32_t connect_to(coop_eden_node *n, const uint8_t host[4], const ce_ldn_user_config *uc, int version) {
    ce_ldn *l = &n->ldn;
    uint32_t rc = make_node(n, &l->self, uc, (uint16_t)version);
    if (rc) return CE_LDN_R_CONNECTION_FAILED;
    init_node_changes(n);
    l->have_host = 0;
    memcpy(l->connect_ip, host, 4);
    l->connecting = 1;
    send_ldn(n, CE_LDNP_CONNECT, host, &l->self, sizeof l->self);
    for (int i = 0; i < 300 && l->state == CE_LDN_STATION_OPENED; i++) { ce_unlock(n); ce_sleep(n, 10000000); ce_lock(n); }
    l->connecting = 0;
    if (l->state != CE_LDN_STATION_CONNECTED) {
        ce_log(n, "ldn: no answer from the host %u.%u.%u.%u to Connect", host[0], host[1], host[2], host[3]);
        send_ldn(n, CE_LDNP_DISCONNECT, host, &l->self, sizeof l->self);
        return CE_LDN_R_CONNECTION_FAILED;
    }
    ce_log(n, "ldn: connected to %u.%u.%u.%u as node %d of %u", host[0], host[1], host[2], host[3], l->info.ldn.node_count - 1, l->info.ldn.node_count);
    return 0;
}
uint32_t coop_eden_ldn_connect(coop_eden_node *n, const void *info, const void *sc, const void *uc, int version, int option) {
    (void)sc; (void)option;
    ce_lock(n); NEED_INIT();
    if (n->ldn.state != CE_LDN_STATION_OPENED) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    const ce_ldn_network_info *ni = info;
    if (!ni->ldn.node_count) { ce_unlock(n); return CE_LDN_R_INVALID_NODE_COUNT; }
    uint8_t host[4]; ip_bytes(ni->ldn.nodes[0].ipv4, host);
    n->ldn.want = 0;
    uint32_t r = connect_to(n, host, uc, version);
    ce_unlock(n); return r;
}
uint32_t coop_eden_ldn_connect_private(coop_eden_node *n, const void *nc, const void *sc, const void *sp, const void *uc, int version, int option) {
    (void)sc; (void)option;
    ce_lock(n); NEED_INIT();
    if (n->ldn.state != CE_LDN_STATION_OPENED) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    const ce_ldn_network_config *c = nc; const ce_ldn_security_parameter *p = sp;
    scan_wait(n);
    int at = -1;
    for (int i = 0; i < n->ldn.nscan; i++)
        if (!memcmp(&n->ldn.scan[i].network_id.session, &p->session_id, 16) && n->ldn.scan[i].network_id.intent.local_communication_id == c->intent.local_communication_id) at = i;
    if (at < 0) { ce_log(n, "ldn: ConnectPrivate: no network of the session in the room"); ce_unlock(n); return CE_LDN_R_CONNECTION_FAILED; }
    uint8_t host[4]; ip_bytes(n->ldn.scan[at].ldn.nodes[0].ipv4, host);
    memcpy(n->ldn.want_session, &p->session_id, 16); n->ldn.want = 1;
    uint32_t r = connect_to(n, host, uc, version);
    n->ldn.want = 0;
    ce_unlock(n); return r;
}

uint32_t coop_eden_ldn_disconnect(coop_eden_node *n) {
    ce_lock(n); NEED_INIT();
    if (n->ldn.state != CE_LDN_STATION_CONNECTED) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    disconnect_station(n);
    ce_unlock(n); return 0;
}

uint32_t coop_eden_ldn_network_info(coop_eden_node *n, void *out) {
    ce_lock(n);
    if (!n->ldn.inited || (n->ldn.state != CE_LDN_AP_CREATED && n->ldn.state != CE_LDN_STATION_CONNECTED)) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    memcpy(out, &n->ldn.info, sizeof n->ldn.info);
    memset(n->ldn.changes, 0, sizeof n->ldn.changes);
    ce_unlock(n); return 0;
}

uint32_t coop_eden_ldn_ipv4(coop_eden_node *n, uint32_t *a, uint32_t *m) {
    uint8_t ip[4];
    ce_lock(n); int ok = ce_local_ip(n, ip); ce_unlock(n);
    if (!ok) { if (a) *a = 0; if (m) *m = 0; return CE_LDN_R_NO_IP_ADDRESS; }
    if (a) *a = ip_host(ip);
    if (m) *m = 0xFFFFFF00u;
    return 0;
}

uint32_t coop_eden_ldn_network_config(coop_eden_node *n, void *out) {
    ce_lock(n);
    if (!n->ldn.inited || (n->ldn.state != CE_LDN_AP_CREATED && n->ldn.state != CE_LDN_STATION_CONNECTED)) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    ce_ldn_network_config c; memset(&c, 0, sizeof c);
    c.intent = n->ldn.info.network_id.intent; c.channel = n->ldn.info.common.channel; c.node_count_max = n->ldn.info.ldn.node_count_max;
    c.local_communication_version = (uint16_t)n->ldn.info.ldn.nodes[0].local_communication_version;
    memcpy(out, &c, sizeof c);
    ce_unlock(n); return 0;
}

uint32_t coop_eden_ldn_security_parameter(coop_eden_node *n, void *out) {
    ce_lock(n);
    if (!n->ldn.inited || (n->ldn.state != CE_LDN_AP_CREATED && n->ldn.state != CE_LDN_STATION_CONNECTED)) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    ce_ldn_security_parameter p; memcpy(p.data, n->ldn.info.ldn.security_parameter, 16); p.session_id = n->ldn.info.network_id.session;
    memcpy(out, &p, sizeof p);
    ce_unlock(n); return 0;
}

int coop_eden_ldn_disconnect_reason(coop_eden_node *n) { ce_lock(n); int r = n->ldn.reason; ce_unlock(n); return r; }

uint32_t coop_eden_ldn_set_accept_policy(coop_eden_node *n, int policy) {
    if (policy < CE_LDN_POLICY_ACCEPT_ALL || policy > CE_LDN_POLICY_WHITELIST) return CE_LDN_R_BAD_INPUT;
    ce_lock(n); NEED_INIT();
    n->ldn.info.ldn.station_accept_policy = (uint8_t)policy;
    if (n->ldn.state == CE_LDN_AP_CREATED) update_nodes(n);
    ce_unlock(n); return 0;
}
uint32_t coop_eden_ldn_add_accept_filter(coop_eden_node *n, const uint8_t mac[6]) {
    if (!mac) return CE_LDN_R_BAD_INPUT;
    ce_lock(n); NEED_INIT();
    if (n->ldn.nfilter < 32) memcpy(n->ldn.filter[n->ldn.nfilter++].raw, mac, 6);
    ce_unlock(n); return 0;
}
uint32_t coop_eden_ldn_reject(coop_eden_node *n, uint32_t address) {
    ce_lock(n);
    if (!n->ldn.inited || n->ldn.state != CE_LDN_AP_CREATED) { ce_unlock(n); return CE_LDN_R_BAD_STATE; }
    uint8_t ip[4]; ip_bytes(address, ip);
    send_ldn(n, CE_LDNP_DESTROY_NETWORK, ip, NULL, 0);
    drop_client(n, ip);
    update_nodes(n);
    ce_unlock(n); return 0;
}
