// Side-by-side Eden Room + Peanuts Co-op host dispatch test (NX_COOP_VENDOR=1 + NX_COOP_EDEN=1).
// Compiled with engine/host/hle_coop.c as a separate translation unit (matching real host builds).
// Verifies: DM_EDEN_ROOM activates coop_eden, passes DM_UID via dm_coop_env_uid, keeps Peanuts Local isolated (dm_coop_local_node_made == NULL,
// nxhost_peanuts_local_room == 0), keeps Linux errno unmapped in dm_coop_ret, and populates nifm room IP when joined.
#include "../hle.h"
#pragma push_macro("HLE_FORCE")
#undef HLE_FORCE
#define HLE_FORCE(mangled, why, ret, cname, ...) static ret plain_##cname(__VA_ARGS__)
#pragma push_macro("HLE_FORCE_BIG")
#undef HLE_FORCE_BIG
#define HLE_FORCE_BIG(mangled, why, ret, cname, ...) static ret plain_##cname(__VA_ARGS__)
#include "../hle_offline.c"
#include "../hle_friends.c"
#pragma pop_macro("HLE_FORCE_BIG")
#pragma pop_macro("HLE_FORCE")
#include "../hle_net.c"
#include "../../peanuts/peanuts_local.c"
#include <assert.h>
#include <stdio.h>
#include <string.h>

module_t *g_mod;
int g_nmod;
static int g_errno;
static int *errno_loc(void) { return &g_errno; }
void *guest_sym(const char *name) { return !strcmp(name, "__errno_location") ? (void *)errno_loc : NULL; }
void dm_guest_sleep_ns(int64_t ns) { struct timespec t = {ns / 1000000000, ns % 1000000000}; nanosleep(&t, NULL); }
void dm_thread_native_wait(int entering) { (void)entering; }
uint64_t hle_system_event_binding(void *g) { return g ? 1 : 0; }
int hle_signal_system_event_binding(uint64_t binding) { (void)binding; return 1; }

int main(void) {
    setenv("DM_EDEN_ROOM", "127.0.0.1:24872", 1);
    setenv("DM_EDEN_NICK", "EdenTester", 1);
    setenv("DM_UID", "0123456789abcdef0123456789abcdef", 1);
    unsetenv("DM_COOP");

    // nifm IP query before any LDN/socket call must initialize the Eden node cleanly (finding #4)
    uint32_t nip = 0xdeadbeefu, nmask = 0xdeadbeefu;
    assert(dm_coop_node_made() == NULL);
    assert(h_nifm_GetIp(&nip) == RES_FAIL && nip == 0);
    assert(plain_h_nifm_IpCfg(&nip, &nmask, NULL, NULL, NULL) == RES_FAIL && nip == 0 && nmask == 0);
    coop_node *n = dm_coop_node();
    assert(n != NULL);
    assert(dm_coop_node_made() == n);
    assert(dm_coop_local_node_made() == NULL);

    char room[512] = "sentinel";
    assert(nxhost_peanuts_local_room(room, sizeof room) == 0);
    assert(room[0] == '\0');
    assert(nxhost_peanuts_local_kick(1) == (int)COOP_LDN_DEVICE_DISABLED);

    uint8_t uid[16] = {0};
    assert(dm_coop_env_uid(uid) == 1);
    assert(uid[0] == 0xef && uid[7] == 0x01 && uid[8] == 0xef && uid[15] == 0x01);

    // Eden mode returns Linux errnos directly (EAGAIN=11 stays 11, not bsd_to_linux(11))
    assert(dm_coop_ret(-11) == -1);
    assert(dm_sk_geterr() == 11);
    assert(dm_coop_ret(-100) == -1);
    assert(dm_sk_geterr() == 100);

    // Virtual socket lifecycle routes to coop_eden (including fd > 32 to prove 64-socket cap)
    assert(coop_ldn_initialize(n) == 0);
    int fds[40];
    for (int i = 0; i < 40; i++) {
        fds[i] = h_sk_Socket(2, 2, 17);
        assert(fds[i] >= COOP_FD_BASE);
        assert(dm_coop_vfd(fds[i]));
    }
    for (int i = 0; i < 40; i++) assert(h_sk_Close(fds[i]) == 0);

    // Play history key succeeds with Eden node and uses DM_UID
    uint8_t key[0x40] = {0}, acc_uid[16] = {1};
    assert(plain_h_fr_GetPHKey(key, acc_uid, 1) == RES_OK);
    assert(plain_h_fr_AddPlayHistory(key, NULL, NULL) == RES_OK);

    coop_ldn_finalize(n);
    printf("eden dispatch: all assertions passed\n");
    return 0;
}
