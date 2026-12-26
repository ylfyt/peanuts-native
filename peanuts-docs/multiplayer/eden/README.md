# Eden Room: side-by-side ENet multiplayer

Eden Room lets a Peanuts Native Android device join an [Eden](https://git.eden-emu.dev/eden-emu/eden)-compatible multiplayer room (network version 1, ENet over UDP, default port `24872`) to play local-wireless (`nn::ldn`) games with Eden PC or other Peanuts devices over LAN, Tailscale/VPN, or public rooms.

Off by default. Peanuts Local (`engine/peanuts/coop/` and `app/src/main/java/dev/peanuts/local/`) is untouched and stays independent. Licence for `engine/peanuts/coop_eden/`: GPL-3.0-or-later (`third_party/enet/` is MIT). Initial C room/LDN/UDP port adapted from PR #1210 by `blocker-3`.

## How it works

```
Library / EdenLobbyActivity (main process)
  └─ EdenRoomService (exported="false", stopWithTask="true"; zero notification in Join mode, ongoing notification while hosting)
       ├─ libnxeden.so (eden_lobby.c + vendored ENet) ── UDP ──► Eden Room Server
       └─ abstract AF_UNIX bridge (SO_PEERCRED uid-checked)
            ▲
            │ DM_EDEN_ROOM=ipc:<socket>
            ▼
GameActivity (:game process)
  ├─ EdenInGameOverlay ── Messenger IPC ──► EdenRoomService (SetGameInfo, Overlay, EdenRoomTab)
  └─ libnxhost.so (hle_coop.c → engine/peanuts/coop_eden/) ── nn::ldn + virtual BSD UDP
```

- **Persistent session:** `EdenRoomService` holds the single ENet room connection across game launch and exit. Exiting a game detaches the `:game` bridge without dropping the room; closing the app tears down the service.

## Screens

| Screen | Entry / Host | What it shows |
|---|---|---|
| **Library button** | `MainActivity` (`EdenRoom.headerButton`) | Opens `EdenLobbyActivity` and shows a live status badge (`2/8`, `…`, `!`) while connected |
| **Hub** | `EdenLobbyActivity` | Responsive dashboard (max `760 dp` on tablets) with header shared Username pill (`Edit Username` sheet), **Browse Public** and **Direct Connect** action tiles (Direct Connect opens a `Sheet` with Host/Port/Password/Ping + inline loading/error), and `Recent rooms` (`files/eden/recents.txt`, cap 10, `isPublic` chip, 1-tap rejoin, Edit, Remove) |
| **Public rooms** | `EdenLobbyActivity` | On-demand full-height list from an editable `https://` lobby URL (default `https://api.ynet-fun.xyz/lobby`), search + `Open` / `Not full` filters, session cache, and unified confirm modal (Username, conditional Password, auto-ping + `Re-ping`, inline Connect loading) |
| **Lobby** | `EdenLobbyActivity` | Room name, player count chip, 1-tap `ic_close` Disconnect, live Players list (`Game (X.Y.Z)`), and live Chat (`[HH:mm]`) with Send bar; Back returns to Library while staying connected |
| **In-game** | `GameActivity` | Built-in Overlay `"Room"` item (`IconSpan.ROOM`) and SidePanel `Players` tab with `[ Local | Room ]` sub-tab (`EdenRoomTab`: Players, Chat, Send, Disconnect) |

## Code map

| Area | Files |
|---|---|
| Native client & LDN/UDP | `engine/peanuts/coop_eden/{coop_eden_api.h,coop_eden.h,coop_ldn.c,coop_vnet.c,eden_room.c,eden_wire.c}` |
| Persistent lobby, host server & JNI (`libnxeden.so`) | `engine/peanuts/coop_eden/{eden_host.h,eden_host.c,eden_lobby.h,eden_lobby.c,eden_lobby_jni.c}` |
| Host dispatch (side-by-side with Local) | `engine/host/hle_coop.{h,c}`, `engine/host/hle_net.c`, `engine/host/hle_offline.c`, `engine/peanuts/peanuts_local.c` |
| Vendored ENet | `third_party/enet/` (listed in `third_party/README.md` and `app/NOTICE.md`) |
| Android launcher, service & UI | `app/src/main/java/dev/peanuts/eden/*` (`EdenRoom`, `EdenRoomConfig`, `EdenHostConfig`, `EdenRoomService`, `EdenLobbyActivity`, `EdenLobbyState`, `EdenLobbyNative`, `EdenInGameOverlay`, `EdenRoomTab`, `EdenPublicRoom`, `EdenPublicLobbyFetch`, `EdenRecentRooms`) |
| Launcher / overlay / menu hooks | `dev.peanuts.play.PlayMode`, `MainActivity`, `GameActivity`, `ModsPanel`, `BottomPanel`, `GamePage`, `Hud`, `HudSettings`, `IconSpan`, `Overlay`, `nxlaunch.c` |
| Tests | `tests/test_eden.py`, `app/src/jvmtest/java/dev/peanuts/eden/*`, `engine/host/tests/t_eden_dispatch.c`, `engine/peanuts/coop_eden/tests/{t_eden_host.c,t_coop_eden.c,t_eden_lobby.c}` |

## Contracts

1. **Untouched boundaries:** Do not modify `engine/peanuts/coop/`, `app/src/main/java/dev/peanuts/local/`, `app/src/main/java/dev/peanuts/ingame/PlayersTab.java`, `SidePanel.java`, or `Rail.java`.
2. **Off by default & `PlayMode` ownership:** Only `PlayMode` emits `DM_EDEN_ROOM`, `DM_EDEN_NICK`, `DM_EDEN_PASS`, and `DM_UID`. When `DM_EDEN_ROOM` is unset, `hle_coop.c` behaves identically to upstream. Peanuts Local armed for a title takes precedence unless Eden is connected.
3. **Privacy & security:**
   - `app/src/main/cpp/nxlaunch.c` redacts `DM_EDEN_PASS` from run logs as `(hidden)`.
   - `app/src/main/res/xml/data_extraction_rules.xml` excludes `<exclude domain="file" path="eden" />` from both `<cloud-backup>` and `<device-transfer>`.
   - The `AF_UNIX` bridge verifies peer UID via `SO_PEERCRED`.
   - Eden's UDP protocol is unencrypted; users are warned not to reuse passwords.
4. **Public lobby & ping safety:**
   - Lobby fetch is strictly on-demand, `https://` only, `1 MB` response cap, max 3 redirects, parsed defensively via `dev.peanuts.ctl.Json`.
   - Pre-join ENet ping (`eden_lobby_ping`) uses an isolated ephemeral `ENetHost`, disconnects immediately on `ENET_EVENT_TYPE_CONNECT` without sending `CE_ID_JOIN_REQUEST` (zero join/leave chat spam; works on locked rooms), and cancels cleanly via atomic `PING_GEN`.
5. **Minimal overlay preset:** `Hud.java` hides `"Room"` when the overlay preset is `"minimal"`.
6. **Build flags:** `NX_COOP_EDEN` defaults to `ON` in `app/host/CMakeLists.txt`. `eden_host.c` is linked into `libnxeden.so` only (never into `libnxhost.so`).

## Verification

- **Python + JVM + wiring:** `python3 -m unittest tests/test_eden.py packer/tests/test_android_hud.py packer/tests/test_docs.py tests/test_local_players.py tests/test_local_room_state.py tests/test_dialogs.py tests/test_ingame_menus.py`
- **Native C tests (ASan/UBSan):** `engine/host/tests/t_eden_dispatch.c`, `engine/peanuts/coop_eden/tests/t_coop_eden.c`, and `engine/peanuts/coop_eden/tests/t_eden_lobby.c` (compiled against vendored `third_party/zstd/zstddeclib.c` and `third_party/enet/*.c`).
- **Side-by-side test APK:** `./gradlew apk -PnxApp=peanuts -PnxGenericHost=true -PnxAppId=eden -PnxLabel="Peanuts Eden" -PnxVersion=0.2.3-eden.1 -PnxPackEngine=fake` (drop `-PnxPackEngine=fake` for a real-engine release build)

## Known limitations

- **Silent chat drops on some public rooms:** Eden's protocol never echoes a sender's own `IdChatMessage` back and has no rejection packet, so sent messages always display locally even if a public server silently drops guest chat. Verified working on self-hosted Eden rooms and other public rooms.
- **Empty `IdJoinRequest.token`:** `eden_lobby.c` sends `""` (matching Eden PC's `src/yuzu/multiplayer/lobby.cpp`). `api.ynet-fun.xyz` does not issue real external JWTs (`/jwt/internal` returns a dummy string, `/jwt/external/<guid>` returns an empty body), so no web-token UI is included.

## Fork & release workflow

- **Branches:**
  - `main`: pure mirror of upstream `igawa6/peanuts-native` (sync only, never commit here).
  - `peanuts-eden`: default branch on the fork; holds the latest verified Eden line and CI release workflow.
  - `feat/eden-*` (e.g. `feat/eden-0.2.4`): upgrade/feature branches created from `peanuts-eden` (older branches stay as backups).
- **Upstream sync (zero force-push):** Sync `main` with upstream → create `feat/eden-0.x.y` from `peanuts-eden` → `git merge main` → resolve hook conflicts & commit → add any Eden changes in separate commits → run tests & verify build → `git checkout peanuts-eden` → `git merge --ff-only feat/eden-0.x.y`.
- **Versioning & branding:** Build with `-PnxApp=peanuts -PnxGenericHost=true -PnxAppId=eden -PnxLabel="Peanuts Eden" -PnxVersion=0.x.y-eden.<n>` (`applicationId` `dev.nxnative.android.eden`) and tag releases as `v0.x.y-eden.<n>` (e.g. `v0.2.3-eden.1`).

---

## TODO

- [x] **Eden Room Hub & `Sheet` Modals:** Replace the form-first Connect screen with a responsive phone/tablet dashboard (Browse Public, Direct Connect `Sheet`, shared Username pill, Recent rooms front and center, ready for Host Room). See [hub-plan.md](hub-plan.md).
- [x] **Host Eden Room on Android:** Private Wi-Fi/VPN host server in `EdenRoomService` (`eden_host.{h,c}`), loopback self-join, foreground hosting notification with Recents swipe-away shutdown, and kick/ban controls. See [host-plan.md](host-plan.md).
- [ ] **QoL, Reliability & Native Tests:** Easier room sharing (7/10-char room codes, invite links, strict Paste, Share sheet: **done**; LAN mDNS pending), live in-room ping, in-game 1-tap `Reconnect`, Public rooms `"My games"` filter & sort (**done**), pinned/favorite rooms, and remaining native C tests wired into `tests/test_eden.py`. See [qol-plan.md](qol-plan.md).
- [ ] **GitHub Actions APK Release:** Launcher icon (`ic_peanut_happy.xml`, `ic_peanut_happy_mono.xml`) is done; add `.github/workflows/build-eden.yml` on `peanuts-eden` (`workflow_dispatch` + `v*-eden.*` tags) to build the real-engine signed APK (`packer/android/build.sh` stage cached on `ubuntu-24.04` with `zsh`, .NET 10 SDK, NDK, Rust, and `fontTools`; signing via `NX_SIGN_STORE` / `NX_SIGN_ALIAS` / `NX_SIGN_PASS` secrets; `-PnxApp=peanuts -PnxRelease=true -PnxAppId=eden -PnxLabel="Peanuts Eden"`; `check-min-api.py`, `test_android_api31.py`, `check-apk-holes.py`).
