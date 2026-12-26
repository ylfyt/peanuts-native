// Loopback test for persistent Eden lobby + AF_UNIX bridge to :game IPC client (Phase 5).
#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif
#include "../eden_host.h"
#include "../eden_lobby.h"
#include "../coop_eden_api.h"
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

static uint64_t mnow(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000 + (uint64_t)t.tv_nsec / 1000000;
}

static atomic_int g_cb_count;
static void on_cb(void *u, uint64_t ver) {
    (void)u; (void)ver;
    atomic_fetch_add(&g_cb_count, 1);
}

typedef struct {
    uint16_t port;
    uint64_t gen;
    int result;
} ping_arg_t;

static void *ping_worker(void *arg) {
    ping_arg_t *pa = arg;
    pa->result = eden_lobby_ping("127.0.0.1", pa->port, 2500, pa->gen);
    return NULL;
}

int main(void) {
    char err[128] = {0};
    eden_host *srv = eden_host_create("LobbyHost's room", 0, 8, "secretpw", err, sizeof err);
    assert(srv != NULL);
    uint16_t port = eden_host_port(srv);
    assert(port > 0);
    char join_spec[64], ipc_name[64], ipc_env[80];
    snprintf(join_spec, sizeof join_spec, "127.0.0.1:%u", port);
    snprintf(ipc_name, sizeof ipc_name, "peanuts-eden-test-%ld", (long)getpid());
    snprintf(ipc_env, sizeof ipc_env, "ipc:%s", ipc_name);

    // 1. Start host client joining the standalone eden_host server over loopback
    setenv("DM_EDEN_ROOM", join_spec, 1);
    setenv("DM_EDEN_NICK", "LobbyHost", 1);
    setenv("DM_EDEN_PASS", "secretpw", 1);
    coop_eden_hooks hh = {0};
    coop_eden_node *host = coop_eden_env_node(&hh);
    assert(host != NULL);
    assert(coop_eden_ldn_initialize(host) == 0);
    for (uint64_t dl = mnow() + 3000; coop_eden_ldn_ipv4(host, &(uint32_t){0}, &(uint32_t){0}) != 0 && mnow() < dl;) {
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    uint32_t hip = 0, hmask = 0;
    assert(coop_eden_ldn_ipv4(host, &hip, &hmask) == 0);
    assert(coop_eden_ldn_open_ap(host) == 0);
    uint8_t netcfg[0x20] = {0}, sec[0x44] = {0}, usr[0x30] = {0};
    // local_communication_id = 0x0100000000001234, node_count_max = 4, version = 1
    uint64_t lcid = 0x0100000000001234ull;
    memcpy(netcfg, &lcid, 8);
    netcfg[0x12] = 4;
    netcfg[0x14] = 1;
    memcpy(usr, "LobbyHost", 9);
    assert(coop_eden_ldn_create_network(host, netcfg, sec, usr) == 0);

    eden_lobby *l = eden_lobby_create(on_cb, NULL);
    assert(l != NULL);
    eden_lobby_snapshot_t *snap = malloc(sizeof *snap);
    assert(snap != NULL);
    eden_lobby_snapshot(l, snap);
    assert(snap->state == EDEN_LOBBY_OFF && snap->rtt_ms == -1);

    // 2. Wrong password fails cleanly (EDEN_LOBBY_FAILED, not spinning forever)
    assert(eden_lobby_connect(l, "127.0.0.1", port, "LobbyGuest", "wrongpw", ipc_name) == 0);
    eden_lobby_snapshot(l, snap);
    assert(snap->rtt_ms == -1);
    for (uint64_t dl = mnow() + 3000; mnow() < dl;) {
        eden_lobby_snapshot(l, snap);
        if (snap->state == EDEN_LOBBY_FAILED) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    assert(snap->state == EDEN_LOBBY_FAILED);
    assert(snap->rtt_ms == -1);
    assert(strstr(snap->error, "Wrong") != NULL);

    // 3. Connect with valid password -> CONNECTED + members + chat + SetGameInfo
    assert(eden_lobby_connect(l, "127.0.0.1", port, "LobbyGuest", "secretpw", ipc_name) == 0);
    for (uint64_t dl = mnow() + 3000; mnow() < dl;) {
        eden_lobby_snapshot(l, snap);
        if (snap->state == EDEN_LOBBY_CONNECTED && snap->nmembers >= 2) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    assert(snap->state == EDEN_LOBBY_CONNECTED);
    assert(snap->nmembers == 2);
    assert(strcmp(snap->room_name, "LobbyHost's room") == 0);
    assert(atomic_load(&g_cb_count) > 0);

    assert(eden_lobby_send_chat(l, "hello from lobby") == 0);
    eden_lobby_set_game(l, "Super Mario 3D World", 0x010028600EBDA000ull, "2.0.0");
    for (uint64_t dl = mnow() + 3000; mnow() < dl;) {
        eden_lobby_snapshot(l, snap);
        int found_game = 0;
        for (int i = 0; i < snap->nmembers; i++) {
            if (!strcmp(snap->members[i].nick, "LobbyGuest")
                    && !strcmp(snap->members[i].game_name, "Super Mario 3D World")
                    && !strcmp(snap->members[i].game_version, "2.0.0")) {
                found_game = 1;
            }
        }
        if (found_game) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    int found_chat = 0, found_game = 0;
    for (int i = 0; i < snap->nchat; i++) {
        if (!snap->chat[i].is_system && !strcmp(snap->chat[i].sender, "LobbyGuest")
                && !strcmp(snap->chat[i].text, "hello from lobby") && snap->chat[i].ts_sec > 0) {
            found_chat = 1;
        }
    }
    for (int i = 0; i < snap->nmembers; i++) {
        if (!strcmp(snap->members[i].nick, "LobbyGuest")
                && snap->members[i].game_id == 0x010028600EBDA000ull
                && !strcmp(snap->members[i].game_version, "2.0.0")) found_game = 1;
    }
    assert(found_chat && found_game);

    // Live RTT populates >= 1 after real ACK and does not bump snap.version across steady-ping ticks
    for (uint64_t dl = mnow() + 2500; mnow() < dl;) {
        eden_lobby_snapshot(l, snap);
        if (snap->rtt_ms >= 1) break;
        struct timespec ts = {0, 20000000};
        nanosleep(&ts, NULL);
    }
    assert(snap->rtt_ms >= 1);
    uint64_t steady_ver = snap->version;
    int steady_rtt = snap->rtt_ms;
    int steady_cb = atomic_load(&g_cb_count);
    for (uint64_t dl = mnow() + 2200; mnow() < dl;) {
        struct timespec ts = {0, 20000000};
        nanosleep(&ts, NULL);
    }
    eden_lobby_snapshot(l, snap);
    assert(snap->version == steady_ver);
    assert(snap->rtt_ms >= 1);
    if (snap->rtt_ms == steady_rtt) assert(atomic_load(&g_cb_count) == steady_cb);

    // 4. Attach :game IPC client (DM_EDEN_ROOM=ipc:...) and verify LDN Scan discovers host network
    setenv("DM_EDEN_ROOM", ipc_env, 1);
    unsetenv("DM_EDEN_NICK");
    unsetenv("DM_EDEN_PASS");
    coop_eden_hooks gh = {0};
    coop_eden_node *game = coop_eden_env_node(&gh);
    assert(game != NULL);
    for (uint64_t dl = mnow() + 3000; mnow() < dl;) {
        uint32_t gip = 0, gmask = 0;
        if (coop_eden_ldn_ipv4(game, &gip, &gmask) == 0 && gip != 0) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    uint32_t gip = 0, gmask = 0;
    assert(coop_eden_ldn_ipv4(game, &gip, &gmask) == 0 && gip != 0);
    assert(coop_eden_ldn_initialize(game) == 0);
    assert(coop_eden_ldn_open_station(game) == 0);
    uint8_t filter[0x60] = {0};
    int count = 0;
    uint8_t scan_out[16 * 0x480];
    assert(coop_eden_ldn_scan(game, scan_out, &count, 16, filter, 0) == 0);
    assert(count == 1);

    // 5. Destroy :game client and re-attach a second :game client while persistent lobby stays connected
    coop_eden_destroy(game);
    eden_lobby_snapshot(l, snap);
    assert(snap->state == EDEN_LOBBY_CONNECTED);
    eden_lobby_set_game(l, "", 0, "");

    coop_eden_node *game2 = coop_eden_env_node(&gh);
    assert(game2 != NULL);
    for (uint64_t dl = mnow() + 3000; mnow() < dl;) {
        uint32_t g2 = 0, m2 = 0;
        if (coop_eden_ldn_ipv4(game2, &g2, &m2) == 0 && g2 == gip) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    uint32_t g2 = 0, m2 = 0;
    assert(coop_eden_ldn_ipv4(game2, &g2, &m2) == 0 && g2 == gip);

    // 5b. Manual disconnect followed by reconnect re-attaches :game promptly
    eden_lobby_disconnect(l);
    for (uint64_t dl = mnow() + 2000; mnow() < dl;) {
        uint32_t tip = 0, tmask = 0;
        if (coop_eden_ldn_ipv4(game2, &tip, &tmask) != 0) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    assert(coop_eden_ldn_ipv4(game2, &g2, &m2) != 0);

    uint64_t rt0 = mnow();
    assert(eden_lobby_connect(l, "127.0.0.1", port, "LobbyGuest", "secretpw", ipc_name) == 0);
    for (uint64_t dl = rt0 + 2000; mnow() < dl;) {
        eden_lobby_snapshot(l, snap);
        uint32_t tip = 0, tmask = 0;
        if (snap->state == EDEN_LOBBY_CONNECTED && coop_eden_ldn_ipv4(game2, &tip, &tmask) == 0 && tip != 0) {
            g2 = tip;
            break;
        }
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    assert(snap->state == EDEN_LOBBY_CONNECTED && g2 != 0 && (mnow() - rt0) < 2000);
    coop_eden_destroy(game2);

    // 5c. Fatal refusal over IPC (CE_ID_HOST_KICKED) uses 500 ms backoff (not 10 s);
    // tested via a local AF_UNIX listener because eden_host ignores kick/close on loopback.
    char ripc_name[64], ripc_env[80];
    snprintf(ripc_name, sizeof ripc_name, "peanuts-eden-refuse-%ld", (long)getpid());
    snprintf(ripc_env, sizeof ripc_env, "ipc:%s", ripc_name);
    int lfd = ce_ipc_listen(ripc_name);
    assert(lfd >= 0);
    setenv("DM_EDEN_ROOM", ripc_env, 1);
    coop_eden_node *game3 = coop_eden_env_node(&gh);
    assert(game3 != NULL);
    int cfd = -1;
    for (uint64_t dl = mnow() + 2000; cfd < 0 && mnow() < dl;) {
        cfd = ce_ipc_accept(lfd);
        if (cfd < 0) { struct timespec ts = {0, 10000000}; nanosleep(&ts, NULL); }
    }
    assert(cfd >= 0);
    uint8_t jpkt[5] = {CE_ID_JOIN_SUCCESS, 192, 168, 1, 5};
    assert(ce_ipc_send_frame(cfd, jpkt, sizeof jpkt) == 0);
    for (uint64_t dl = mnow() + 2000; mnow() < dl;) {
        uint32_t tip = 0, tmask = 0;
        if (coop_eden_ldn_ipv4(game3, &tip, &tmask) == 0 && tip != 0) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    assert(coop_eden_ldn_ipv4(game3, &g2, &m2) == 0 && g2 != 0);

    uint64_t refuse_t0 = mnow();
    uint8_t kpkt[1] = {CE_ID_HOST_KICKED};
    assert(ce_ipc_send_frame(cfd, kpkt, sizeof kpkt) == 0);
    for (uint64_t dl = refuse_t0 + 2000; mnow() < dl;) {
        uint32_t tip = 0, tmask = 0;
        if (coop_eden_ldn_ipv4(game3, &tip, &tmask) != 0) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    assert(coop_eden_ldn_ipv4(game3, &g2, &m2) != 0);
    close(cfd);

    int cfd2 = -1;
    for (uint64_t dl = refuse_t0 + 2000; cfd2 < 0 && mnow() < dl;) {
        cfd2 = ce_ipc_accept(lfd);
        if (cfd2 < 0) { struct timespec ts = {0, 10000000}; nanosleep(&ts, NULL); }
    }
    uint64_t refuse_ms = mnow() - refuse_t0;
    assert(cfd2 >= 0 && refuse_ms >= 400 && refuse_ms < 2000);
    close(cfd2);
    close(lfd);
    coop_eden_destroy(game3);

    eden_lobby_disconnect(l);
    eden_lobby_snapshot(l, snap);
    assert(snap->state == EDEN_LOBBY_OFF && snap->rtt_ms == -1);

    // 6. ENet UDP ping checks (before shutting down host): live server, no join/chat spam, invalid, unreachable, stale gen, cancel
    eden_lobby_ping_set_gen(1);
    int prtt = eden_lobby_ping("127.0.0.1", port, 2000, 1);
    assert(prtt >= 1 && prtt < 2000);
    assert(eden_lobby_ping("localhost", port, 2000, 1) >= 1);
    assert(eden_lobby_ping("0.0.0.0", port, 500, 1) == -1);
    assert(eden_lobby_ping("bad host!", port, 500, 1) == -1);
    assert(eden_lobby_ping("", port, 500, 1) == -1);
    assert(eden_lobby_ping("127.0.0.1", port, 500, 0) == -1);

    // Ensure ping did not join the room or spam chat (verify with a fresh lobby connect + monotonic version)
    eden_lobby_snapshot(l, snap);
    uint64_t ver_before = snap->version;
    assert(eden_lobby_connect(l, "127.0.0.1", port, "LobbyCheck", "secretpw", "") == 0);
    for (uint64_t dl = mnow() + 3000; mnow() < dl;) {
        eden_lobby_snapshot(l, snap);
        if (snap->state == EDEN_LOBBY_CONNECTED && snap->nmembers >= 2) break;
        struct timespec ts = {0, 10000000};
        nanosleep(&ts, NULL);
    }
    eden_lobby_snapshot(l, snap);
    assert(snap->state == EDEN_LOBBY_CONNECTED);
    assert(snap->version > ver_before);
    assert(snap->nmembers == 2);
    int found_check = 0;
    for (int i = 0; i < snap->nmembers; i++) {
        if (!strcmp(snap->members[i].nick, "LobbyCheck")) found_check = 1;
    }
    assert(found_check);
    for (int i = 0; i < snap->nchat; i++) {
        assert(strstr(snap->chat[i].text, "LobbyCheck") != NULL);
    }
    eden_lobby_disconnect(l);

    uint16_t dead_port = (uint16_t)(port == 65000 ? 65001 : port + 1);
    assert(eden_lobby_ping("127.0.0.1", dead_port, 300, 1) == -1);

    ping_arg_t pa = {dead_port, 2, 0};
    eden_lobby_ping_set_gen(2);
    uint64_t ct0 = mnow();
    pthread_t pt;
    assert(pthread_create(&pt, NULL, ping_worker, &pa) == 0);
    struct timespec cts = {0, 80000000};
    nanosleep(&cts, NULL);
    eden_lobby_ping_set_gen(3);
    pthread_join(pt, NULL);
    uint64_t celapsed = mnow() - ct0;
    assert(pa.result == -1 && celapsed < 1000);

    free(snap);
    eden_lobby_destroy(l);
    coop_eden_destroy(host);
    eden_host_destroy(srv);
    printf("OK: t_eden_lobby all assertions passed (ping=%dms, cancel=%llums)\n", prtt, (unsigned long long)celapsed);
    return 0;
}
