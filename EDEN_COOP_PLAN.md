# Plan: Side-by-Side Eden Room Multiplayer in `peanuts-native`

- **Branch:** `feat/eden-coop` (branched from `main` at `a5ff1590`)
- **Reference source:** Local branch `pr-1210-coop-eden` (`e6a5bf71`)

---

## 1. Goals & Constraints

- **Add Eden Room multiplayer (v1: Join only; Host deferred to next phase)** over ENet UDP (`24872`) compatible with Eden (Desktop & Android).
- **Support all network paths (no IP range blocking):**
  - Accept **any valid unicast IPv4 address** (LAN, Tailscale `100.64.0.0/10`, WireGuard, ZeroTier, public internet IPs) and **domain names** (e.g., `play.example.com`), resolved asynchronously on the native ENet network thread so it never triggers Android's `NetworkOnMainThreadException`.
  - No `DM_EDEN_INTERNET` gate or Tailscale block — only reject unusable addresses (`0.0.0.0`, `255.255.255.255`, multicast `224.0.0.0/4`).
- **Hard constraint — Strictly additive new feature (zero replacement of Peanuts Local):**
  - Keep `dm/peanuts/coop/` and `dev/peanuts/local/` **100% untouched** (zero edits).
  - **Peanuts Local** tile, Play Together (`Host a room` / `Join a room`), room codes, mDNS discovery, and `LocalStart` stay completely intact.
  - **Eden Room** is a separate, opt-in feature (off by default). When `Off`, runtime behavior, `nn::ldn`, `nn::socket`, `nn::nifm`, and Peanuts Local remain 100% identical to stock `v0.2.1`.
  - **Explicit launch precedence:** Even if Eden Room is active globally, explicitly starting from **Peanuts Local → Play Together → Start game** (a fresh, matching-`titleId` armed `files/local/armed`) still uses **Peanuts Local** for that launch.

---

## 2. High-Level Architecture

```mermaid
flowchart TD
    UI["Android Launcher (PlayMode.java)"]
    UI -->|"Eden Room = Off<br/>OR fresh matching Peanuts Local armed"| PL["LocalStart.java (Peanuts Local - untouched)<br/>DM_COOP=auto / join:..."]
    UI -->|"Eden Room = Join (files/eden/room.txt)<br/>(and not armed via Peanuts Local)"| ED["EdenRoom.java (New feature)<br/>DM_EDEN_ROOM=&lt;ip|domain&gt;[:port]<br/>DM_EDEN_NICK / DM_EDEN_PASS / DM_UID"]

    PL --> HLE["dm/host/hle_coop.c (Dispatch Layer)"]
    ED --> HLE

    HLE -->|"default (DM_COOP)"| COOP["dm/peanuts/coop/<br/>(Peanuts Local - untouched)<br/>FreeBSD errno -> bsd_to_linux()"]
    HLE -->|"DM_EDEN_ROOM set"| EDEN["dm/peanuts/coop_eden/ + ENet 1.3.18<br/>(Eden Room client - coop_eden_* symbols)<br/>Linux errno direct + nifm room IP"]

    HLE -->|"dm_coop_local_node_made()"| LOCAL["dm/peanuts/peanuts_local.c<br/>(NULL in Eden mode)"]
```

---

## 3. Detailed Work Breakdown

### Phase 1: Native Eden Co-op Client Module (`dm/third_party/enet/` & `dm/peanuts/coop_eden/`) — ✅ Done (v1)
1. **Vendor ENet 1.3.18** from `pr-1210-coop-eden` into `dm/third_party/enet/` (MIT license; add notice to `android/NOTICE.md` and `dm/third_party/README.md`).
2. **Import `dm/peanuts/coop_eden/`** (`coop_eden.h`, `coop_ldn.c`, `coop_vnet.c`, `eden_room.c`, `eden_wire.c`, `README.md`, `LICENSE.md`, `COPYING`, plus `tests/t_coop_eden.c` and `tests/eden_server.c`) from `pr-1210-coop-eden`.
   - **Join-only v1:** Keep `eden_server.c` under `dm/peanuts/coop_eden/tests/` (compiled only into the `t_coop_eden` loopback unit test, **not** linked into Android's `libnxhost.so`), avoiding ~180 lines of dead server socket code and `ENET_HOST_ANY` bind in the APK until Phase 2.
3. **Symbol isolation (coexistence with `dm/peanuts/coop/`):**
   - Rename `dm/peanuts/coop_eden/coop.h` -> `dm/peanuts/coop_eden/coop_eden_api.h` (so `#include "coop.h"` always resolves to `dm/peanuts/coop/coop.h`).
   - Prefix all exported types, constants, and functions with `coop_eden_*` / `COOP_EDEN_*`:
     - `coop_eden_node`, `coop_eden_hooks`, `coop_eden_pollfd`, `COOP_EDEN_FD_MAX` (`64`)
     - `coop_eden_env_node`, `coop_eden_ldn_*`, `coop_eden_vnet_*`
   - Align `coop_eden_ldn_add_accept_filter(coop_eden_node *n, const uint8_t mac[6])` to take `const uint8_t mac[6]` (matching `dm/peanuts/coop/coop.h:157`).
4. **Dedicated `DM_EDEN_*` env vars, all unicast IPs & domain resolution in `eden_room.c`:**
   - Read dedicated `DM_EDEN_*` variables (`DM_EDEN_ROOM=<host>[:port]` — stripping optional leading `join:`, default port `24872` — plus `DM_EDEN_NICK` and `DM_EDEN_PASS`) instead of overloading `DM_COOP` / `DM_COOP_ROOM` (no `DM_EDEN_ROOM_NAME` or `DM_EDEN_SLOTS` in Join-only v1).
   - Remove the `lan_address()` / `DM_COOP_INTERNET` restriction so LAN, Tailscale (`100.*`), VPNs, and public IPs all connect directly without blocking.
   - Accept valid DNS hostnames (up to 253 chars, RFC-valid characters) as well as IPv4 literals; widen `n->server` buffer from `64` to `256` bytes.
   - In `net_main()` (background thread): resolve via `enet_address_set_host(&a, n->server)` instead of `enet_address_set_host_ip()`.
   - On resolution failure, log once (`[RED] room: could not resolve %s`, deduplicated via `n->error`) instead of retrying silently; reject unusable resolved IPv4s (`0.0.0.0`, `255.255.255.255`, multicast `224.0.0.0/4`).
5. **Audit `coop_ldn.c`, `coop_vnet.c` & `eden_room.c` (lessons from PR `#1210` review):**
   - Audit `ldn_on_packet` (`SyncNetwork`, `Scan`, `Connect`, `Disconnect`) and `on_room_information` for Phone-joins-Eden-host before device testing.
   - Keep `O_NONBLOCK` (`0x800` and `4`) handled inside `coop_eden/coop_vnet.c` — do **not** alter `SK_O_NONBLOCK` in `dm/host/hle_net.c`.
   - Keep `DM_UID` working in Eden mode (`dm_coop_env_uid` parses `DM_UID` whenever `DM_EDEN_ROOM` or `DM_COOP` is active) so two Peanuts devices joining the same Eden room get distinct `nn::account::Uid` play-history keys.

---

### Phase 2: Host Dispatch Layer (`dm/host/`, `dm/peanuts/peanuts_local.c` & `nxlaunch.c`) — ✅ Done (v1)
1. **`dm/host/hle_coop.h` & `dm/host/hle_coop.c`:**
   - Activate Eden backend when `DM_EDEN_ROOM` is set (and not empty/`"off"`/`"0"`); otherwise fall through to existing `DM_COOP` (`dm/peanuts/coop`), keeping `DM_COOP*` 100% unchanged.
   - Instantiate `coop_eden_env_node(&eh)` passing `c_game` hook using `DM_GAME_NAME` and `DM_GAME_PROGRAM_ID` (works in both per-title builds and generic host via `dm/peanuts/profile/game_profile_generic.h`).
   - Add thin `dm_coop_ldn_*`, `dm_coop_vnet_*`, and `dm_coop_env_uid` dispatch functions in `hle_coop.c` (with macro aliases in `hle_coop.h` when `NX_COOP_EDEN` is enabled) so callers in `hle_net.c`, `hle_offline.c`, `hle_friends.c`, `hle_misc.c`, and `pn_net.c` route automatically.
   - In `dm_coop_ret(int64_t r)`: skip `bsd_to_linux()` in Eden mode (since `coop_eden` already returns Linux errnos).
   - Expose `dm_coop_is_eden()` and `dm_coop_room_ip(uint32_t *ip, uint32_t *mask)` (returns `1` only in Eden mode when `coop_eden_ldn_ipv4()` succeeds, outputting network-order IPv4 and `/24` mask).
   - Expose `dm_coop_local_node_made()` (returns the `dm/peanuts/coop` `coop_node *` only when NOT in Eden mode; `NULL` in Eden mode).
   - Set `DM_COOP_FD_MAX` to `64` when `NX_COOP_EDEN` is enabled (matching `COOP_EDEN_FD_MAX`, preventing `dm_sk_select` buffer truncation and macro redefinition warnings).
2. **`dm/host/hle_net.c` & `dm/host/hle_offline.c`:**
   - Keep `nn::nifm::IsNetworkAvailable` gated on `SetLocalNetworkMode` (already on `main`) and leave `SK_O_NONBLOCK` untouched.
   - In `nn::nifm::GetCurrentPrimaryIpAddress` (`h_nifm_GetIp`, `h_nifm_GetIp10`) and `nn::nifm::GetCurrentIpConfigInfo` (`h_nifm_IpCfg`, `h_nifm_IpCfg10`): answer with `dm_coop_room_ip()` when active (Eden mode only; Peanuts Local and offline keep `RES_FAIL`).
3. **`dm/peanuts/peanuts_local.c`:**
   - Switch `nxhost_peanuts_local_{room,kick,hosts}` from `dm_coop_node_made()` to `dm_coop_local_node_made()` so it safely returns empty / disabled in Eden mode instead of reading `coop_int.h` offsets from a `coop_eden_node *`.
4. **`android/app/src/main/cpp/nxlaunch.c`:**
   - Redact `DM_EDEN_PASS` in `log_env()` as `"(hidden)"` (same line as `PN_NEXTENDO_`), preventing the Eden room password from leaking into run logs.

---

### Phase 3: Build System & Switch Tables — ✅ Done (v1)
1. **`android/host/CMakeLists.txt`:**
   - Auto-enable `NX_COOP_EDEN=1` when `${ROOT}/dm/peanuts/coop_eden/coop_eden.h` exists (matching the existing `NX_COOP_VENDOR` pattern; no extra CMake option).
   - Build static library `enet` from `dm/third_party/enet/*.c` (`-O2 -w -fvisibility=hidden`, `-DHAS_SOCKLEN_T -DHAS_FCNTL -DHAS_POLL -DHAS_GETADDRINFO -DHAS_GETNAMEINFO -DHAS_INET_PTON -DHAS_INET_NTOP -DHAS_MSGHDR_FLAGS`).
   - Append client-only sources `dm/peanuts/coop_eden/{coop_ldn,coop_vnet,eden_room,eden_wire}.c` to `HOST_C` (leaving `tests/eden_server.c` out of `libnxhost.so`).
   - Add `${ROOT}/dm/peanuts/coop_eden` and `${TP}/enet/include` include dirs, `-DNX_COOP_EDEN=1`, and link `enet` in both `nxhost_add` and `nxhost_add_generic`.
2. **Switch metadata (`peanuts-docs/reference/env_switches.tsv` & `peanuts-docs/reference/advanced_settings.tsv`):**
   - Add `DM_EDEN_ROOM`, `DM_EDEN_NICK`, and `DM_EDEN_PASS` with class **`internal`** (matching `DM_UID`) so `BuildConfig.NX_ENV_SWITCHES` recognizes them without unknown-switch warnings and `DM_EDEN_PASS` is never exposed in Settings › Advanced or `[adv]` logs.
   - Verify with `dm/tools/env_switches.py --check` and `dm/tools/advanced_switches.py --check`.
3. **`android/NOTICE.md`:**
   - Add ENet (MIT) and `coop_eden` (GPL-3.0-or-later) attribution entries.

---

### Phase 4: Android Launcher UI & Launch Wiring (Global Settings + Library Button, Join-Only Minimal v1) — ✅ Done (v1)
1. **New config + UI package (`android/app/src/main/java/dev/peanuts/eden/`):**
   - `EdenRoomConfig.java` (pure Java, no Android imports, JVM-testable):
     - Validates **Host** (any valid unicast IPv4 — LAN, Tailscale `100.*`, VPN, public IP — or domain name), **Port** (`1–65535`, default `24872`), **Username** (`4–20` chars of `A-Z a-z 0-9 space . _ -`, blank = auto `Peanuts-XXXX`), and **Password** (optional).
     - Serializes/parses a simple key=value file (`files/eden/room.txt`), avoiding Android's multi-process `SharedPreferences` caching bug between the launcher process and `:game`.
     - Builds env lines (`DM_EDEN_ROOM=<host>:<port>`, `DM_EDEN_NICK=...`, `DM_EDEN_PASS=...`, plus `DM_UID=...`).
   - `EdenRoom.java` (file-backed global config + modal sheet matching Peanuts' `Ui.sheet` / `Sheet.Body` style):
     - Reads/writes `files/eden/room.txt` atomically (`.tmp` + rename, same pattern as `LocalStart.arm`).
     - Reuses the existing public `PlayerId.PREF` (`"local_player_id"`) and `PlayerId.forUser(...)` (already populated by `PlayMode.launching()` -> `LocalStart.launching(a)`) for `DM_UID`.
     - **Join-only modal (v1)** — clean 4-field form directly from the Library button:
       1. **Host** (IP address or domain name)
       2. **Port** (default `24872`)
       3. **Username** (4–20 chars; blank = auto)
       4. **Password (optional)**
       - Buttons: `Save` (enables/updates Join) / `Turn off` / `Cancel`
2. **UI entry point on the Library page (`MainActivity.java`) — strictly additive:**
   - Add a **Multiplayer / Eden Room** button in `MainActivity.headerButtons()` (right beside FAQ/Settings in `HomeBar`, always visible in both portrait phones and landscape tablets, no `HomeDock` duplication).
   - Show a short caption/indicator when active (e.g., `"Eden"` beside the icon when Join is enabled, icon-only when Off).
   - Zero modifications to `dev/peanuts/local/` and no in-game quick menu status UI in v1.
3. **Launch routing (`PlayMode.java`):**
   - Check whether `files/local/armed` holds a **valid, unexpired** armed Peanuts Local start for *this* `titleId` (matching `ArmedStart`'s title and TTL check). If so, **Peanuts Local always runs** (`LocalStart` handles it unchanged).
   - Otherwise, when global **Eden Room** Join is active (`EdenRoom.active(a)` reads `files/eden/room.txt` fresh from disk):
     - `hold()`: skip `LocalStart.hold()`.
     - `lines()`: return `EdenRoom.env(a, uid)` instead of `LocalStart.lines(...)`.
     - `complete()`: skip `LocalStart.complete()` (no Peanuts Local mDNS beacon / `DM_COOP_MODS` override).
   - When Eden Room is `Off`: `PlayMode` executes its existing `LocalStart` path 100% unchanged.

---

### Phase 5: Live Lobby, Persistent Room Service & In-Game Indicator (Next — Ponytail-Simplified)
Goal: Match Eden's lobby workflow — connect to an Eden room directly from the Library **before** launching any game, inspect live player list & chat in the Lobby, stay connected in the background when navigating back to Library or launching/exiting games, and display a live in-game corner indicator — without touching Peanuts Local.

1. **Architecture — Persistent `EdenRoomService` + Local `AF_UNIX` Bridge (Single ENet Connection):**
   - Run the single ENet client connection in a lightweight Foreground Service (`dev.peanuts.eden.EdenRoomService`, main process, `foregroundServiceType="dataSync"`, `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />`) that starts only when the user taps **Connect** and stops immediately on **Disconnect**.
   - Show a quiet ongoing notification while connected (*"Eden Room: <name> • <N>/<Max> players"*, tap to reopen Lobby, plus a **Disconnect** action) so Android does not freeze sockets when `GameActivity` (`:game`) is in the foreground or the app is backgrounded.
   - Expose a local abstract Unix domain socket (`\0peanuts-eden-<appId>`) verified via `SO_PEERCRED` (`cred.uid == getuid()`) so only this app's `:game` process can attach.
   - Forward raw Eden wire frames (`[uint32_t be_len][payload]`: `CE_ID_JOIN_SUCCESS`, `CE_ID_ROOM_INFORMATION`, `CE_ID_LDN_PACKET`, `CE_ID_PROXY_PACKET`) over `AF_UNIX`:
     - Zero `NameCollision` / `IpCollision` races and zero `"left / joined"` spam on game launch/exit.
     - Chat history (in-memory ring buffer, ~200 messages) persists across launching and exiting games.
2. **Native Persistent Lobby Library (`libnxeden.so`) & `:game` IPC Transport (Zero New Env Switches):**
   - Add `dm/peanuts/coop_eden/eden_lobby.h`, `eden_lobby.c`, and `eden_lobby_jni.c`, built as `libnxeden.so` in `android/app/src/main/cpp/CMakeLists.txt` (linked against static `enet` + `log`, 16 KB page aligned).
   - Parse and retain full `CE_ID_ROOM_INFORMATION` (room name, description, host, max slots, per-member nickname, `fake_ip`, game name, game ID), `CE_ID_CHAT_MESSAGE`, `CE_ID_STATUS_MESSAGE` (join/leave/kick/ban), `CE_ID_SET_GAME_INFO`, and exact server refusal/error reasons.
   - Reuse existing **`DM_EDEN_ROOM=ipc:<abstract_socket>`** in `dm/peanuts/coop_eden/eden_room.c` (in `libnxhost.so`):
     - Zero new entries in `env_switches.tsv` or `advanced_settings.tsv`.
     - Zero changes to `hle_coop.c`, `peanuts_jni.c`, or `Native.java`.
     - Direct `DM_EDEN_ROOM=<host>:<port>` continues working for CLI and unit tests.
     - `eden_room.c` stays lazy-initialized (only attaches to `AF_UNIX` when a game actually calls `nn::ldn` / `nn::socket`, leaving single-player games untouched).
3. **Android Lobby & Chat UI (Replaces v1 Modal — Single Source of Truth):**
   - Replace the v1 `EdenRoom.dialog()` modal with dedicated `dev.peanuts.eden.EdenLobbyActivity` (`Theme.Banana`, `android:windowSoftInputMode="adjustResize"`):
     - `files/eden/room.txt` stores only the last-used form defaults (Host, Port, Username, Password); live connection state is owned solely by `EdenRoomService`.
     - **Disconnected / Error view:** 4-field Connect form (Host IP/domain, Port default `24872`, Username `4–20` chars or blank=auto, Password optional), inline server error banner (wrong password, room full, name taken, DNS/timeout), and **Connect** button.
     - **Connected / Reconnecting view (Lobby):** Top bar with **Back** (returns to Library while staying connected in background), Room name + slot count (`3/8`) + connection dot, and **Disconnect** button.
       - **Landscape / Tablet:** 2-column split — left: **Players** list (nickname + current game / `"In lobby"`), right: live **Chat** log (messages + dimmed system join/leave events) + message input + **Send** button.
       - **Portrait / Phone:** Compact tabbed/stacked **Chat** and **Players (N)** views + message input.
   - **Library Header Button (`MainActivity.headerButtons()`):**
     - Disconnected: icon only → opens `EdenLobbyActivity` (Connect form).
     - Connecting / Connected / Reconnecting: live badge (`Eden…`, `Eden (3/8)`, `Eden !`) → clicking returns directly to the active Lobby view.
4. **In-Game Indicator & `SetGameInfo` (`GameActivity` ↔ `EdenRoomService` via `bindService` + `Messenger`):**
   - When `GameActivity` starts in Eden mode, it calls `bindService(intent, conn, 0)` (no `BIND_AUTO_CREATE`, no AIDL, no JNI polling) to `EdenRoomService` using Android's built-in `Messenger`:
     - On bind: sends `(gameName, titleId)` immediately so `EdenRoomService` sends `CE_ID_SET_GAME_INFO` right away (even before the game opens local wireless).
     - Live status pushes from `EdenRoomService` update a non-interactive (`clickable=false`, `focusable=false`), compact semi-transparent corner pill positioned **top-left** (below optional build tag, avoiding bottom-left touch controls and top-right FPS HUD):
       - Green dot: `● Eden (3/8)` (connected)
       - Amber dot: `● Eden (reconnecting…)` (auto-reconnecting)
       - Red dot: `● Eden (disconnected)` (dropped/kicked)
     - On game exit or crash: Android automatically invokes `Service.onUnbind()` → `EdenRoomService` clears `SetGameInfo` back to idle automatically.
   - Completely hidden during offline play and Peanuts Local.
5. **Launch Routing (`PlayMode.java`):**
   - Preserve exact precedence: a fresh, matching-`titleId` Peanuts Local armed start (`files/local/armed`) still wins and runs Peanuts Local untouched.
   - Otherwise, when `EdenRoomService` is active, `PlayMode.lines()` injects `DM_EDEN_ROOM=ipc:<abstract_socket>` and `DM_UID`.

---

### Phase 6 (Deferred): Host Eden Room
- Add in-app **Host Room** tab/mode backed by `EdenRoomService` + `eden_server.c` (room name, max slots, port, optional password, host kick/ban controls).

---

## 4. Verification Plan

| Layer | Check / Test | Pass Criteria |
|---|---|---|
| **Native C tests** | `t_coop_eden` (client + `tests/eden_server.c` loopback + hostname & invalid-IP checks), `t_net_coop`, `t_peanuts_local`, plus Eden dispatch test (`DM_EDEN_ROOM` + `DM_UID` with `DM_COOP` unset -> `dm_coop_env_uid() == 1` & `dm_coop_local_node_made() == NULL`) | All assertions pass; `Peanuts Local` tests untouched & green |
| **JVM & Repo checks** | `EdenRoomConfigJvmTest` (validation, serialization, env output), `env_switches.py --check`, `advanced_switches.py --check`, `test_docs.py` | 0 failures, no unknown env switch warnings |
| **APK Build** | `./gradlew apk -PnxApp=peanuts -PnxGenericHost=true -PnxAppId=custom -PnxLabel="Peanuts Eden" -PnxPackEngine=fake` | Clean arm64-v8a build, installs side-by-side with official APK |
| **Device — Regression** | Eden Room = `Off` -> Peanuts Local test (e.g. Super Mario 3D World) | mDNS discovery & room codes work identically to `0.2.1` |
| **Device — Join (v1)** | Eden (PC/Android) hosts -> Phone joins via LAN IP, Tailscale `100.*`, and domain name | ✅ Verified on device (connected & joined game session) |
| **Phase 5 — Lobby & IPC Bridge** | `t_eden_lobby` (native loopback: connect, wrong password, member list, chat, `SetGameInfo`, `AF_UNIX` bridge forwarding LDN + UDP proxy to `DM_EDEN_ROOM=ipc:...` client, clean game detach without dropping room) + APK build + on-device Library Lobby/Chat, background persistence on Back, and in-game corner pill indicator | All assertions pass; `Peanuts Local` tests untouched & green; Lobby/Chat works before launching a game and stays connected across launch/exit |
| **Device — Host (Phase 6)** | Deferred to Phase 6 | — |

---

## 5. Confirmed Decisions

1. **Settings Scope & UI Placement:** **Global settings** (stored in `files/eden/room.txt` for multi-process safety) — a **Multiplayer / Eden Room** button in `MainActivity.headerButtons()` (`HomeBar`, always visible in portrait & landscape) opening a **Join-only** modal with 4 fields: **Host (any IP or domain)**, **Port** (default `24872`), **Username**, and **Password (optional)**. No IP range blocking (LAN, Tailscale `100.*`, VPN, public IP, and domains all allowed). Peanuts Local stays completely untouched.
2. **Scope & Phasing:**
   - **v1 (Phases 1–4 — Done):** Minimal Join-only flow with global 4-field modal (`files/eden/room.txt`) and direct ENet in `:game`.
   - **Phase 5 (Next):** Persistent `EdenRoomService` + `AF_UNIX` bridge (`DM_EDEN_ROOM=ipc:<socket>`), full-screen `EdenLobbyActivity` replacing v1 modal (stays connected in background on Back; clicking header button reopens Lobby), and `bindService` + `Messenger` top-left corner pill indicator in-game.
   - **Phase 6 (Deferred):** Host Eden Room UI & server in `EdenRoomService`.
3. **In-Game Status (Phase 5):** Permanent corner pill indicator only (`● Eden (N/Max)` / reconnecting / disconnected); in-game chat UI stays out of scope for Phase 5.
4. **Test APK Configuration:** Side-by-side custom app ID (`-PnxGenericHost=true -PnxAppId=custom -PnxLabel="Peanuts Eden"`).
