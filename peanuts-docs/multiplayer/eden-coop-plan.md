# Plan: Side-by-Side Eden Room Multiplayer in `peanuts-native`

- **Branch:** `feat/eden-coop-0.2.3` (ported from `feat/eden-coop` `31882ac4` onto Peanuts Native `v0.2.3-1` at `7e40b770`)
- **Reference source:** Local branch `pr-1210-coop-eden` (`e6a5bf71`)

---

## 1. Goals & Constraints

- **Add Eden Room multiplayer (v1: Join only; Host deferred to next phase)** over ENet UDP (`24872`) compatible with Eden (Desktop & Android).
- **Support all network paths (no IP range blocking):**
  - Accept **any valid unicast IPv4 address** (LAN, Tailscale `100.64.0.0/10`, WireGuard, ZeroTier, public internet IPs) and **domain names** (e.g., `play.example.com`), resolved asynchronously on the native ENet network thread so it never triggers Android's `NetworkOnMainThreadException`.
  - No `DM_EDEN_INTERNET` gate or Tailscale block — only reject unusable addresses (`0.0.0.0`, `255.255.255.255`, multicast `224.0.0.0/4`).
- **Hard constraint — Strictly additive new feature (zero replacement of Peanuts Local):**
  - Keep `engine/peanuts/coop/` and `app/src/main/java/dev/peanuts/local/` **100% untouched** (zero edits).
  - **Peanuts Local** tile, Play Together (`Host a room` / `Join a room`), room codes, mDNS discovery, and `LocalStart` stay completely intact.
  - **Eden Room** is a separate, opt-in feature (off by default). When `Off`, runtime behavior, `nn::ldn`, `nn::socket`, `nn::nifm`, and Peanuts Local remain 100% identical to stock `v0.2.3`.
  - **Explicit launch precedence:** Even if Eden Room is active globally, explicitly starting from **Peanuts Local → Play Together → Start game** (a fresh, matching-`titleId` armed `files/local/armed`) still uses **Peanuts Local** for that launch.

---

## 2. High-Level Architecture

```mermaid
flowchart TD
    UI["Android Launcher (PlayMode.java)"]
    UI -->|"Eden Room = Off<br/>OR fresh matching Peanuts Local armed"| PL["LocalStart.java (Peanuts Local - untouched)<br/>DM_COOP=auto / join:..."]
    UI -->|"Eden Room = Join (files/eden/room.txt)<br/>(and not armed via Peanuts Local)"| ED["EdenRoom.java (New feature)<br/>DM_EDEN_ROOM=&lt;ip|domain&gt;[:port]<br/>DM_EDEN_NICK / DM_EDEN_PASS / DM_UID"]

    PL --> HLE["engine/host/hle_coop.c (Dispatch Layer)"]
    ED --> HLE

    HLE -->|"default (DM_COOP)"| COOP["engine/peanuts/coop/<br/>(Peanuts Local - untouched)<br/>FreeBSD errno -> bsd_to_linux()"]
    HLE -->|"DM_EDEN_ROOM set"| EDEN["engine/peanuts/coop_eden/ + ENet 1.3.18<br/>(Eden Room client - coop_eden_* symbols)<br/>Linux errno direct + nifm room IP"]

    HLE -->|"dm_coop_local_node_made()"| LOCAL["engine/peanuts/peanuts_local.c<br/>(NULL in Eden mode)"]
```

---

## 3. Detailed Work Breakdown

### Phase 1: Native Eden Co-op Client Module (`third_party/enet/` & `engine/peanuts/coop_eden/`) — ✅ Done (v1)
1. **Vendor ENet 1.3.18** from `pr-1210-coop-eden` into `third_party/enet/` (MIT license; add notice to `app/NOTICE.md` and `third_party/README.md`).
2. **Import `engine/peanuts/coop_eden/`** (`coop_eden.h`, `coop_ldn.c`, `coop_vnet.c`, `eden_room.c`, `eden_wire.c`, `README.md`, `LICENSE.md`, `COPYING`, plus `tests/t_coop_eden.c` and `tests/eden_server.c`) from `pr-1210-coop-eden`.
   - **Join-only v1:** Keep `eden_server.c` under `engine/peanuts/coop_eden/tests/` (compiled only into the `t_coop_eden` loopback unit test, **not** linked into Android's `libnxhost.so`), avoiding ~180 lines of dead server socket code and `ENET_HOST_ANY` bind in the APK until Phase 6.
3. **Symbol isolation (coexistence with `engine/peanuts/coop/`):**
   - Rename `engine/peanuts/coop_eden/coop.h` -> `engine/peanuts/coop_eden/coop_eden_api.h` (so `#include "coop.h"` always resolves to `engine/peanuts/coop/coop.h`).
   - Prefix all exported types, constants, and functions with `coop_eden_*` / `COOP_EDEN_*`:
     - `coop_eden_node`, `coop_eden_hooks`, `coop_eden_pollfd`, `COOP_EDEN_FD_MAX` (`64`)
     - `coop_eden_env_node`, `coop_eden_ldn_*`, `coop_eden_vnet_*`
   - Align `coop_eden_ldn_add_accept_filter(coop_eden_node *n, const uint8_t mac[6])` to take `const uint8_t mac[6]` (matching `engine/peanuts/coop/coop.h`).
4. **Dedicated `DM_EDEN_*` env vars, all unicast IPs & domain resolution in `eden_room.c`:**
   - Read dedicated `DM_EDEN_*` variables (`DM_EDEN_ROOM=<host>[:port]` — stripping optional leading `join:`, default port `24872` — plus `DM_EDEN_NICK` and `DM_EDEN_PASS`) instead of overloading `DM_COOP` / `DM_COOP_ROOM` (no `DM_EDEN_ROOM_NAME` or `DM_EDEN_SLOTS` in Join-only v1).
   - Remove the `lan_address()` / `DM_COOP_INTERNET` restriction so LAN, Tailscale (`100.*`), VPNs, and public IPs all connect directly without blocking.
   - Accept valid DNS hostnames (up to 253 chars, RFC-valid characters) as well as IPv4 literals; widen `n->server` buffer from `64` to `256` bytes.
   - In `net_main()` (background thread): resolve via `enet_address_set_host(&a, n->server)` instead of `enet_address_set_host_ip()`.
   - On resolution failure, log once (`[RED] room: could not resolve %s`, deduplicated via `n->error`) instead of retrying silently; reject unusable resolved IPv4s (`0.0.0.0`, `255.255.255.255`, multicast `224.0.0.0/4`).
5. **Audit `coop_ldn.c`, `coop_vnet.c` & `eden_room.c` (lessons from PR `#1210` review):**
   - Audit `ldn_on_packet` (`SyncNetwork`, `Scan`, `Connect`, `Disconnect`) and `on_room_information` for Phone-joins-Eden-host before device testing.
   - Keep `O_NONBLOCK` (`0x800` and `4`) handled inside `coop_eden/coop_vnet.c` — do **not** alter `SK_O_NONBLOCK` in `engine/host/hle_net.c`.
   - Keep `DM_UID` working in Eden mode (`dm_coop_env_uid` parses `DM_UID` whenever `DM_EDEN_ROOM` or `DM_COOP` is active) so two Peanuts devices joining the same Eden room get distinct `nn::account::Uid` play-history keys.

---

### Phase 2: Host Dispatch Layer (`engine/host/`, `engine/peanuts/peanuts_local.c` & `nxlaunch.c`) — ✅ Done (v1)
1. **`engine/host/hle_coop.h` & `engine/host/hle_coop.c`:**
   - Activate Eden backend when `DM_EDEN_ROOM` is set (and not empty/`"off"`/`"0"`); otherwise fall through to existing `DM_COOP` (`engine/peanuts/coop`), keeping `DM_COOP*` 100% unchanged.
   - Instantiate `coop_eden_env_node(&eh)` passing `c_game` hook using `DM_GAME_NAME` and `DM_GAME_PROGRAM_ID` (works in both per-title builds and generic host via `engine/peanuts/profile/game_profile_generic.h`).
   - Add thin `dm_coop_ldn_*`, `dm_coop_vnet_*`, and `dm_coop_env_uid` dispatch functions in `hle_coop.c` (with macro aliases in `hle_coop.h` when `NX_COOP_EDEN` is enabled) so callers in `hle_net.c`, `hle_offline.c`, `hle_friends.c`, `hle_misc.c`, and `pn_net.c` route automatically.
   - In `dm_coop_ret(int64_t r)`: skip `bsd_to_linux()` in Eden mode (since `coop_eden` already returns Linux errnos).
   - Expose `dm_coop_is_eden()` and `dm_coop_room_ip(uint32_t *ip, uint32_t *mask)` (returns `1` only in Eden mode when `coop_eden_ldn_ipv4()` succeeds, outputting network-order IPv4 and `/24` mask).
   - Expose `dm_coop_local_node_made()` (returns the `engine/peanuts/coop` `coop_node *` only when NOT in Eden mode; `NULL` in Eden mode).
   - Set `DM_COOP_FD_MAX` to `64` when `NX_COOP_EDEN` is enabled (matching `COOP_EDEN_FD_MAX`, preventing `dm_sk_select` buffer truncation and macro redefinition warnings).
2. **`engine/host/hle_net.c` & `engine/host/hle_offline.c`:**
   - Keep `nn::nifm::IsNetworkAvailable` gated on `SetLocalNetworkMode` (already on `main`) and leave `SK_O_NONBLOCK` untouched.
   - In `nn::nifm::GetCurrentPrimaryIpAddress` (`h_nifm_GetIp`, `h_nifm_GetIp10`) and `nn::nifm::GetCurrentIpConfigInfo` (`h_nifm_IpCfg`, `h_nifm_IpCfg10`): answer with `dm_coop_room_ip()` when active (Eden mode only; Peanuts Local and offline keep `RES_FAIL`).
3. **`engine/peanuts/peanuts_local.c`:**
   - Switch `nxhost_peanuts_local_{room,kick,hosts}` from `dm_coop_node_made()` to `dm_coop_local_node_made()` so it safely returns empty / disabled in Eden mode instead of reading `coop_int.h` offsets from a `coop_eden_node *`.
4. **`app/src/main/cpp/nxlaunch.c`:**
   - Redact `DM_EDEN_PASS` in `log_env()` as `"(hidden)"` (same line as `PN_NEXTENDO_`), preventing the Eden room password from leaking into run logs.

---

### Phase 3: Build System & Switch Tables — ✅ Done (v1)
1. **`app/host/CMakeLists.txt`:**
   - Add `option(NX_COOP_EDEN ... ON)` and enable `NX_COOP_EDEN=1` when on and `${ROOT}/engine/peanuts/coop_eden/coop_eden.h` + `${TP}/enet/include/enet/enet.h` exist (`-DNX_COOP_EDEN=OFF` excludes GPL Eden code and `enet`).
   - Build static library `enet` from `third_party/enet/*.c` (`-O2 -w -fvisibility=hidden`, `-DHAS_SOCKLEN_T -DHAS_FCNTL -DHAS_POLL -DHAS_GETADDRINFO -DHAS_GETNAMEINFO -DHAS_INET_PTON -DHAS_INET_NTOP -DHAS_MSGHDR_FLAGS`).
   - Append client-only sources `engine/peanuts/coop_eden/{coop_ldn,coop_vnet,eden_room,eden_wire}.c` to `HOST_C` (leaving `tests/eden_server.c` out of `libnxhost.so`).
   - Add `${ROOT}/engine/peanuts/coop_eden` and `${TP}/enet/include` include dirs, `-DNX_COOP_EDEN=1`, and link `enet` in both `nxhost_add` and `nxhost_add_generic`.
2. **Switch metadata (`peanuts-docs/reference/env_switches.tsv` & `peanuts-docs/reference/advanced_settings.tsv`):**
   - Add `DM_EDEN_ROOM`, `DM_EDEN_NICK`, and `DM_EDEN_PASS` with class **`internal`** (matching `DM_UID`) so `BuildConfig.NX_ENV_SWITCHES` recognizes them without unknown-switch warnings and `DM_EDEN_PASS` is never exposed in Settings › Advanced or `[adv]` logs.
   - Verify with `packer/env_switches.py --check` and `packer/advanced_switches.py --check`.
3. **`app/NOTICE.md`:**
   - Add ENet (MIT) and `coop_eden` (GPL-3.0-or-later) attribution entries.

---

### Phase 4: Android Launcher UI & Launch Wiring (Global Settings + Library Button, Join-Only Minimal v1) — ✅ Done (v1)
1. **New config + UI package (`app/src/main/java/dev/peanuts/eden/`):**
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

### Phase 5: Live Lobby, Persistent Room Service & Built-in Overlay Status — ✅ Done
Goal: Match Eden's lobby workflow — connect to an Eden room directly from the Library **before** launching any game, inspect live player list & chat in the Lobby, stay connected in the background when navigating back to Library or launching/exiting games, show room status inside Peanuts' built-in Overlay, and disable (without hiding) Peanuts Local UI controls while connected.

1. **Architecture — In-App `EdenRoomService` + Local `AF_UNIX` Bridge (Single ENet Connection, No Notification):**
   - Run the single ENet client connection in `dev.peanuts.eden.EdenRoomService` (`android:exported="false"`, `android:stopWithTask="true"`, `onTaskRemoved()` disconnects cleanly when the app is closed; zero foreground notification).
   - While playing, `GameActivity` (`:game`) holds an active `bindService(..., 0)` binding to `EdenRoomService`, keeping the main process elevated while `:game` is in front and clearing `SetGameInfo` automatically in `onUnbind()` (returning `true` so subsequent game launches rebind and unbind cleanly).
   - Expose a local abstract Unix domain socket (`\0peanuts-eden-<appId>`) verified via `SO_PEERCRED` (`cred.uid == getuid()`) so only this app's `:game` process can attach. Liveness marker `files/eden/ipc` stores `<pid>\n<socket_name>` verified via `/proc/<pid>` without touching the data socket.
   - Forward raw Eden wire frames (`[uint32_t be_len][payload]`: `CE_ID_JOIN_SUCCESS`, `CE_ID_ROOM_INFORMATION`, `CE_ID_LDN_PACKET`, `CE_ID_PROXY_PACKET`) over `AF_UNIX` using a single multi-fd `poll()` across ENet + IPC sockets (`< 0.1ms` wakeup).
2. **Native Persistent Lobby Library (`libnxeden.so`) & `:game` IPC Transport (Zero New Env Switches):**
   - Added `engine/peanuts/coop_eden/eden_lobby.h`, `eden_lobby.c`, and `eden_lobby_jni.c`, built as `libnxeden.so` in `app/src/main/cpp/CMakeLists.txt` and whitelisted in `app/build.gradle` (`-DCE_NO_ZSTD=1`, linked against static `enet` + `log`, 16 KB page aligned).
   - Reused existing **`DM_EDEN_ROOM=ipc:<abstract_socket>`** in `engine/peanuts/coop_eden/eden_room.c` (zero new env switches; `eden_room.c` stays lazy-initialized so single-player games remain untouched).
3. **Android Lobby & Chat UI (`EdenLobbyActivity`, Replaces v1 Modal):**
   - Full-screen `dev.peanuts.eden.EdenLobbyActivity` (`Theme.Peanuts`, `adjustResize`, 540 dp capped Connect card on tablets):
     - **Disconnected / Error view:** 4-field Connect form (pre-filled from `files/eden/room.txt`), inline server error banner, and **Connect** button.
     - **Connected / Reconnecting view:** Top bar with **Back** (stays connected in background), room name + slot count, and **Disconnect** button; landscape 2-column split (Players list showing nickname + current game / `"In lobby"` with virtual IP hidden; live Chat log + Send bar) and portrait tabbed Chat / Players view.
   - **Library Header Button (`MainActivity.headerButtons()`):** Icon-only when off; shows compact count badge (`2/8`, `…`, `!`) without `"Eden"` text when active; tapping opens the active Lobby directly.
4. **Built-in Overlay `"Room"` Item & Disabled Peanuts Local Controls:**
   - Added `"room"` to `HudSettings.ITEMS`, `NORMAL`, `PILL_LINES`, `TABLE_LINES`, and `CLASSIC_LINES` (using `pi_users`) plus multiplayer `IconSpan.ROOM` in `Hud.java`: Pill shows `[multiplayer icon] 2/8`, Table shows `Room | 2/8`, Classic shows `Room 2/8` (green/amber/red; hidden on `Minimal` preset and when not in a room, zero extra Android view over `SurfaceView`).
   - While connected to an Eden Room, Peanuts Local UI controls remain visible and disabled (greyed out): `GamePage` tile and `BottomPanel` Play Together button. `engine/peanuts/coop/` and `app/src/main/java/dev/peanuts/local/` remain 100% untouched.

---

### Phase 5.1 (Done): In-Game SidePanel Players, Chat & Game Version
1. **Game version in player status (`"Mario Kart (2.0.0)"`):**
   - **Native (`eden_lobby.h`, `eden_lobby.c`, `eden_lobby_jni.c`):** Store `game_version[32]` on `eden_lobby` and `eden_lobby_member`, transmit it in `CE_ID_SET_GAME_INFO`, parse it in `CE_ID_ROOM_INFORMATION`, and append it as the 6th tab column in `snapshot()`.
   - **`GameActivity` -> `EdenInGameOverlay`:** Once `pack` loads in `GameActivity`, safely parse `pack.gameVersion(game)` as `long` (`try/catch (NumberFormatException)` for multi-program selectors like `"program/1"`) and pass to `Profile.of(id).display(v)` (only clean display strings like `2.0.0`, skipping raw integer fallbacks), pushing it over `Messenger` via `setGameVersion(...)`.
   - **`EdenLobbyState.Member.gameDisplay()`:** Format `Mario Kart (2.0.0)` (falling back to `gameName` when empty, or `"In lobby"` when not in a game). Shared by both Library Lobby (`EdenLobbyActivity`) and in-game `SidePanel`.
2. **Existing `Messenger` IPC (`EdenRoomService` + `EdenInGameOverlay`):**
   - Cache the single `raw` snapshot string in `EdenRoomService.refreshState()`. Keep `MSG_STATUS` tiny (`room` count only) during normal gameplay; send `"snapshot"` only while `EdenRoomTab` is open via `MSG_WATCH` (`arg1 = 1/0` on attach/detach, zero Binder bloat while `SidePanel` is closed).
   - Add `MSG_SET_GAME`, `MSG_SEND_CHAT`, `MSG_DISCONNECT`, and `MSG_WATCH` to `EdenRoomService`.
3. **In-Game `SidePanel` (`ModsPanel` + `EdenRoomTab`):**
   - Reuse the **`Players`** tab in `ModsPanel` with a 2-tab bar at the top: **`[ Local | Room ]`** (both tabs always visible; the inactive mode's tab is disabled/greyed out and non-focusable, never hidden):
     - **Eden Room active:** `Room` tab active (`dev.peanuts.eden.EdenRoomTab`), `Local` tab disabled.
     - **Eden Room not active (from Library):** `Local` tab active (existing `PlayersTab.fill(...)` untouched), `Room` tab disabled.
   - Remove now-unused `Rail.disabled()` / `Rail.isDisabled()` from `Rail.java`, `SidePanel.java`, and `ModsPanel.java` (~25 lines deleted); `PlayersTab.java` and `app/src/main/java/dev/peanuts/local/` stay untouched, while Library Peanuts Local controls remain disabled when connected to an Eden Room.
   - `EdenRoomTab` shows: room header (name, status, `2/8`), **Send message** button (opens a `dev.peanuts.ui.Sheet` input dialog with single-line `IME_ACTION_SEND` and auto-focused keyboard so it does not resize the game surface and `test_dialogs.py` stays green), **Disconnect** button (with a `dev.peanuts.ui.Sheet` confirmation dialog), live **Players** list (nickname, `(you)`, `gameDisplay()` / `In lobby`, no IP), and live **Chat** log (`[HH:mm]` local timestamps in both Library Lobby and SidePanel; SidePanel shows the latest `30` messages newest-first).

---

### Phase 5.2 (Done): Public Room Discovery, Recent Rooms & Compact Lobby Disconnect
1. **Public room discovery (`EdenLobbyActivity`, off by default):**
   - Tapping the Library multiplayer icon still opens the normal Connect form (or Live Lobby if already connected) with zero automatic network requests.
   - Add a `Browse public rooms` (`PUi.Kind.TONAL`) button on the Connect card that switches `EdenLobbyActivity` into a full-height Public Rooms view (header title `"Public rooms"`, compact `ic_settings` button to edit/reset the lobby API URL via `dev.peanuts.ui.Sheet`, Refresh action, and both header Back and system `onBackPressed()` returning to the Connect form).
   - Configurable lobby API URL stored in `files/eden/lobby_url.txt` (default `https://api.ynet-fun.xyz/lobby`; requires `https://` or a bare host normalized to `https://<host>/lobby`, with a `"Reset default"` button in the URL sheet).
   - Fetch the configured lobby URL on demand off the main thread (`HttpURLConnection`, 8s connect/read timeouts, `1 MB` max response cap, `fetchGen` generation guard + `isFinishing()/isDestroyed()` check) with a visible loading state (`ProgressBar` + `"Loading public rooms..."`, Refresh disabled while in flight) and inline error + retry on failure. Validate the HTTP status (`200`) and JSON structure defensively via Peanuts' pure-Java `dev.peanuts.ctl.Json` parser (64-level depth cap, JVM-testable: require a root JSON object with a `"rooms"` list, skip any non-object room/player entries, and read fields defensively so HTML/wrong-schema/corrupt responses show a clear error and never crash). Filter strictly in memory via `EdenPublicRoom.java` and render via a recycled `ListView`: drop entries failing `EdenRoomConfig.hostError(...)`, valid port `1..65535`, `maxPlayers >= 1`, or `netVersion == 1`, sanitize text to single line, and support live search (`name`, `preferredGameName`, `description`, `players`) with an `"X"` clear button plus `Open` (no password) and `Not full` toggles and `ic_lock` icon indicators.
   - Connecting stays on the current screen (Connect form or Public rooms) with a `dev.peanuts.ui.Sheet` spinner popup (`Cancel` disconnects cleanly) until `CONNECTED` (enters Lobby) or `FAILED` (dismisses popup and shows the error banner in place, preserving Public rooms search/filters). Tapping a room validates `userIn` via `EdenRoomConfig.usernameError(...)` first (returning to the Connect form with `userIn.setError(...)` if invalid); password-locked rooms open a `dev.peanuts.ui.Sheet` password prompt before connecting.
2. **Recent joined room list (`files/eden/recents.txt`):**
   - Pure-Java store (`EdenRecentRooms.java`, JVM-testable) saved atomically via `EdenRoom` (deduplicated by `host:port`, newest first, capped at `10` entries). Sanitizes `roomName` to single line (collapsing `\r`/`\n`/`\t`) and escapes `\`, `\t`, `\r`, `\n` in `password` so special characters never corrupt the file.
   - `EdenRoomService` holds `activeHost`, `activePort`, `activePass`, and `recordedRoomName` for the active session: writes `recents.txt` on `CONNECTED` and updates the entry once when `CE_ID_ROOM_INFORMATION` delivers the non-empty `roomName` (avoiding repeated disk writes on chat/member updates).
   - Add `<exclude domain="file" path="eden" />` to `<cloud-backup>` and `<device-transfer>` in `app/src/main/res/xml/data_extraction_rules.xml` so saved passwords in `files/eden/` are never uploaded to cloud backup.
   - Connect form uses a compact 2:1 Host + Port row. `Recent rooms` is rendered below it (hidden when empty, reloaded in `onStart()` and whenever leaving Lobby so newly joined rooms appear immediately after disconnecting): 1-tap connects (keeping current `userIn`), with `ic_lock` when a password is saved, an `ic_edit` icon button to fill Host/Port/Password without connecting, and an `ic_close` icon button to remove the entry.
3. **Compact Lobby Disconnect button (`EdenLobbyActivity`):**
   - Replace the text `Disconnect` button in `EdenLobbyActivity.buildHeader()` with a `44x44 dp` `PUi.iconButton(..., R.drawable.ic_close, "Disconnect", PUi.Kind.DANGER, ...)` tinted with `R.color.pn_danger` (1-tap immediate disconnect), freeing header space for long room names and the player count chip.

---

### Phase 5.3 (Done): Public Room Confirm Modal, Inline Connect Loading & Direct Form Isolation
1. **Keep Direct Connect inputs untouched for Public & Recent joins (`EdenLobbyActivity`):**
   - Joining a room from Public rooms (or 1-tap joining a Recent room) does not overwrite `hostIn`, `portIn`, `passIn`, or `host`/`port`/`password` in `files/eden/room.txt` (manual edits or the Recent `ic_edit` Fill button remain the only ways to update Direct Connect fields).
   - Joined rooms still save to `files/eden/recents.txt` on `CONNECTED` via `EdenRoomService`, with a backward-compatible `isPublic` flag (optional 6th column `0`/`1`, older 5-column entries default to `false`). Pass `isPublic` into `EdenRoomService.connect(...)` (`true` from Public browse, `e.isPublic` from 1-tap Recent rooms, `false` from Direct Connect) so rejoining a public room from Recents preserves its compact `"Public"` chip.
   - Editing **Username** inside the Public room confirm modal updates `userIn` and reads `EdenRoomConfig prev = EdenRoom.read(this)` to save only the updated `username` into `files/eden/room.txt` (preserving saved `host`, `port`, and `password` without touching unsubmitted `hostIn`/`portIn`/`passIn` inputs).
2. **Unified Public room confirm modal (`dev.peanuts.ui.Sheet`) with inline Connect loading:**
   - Clicking any public room (open or locked) opens one confirmation `Sheet` showing the room name, game/player count summary, pre-filled **Username** field (validated inline with `EdenRoomConfig.usernameError(...)`), **Password** field (shown only when `r.hasPassword == true`, auto-focused with keyboard only for locked rooms, validated inline), an inline error banner, and **Connect** / **Cancel** buttons.
   - Tapping **Connect** keeps the modal open with inline loading (`ProgressBar` + `"Connecting..."` inside the modal, **Connect** and inputs disabled, **Cancel** calls `EdenRoomService.disconnect(this)` only when connecting; before connecting, **Cancel** simply dismisses). On `FAILED`, the modal stays open and shows the error inline (suppressing `publicConnectErrorBox` behind it) so the user can retry immediately; cancelling/dismissing the modal after a failure calls `EdenRoomService.clearFailure()` so no stale banner leaks onto Public browse. On `CONNECTED`, it auto-dismisses and enters Lobby.
   - Lifecycle fallback (`onStop()`/`onDestroy()`): always dismiss modals safely without leaking a window or aborting an in-flight connection; if the user returns while still `CONNECTING` (modal gone), reuse the `"Joining room"` connecting dialog (and if `FAILED` while modal is closed, show the error in `publicConnectErrorBox` or `connectErrorBox`).
3. **Direct Connect & 1-tap Recent room connecting modal (`EdenLobbyActivity`):**
   - Keep the existing `"Joining room"` `Sheet` spinner modal (`Cancel` calls `EdenRoomService.disconnect(this)`) for both Direct Connect and 1-tap Recent rooms so the Connect card stays clean with no extra inline Cancel button.
4. **Public browse session cache & return-on-disconnect (`EdenLobbyActivity`):**
   - Cache fetched `publicRooms` in `EdenLobbyActivity` (`publicLoaded = true` on success) while navigating between Connect, Public browse, and Lobby without refetching on every visit (`Refresh` and Lobby URL changes still force a fresh fetch; returning to the Library finishes `EdenLobbyActivity` and clears the cache automatically).
   - Track `returnToPublicOnLeave` (`true` when joining from Public browse): disconnecting within the same `EdenLobbyActivity` session returns directly to Public browse with the cached list intact (while also refreshing Recent rooms for when the user returns to Connect).

---

### Phase 5.4 (Done): Room Ping (Public Confirm Modal & Direct Connect)
1. **Native ENet UDP Ping (`engine/peanuts/coop_eden/eden_lobby.{h,c}`, `eden_lobby_jni.c`, `EdenLobbyNative.java`):**
   - Add `eden_lobby_ping_set_gen(uint64_t gen)` (monotonic max into a process-wide `atomic_uint64_t` in C) and `eden_lobby_ping(host, port, timeout_ms, gen)` (read-only check against that counter).
   - Validate `host` (`ce_valid_host_chars`) and `port` (`1..65535`), check `cur == gen` before DNS, resolve via `enet_address_set_host` + `ce_valid_unicast_ipv4` **before** starting `now_ms()` so DNS latency does not inflate ping, and re-check `cur == gen` right after DNS.
   - Use an isolated ephemeral `ENetHost` (`enet_host_create(NULL, 1, 1, 0, 0)`), call `enet_host_connect`, and poll `enet_host_service` in ~50 ms slices up to `2500 ms`; break immediately and return `-1` if `cur != gen`, `enet_host_service(...) < 0`, or `ev.type == ENET_EVENT_TYPE_DISCONNECT`.
   - On `ENET_EVENT_TYPE_CONNECT`: measure `rtt = max(1, now_ms() - t0)`, immediately call `enet_peer_disconnect_now(peer, 0)` (which flushes internally; **never sending `CE_ID_JOIN_REQUEST`**, so zero join/leave spam in room chat and works on password-locked rooms), destroy the ephemeral host, and return `rtt`. Return `-1` on unreachable, timeout, cancel, socket error, or invalid input.
2. **Public Room Confirm Modal Ping (`EdenLobbyActivity.java`):**
   - Add a compact row right under the room summary in `onPublicRoomClicked(EdenPublicRoom r)`: left side shows live ping status (`Ping: checking…`, `Ping: 38 ms`, `Ping: unreachable`, or `Ping: —`) and right side shows a compact `PUi.Kind.TONAL` **`Re-ping`** button (disabled while a ping is in flight or while `Connecting…`: `setPublicModalBusy` sets `publicModalRePingBtn.setEnabled(!busy && !publicModalPinging)` so late `OFF`/`FAILED` state callbacks never re-enable `Re-ping` mid-probe).
   - **Auto-ping on modal open**, color-coded with Peanuts theme colors (`<= 50 ms`: `pn_leaf` green, `51–150 ms`: `pn_accent` amber, `> 150 ms` or `unreachable`: `pn_danger` red, `checking…` / `—`: `pn_text_2` muted). Keep **Connect** enabled regardless of ping state.
   - Run pings via one shared helper (`startPing(...)` + `applyPingResult(...)`) on a dedicated `pingExec = Executors.newFixedThreadPool(2)` (shut down in `onDestroy()` alongside `httpExec`) so pings never block Public rooms `Refresh` and a new room never waits behind a cancelled room stuck in DNS.
   - Guard with a process-wide `static final AtomicLong PING_GEN`: the UI thread increments it and calls `EdenLobbyNative.setPingGen(gen)` synchronously *before* submitting each probe, and on cancel (**Connect**, **Cancel**/dismiss, `onStop()`/`onDestroy()`) **only when a ping is actually in flight (`publicModalPinging || directPinging`)** so typing or pressing Back never loads `libnxeden.so` or makes JNI calls unnecessarily. When **Connect** cancels an in-flight ping, clear `publicModalPinging = false` and set `Ping: —` (muted) so a failed join cleanly re-enables `Re-ping` without sticking on `checking…`.
3. **Direct Connect Manual Ping (`EdenLobbyActivity.java`, Option A):**
   - Place a **`Ping`** (`PUi.Kind.TONAL`, `weight=1`) button beside **`Connect`** (`PUi.Kind.PRIMARY`, `weight=2`) in a compact **2:1 row** (manual tap only — zero auto-ping on open or while typing).
   - Tapping **`Ping`** validates `hostIn` (`EdenRoomConfig.hostError`) and `portIn` (`EdenRoomConfig.portError`) only (Username/Password not required), disables `Ping` while probing, and shows a collapsible status line directly below the `Connect / Ping` row (hidden `View.GONE` by default so the Connect card keeps zero extra height when unused and buttons never shift upward under the finger), reusing the shared `startPing(...)` / `applyPingResult(...)` helper (`<= 50 ms` green, `51–150 ms` amber, `> 150 ms` or `unreachable` red).
   - Editing `hostIn` or `portIn` (including Recent `ic_edit` Fill) cancels any active Direct Connect ping (touching JNI only if `directPinging`), re-enables `Ping`, and hides the stale result (`View.GONE`). Tapping `Connect`, a 1-tap Recent room, `Browse public rooms`, or `onStop()`/`onDestroy()` also cancels any in-flight Direct Connect ping, clears its busy flag, and hides `checking…` if incomplete.

---

### Phase 6 (Planned): QoL, Reliability & Native Test Automation
1. **6.1 — Live In-Room Ping:**
   - **Native (`engine/peanuts/coop_eden/eden_lobby.{h,c}`, `eden_lobby_jni.c`):** Add `int rtt_ms` (`-1` when unavailable) to `eden_lobby_snapshot_t`, read from the thread-local ENet peer `t.peer->roundTripTime` (zero extra packets) while `CONNECTED`, throttled to ~2 s updates. Reset `rtt_ms = -1` after every `memset(&l->snap, 0, ...)` and on disconnect/drop/fail so it never flashes `0 ms` green. Append as an optional 10th column on the `H` snapshot line.
   - **UI (`EdenLobbyState.java`, `EdenLobbyActivity.java`, `EdenRoomTab.java`):** Parse `rttMs` (default `-1`), display `42 ms` (color-coded `<= 50 ms` green, `51–150 ms` amber, `> 150 ms` red) in the Lobby header and in-game `EdenRoomTab` subtitle (`Connected · 42 ms`), and append `· 42ms` to the Overlay text (`3/8 · 42ms`, keeping `Hud.room(text, level)`'s existing single state color so `Hud.java` stays untouched).
   - **No full-list redraws on ping ticks:** Track ping changes separately from chat/member `version` (e.g., update header/subtitle ping when `rttMs` changes, and rebuild member/chat views only when `version` or `state` changes) so 2 s ping updates never tear down up to 200 chat `TextView`s or jank scroll position.
2. **6.2 — In-Game 1-Tap Reconnect:**
   - **Service & IPC (`EdenRoomService.java`, `EdenInGameOverlay.java`):** Transient network drops already auto-retry every 3 s in `EDEN_LOBBY_RECONNECTING`; this covers fatal disconnects (`EDEN_LOBBY_FAILED`, e.g., room closed or kicked). Store `activeNick` alongside `activeHost`/`activePort`/`activePass`/`activePublic` (cleared on explicit Disconnect or app exit). Route `MSG_RECONNECT` through `EdenRoomService.connect(this, ...)` (so `startService` marks the service started again after `stopSelf()`, preventing Android from destroying it when exiting the game). Send a `can_reconnect` boolean in `MSG_STATUS` (cleared on explicit Disconnect and `onServiceDisconnected`).
   - **Fast IPC re-attach (`engine/peanuts/coop_eden/eden_room.c`):** Keep the 10 s retry backoff after a refusal packet only for direct ENet mode (`!n->ipc[0]`); in IPC mode (`n->ipc[0]`), use a short retry delay (e.g. `500 ms`, matching `drop()`) so `:game` re-attaches promptly instead of staying dead for up to 10 s after `EdenRoomService` reconnects.
   - **UI (`EdenRoomTab.java`):** When `FAILED`/`OFF` and `canReconnect` is true, show a 1-tap `Reconnect` button directly in `EdenRoomTab` so players can rejoin mid-game without returning to the Library.
3. **6.3 — Public Rooms "My Games" Filter & Sort:**
   - **Model (`EdenPublicRoom.java`):** Extend `filter(...)` with an optional `Set<Long> installedTitleIds` filter (matching `r.preferredGameId`) and a `Sort` mode (`DEFAULT`, `MOST_PLAYERS`, `OPEN_FIRST`). Pure Java, covered by `EdenPublicRoomJvmTest`.
   - **UI (`Library.java`, `EdenRoom.java`, `EdenLobbyActivity.java`):** Hand the live scanned title IDs from `dev.peanuts.ui.Library.handToRooms(...)` directly into `EdenRoom` (reusing Home's scan across custom Build folders, packs beside dumps, and unbuilt dumps — avoiding fragile `packs/` folder scanning and keeping both `dev/peanuts/local/` and `MainActivity.java` completely untouched). Add a `My games` toggle chip alongside `Open` / `Not full`, and a compact sort chip.
4. **6.4 — Pinned / Favorite Rooms:**
   - **Store (`EdenRecentRooms.java`):** Add a backward-compatible optional 7th column `pinned` (`0`/`1`, defaulting to `false` for 5/6-column files) and `togglePin(...)`. Apply `MAX_RECENT = 10` only to *unpinned* entries in `record()`, `togglePin()` (trimming excess unpinned rooms when unpinning), `serialize()`, and `parse()` (using a separate higher sanity cap on total rows in `parse()` so pinned rooms past 10 are never dropped on save/reload). Preserve the existing `pinned` flag when deduplicating in `record()`, and keep pinned rooms sorted ahead of unpinned entries in both `record()` and `togglePin()`. Covered by `EdenRecentRoomsJvmTest`.
   - **UI (`EdenLobbyActivity.java`):** Add a compact pin toggle button on each Recent room row alongside Fill (`ic_edit`) and Remove (`ic_close`).
5. **6.5 — Wire Native C Tests into `tests/test_eden.py`:**
   - Add a `Native` test class in `tests/test_eden.py` to compile and run `t_eden_dispatch`, `t_coop_eden`, and `t_eden_lobby` against vendored `third_party/zstd/zstddeclib.c` and `third_party/enet/*.c` (requiring only `cc`, no system `libzstd-dev`), skipping `t_eden_lobby` when `sys.platform != 'linux'` (abstract `AF_UNIX` sockets).
   - Add a second-peer chat broadcast receipt assertion to `engine/peanuts/coop_eden/tests/t_eden_lobby.c`.

---

### Phase 7 (Pending / Deferred): Host Eden Room on Android
- Add in-app **Host Room** tab/mode backed by `EdenRoomService` + `eden_server.c` (room name, max slots, port, optional password, host kick/ban controls).

### Known Limitations
- **Public room chat drops:** Some public room servers silently drop chat messages while still relaying join/leave events. Eden's room protocol (`room.cpp`) never echoes a sender's own `IdChatMessage` back and defines no rejection packet, so sent messages always appear locally. Self-hosted Eden rooms and other public rooms work as expected.
- **Empty `IdJoinRequest.token`:** `eden_lobby.c` sends `""` (matching Eden PC's public lobby join in `src/yuzu/multiplayer/lobby.cpp`). `api.ynet-fun.xyz` does not issue real external JWTs (`/jwt/internal` returns a dummy value, `/jwt/external/<guid>` returns an empty body), so no web-token field is included.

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
| **Phase 5.1: SidePanel & Game Version** | `t_eden_lobby` (`game_version` round-trip in `SetGameInfo` + `RoomInformation`), `EdenLobbyStateJvmTest` (`gameVersion` + `gameDisplay()`), `test_ingame_menus.py`, `test_dialogs.py`, `test_docs.py` | All assertions pass; `Players` tab shows live Eden Players + Chat + Send + Disconnect in-game, and both Library Lobby and SidePanel show `Game (X.Y.Z)` |
| **Phase 5.2: Public Rooms & Recents** | `EdenPublicRoomJvmTest` (lobby URL normalization/validation, host/port validation, filter/search/sanitize), `EdenRecentRoomsJvmTest` (dedupe/cap/escaping tabs+newlines+backslashes round-trip), `test_dialogs.py`, `test_docs.py` | All assertions pass; public browser stays closed by default, supports editable lobby URL (default `api.ynet-fun.xyz/lobby`), rejects malformed/wrong-schema responses safely with loading/error/1 MB cap, recents save with `roomName` + password, `files/eden` excluded from cloud backup, and Lobby header uses compact 1-tap icon Disconnect |
| **Phase 5.3: Confirm Modal & Inline Connect** | `EdenRecentRoomsJvmTest` (backward-compatible 5-col + 6-col `isPublic` round-trip), `test_dialogs.py`, `test_docs.py`, `compileReleaseJavaWithJavac`, and on-device check | Public/Recent joins leave Direct Connect `host`/`port`/`password` untouched (syncing edited Username and tagging public Recents with a `"Public"` chip), Public modal handles open & locked rooms with inline Connect loading/errors + lifecycle fallback, Direct Connect & 1-tap Recents keep the `"Joining room"` modal, and Public browse caches within `EdenLobbyActivity` and returns on disconnect |
| **Phase 5.4: Room Ping (Public Modal & Direct Connect)** | `t_eden_lobby` (ENet ping loopback: live `eden_server` returns `>= 1 ms` with `0` members/chat added, unreachable port returns `-1`, invalid host returns `-1`, mid-flight cancel exits promptly), `test_dialogs.py`, `test_docs.py`, and on-device check | Public confirm modal auto-pings via ENet UDP with `Re-ping` (no room join/chat spam, works on open & locked rooms); Direct Connect adds a 2:1 `Connect` / `Ping` row with on-demand ping and collapsible status line cleared on host/port edit; both color-code `<= 50 ms` green / `51–150 ms` amber / `> 150 ms` or unreachable red, never block Connect, and cancel cleanly |
| **Phase 6: QoL, Reliability & Native Tests** | `t_eden_lobby` (live `rtt_ms` reset to `-1` on drop + second-peer chat broadcast), `t_coop_eden` / `eden_room.c` (500 ms IPC retry backoff after refusal), `EdenLobbyStateJvmTest` (`rttMs`), `EdenPublicRoomJvmTest` (`installedTitleIds` + `Sort`), `EdenRecentRoomsJvmTest` (7th-col `pinned`, preserve-on-`record`, pinned-first sort, >10 total rows survive serialize/parse), `tests/test_eden.py` (vendored zstd/ENet `Native` + `Jvm` + `Wiring`), and on-device check | Live ping updates in Lobby/Tab/Overlay without rebuilding chat/player views; in-game `Reconnect` keeps service started across game exit and re-attaches `:game` promptly; `My games` uses `Library.handToRooms` scan; pinned rooms stay at top and never evict; `test_eden.py` runs native C tests with only `cc` |
| **Device — Host (Phase 7)** | Deferred to Phase 7 | — |

---

## 5. Confirmed Decisions

1. **Settings Scope & UI Placement:** **Global settings** (stored in `files/eden/room.txt` for multi-process safety) — a **Multiplayer / Eden Room** button in `MainActivity.headerButtons()` (`HomeBar`, always visible in portrait & landscape) opening a **Join-only** modal with 4 fields: **Host (any IP or domain)**, **Port** (default `24872`), **Username**, and **Password (optional)**. No IP range blocking (LAN, Tailscale `100.*`, VPN, public IP, and domains all allowed). Peanuts Local stays completely untouched.
2. **Scope & Phasing:**
   - **v1 (Phases 1–4 — Done):** Minimal Join-only flow with global 4-field modal (`files/eden/room.txt`) and direct ENet in `:game`.
   - **Phase 5 (Done):** In-app `EdenRoomService` (`stopWithTask="true"`, no notification) + `AF_UNIX` bridge (`DM_EDEN_ROOM=ipc:<socket>`), full-screen `EdenLobbyActivity` replacing v1 modal (compact header badge `2/8`, virtual IP hidden), built-in Overlay `"Room"` item (`IconSpan.ROOM` in Pill/Table/Classic), and Peanuts Local UI controls kept visible-but-disabled while connected.
   - **Phase 5.1 (Done):** In-game `SidePanel` `Players` tab gets a `[ Local | Room ]` sub-tab bar (inactive mode disabled/greyed out, not hidden), showing `EdenRoomTab` (Players + Chat newest-first capped at `30` + Send dialog + Disconnect) in Eden mode and untouched `PlayersTab` in Local mode, plus `[HH:mm]` chat timestamps and game version (`Game (2.0.0)`) in both Library Lobby and SidePanel.
   - **Phase 5.2 (Done):** On-demand Public Room browser (`https://api.ynet-fun.xyz/lobby`, off by default, in-memory search/filters, editable URL), Recent joined rooms list (`files/eden/recents.txt` saving password for 1-tap rejoin), and compact 1-tap `ic_close` Disconnect icon button in `EdenLobbyActivity`.
   - **Phase 5.3 (Done):** Keep Direct Connect `host`/`port`/`password` untouched on Public/Recent joins (sync edited Username only), tag public rooms in Recents with a `"Public"` chip (`isPublic`), unified Public room confirm modal (`Sheet` with Username + conditional Password + inline Connect loading/error), keep the `"Joining room"` modal for Direct Connect & 1-tap Recents, in-Activity Public browse cache, and return to Public browse on disconnect.
   - **Phase 5.4 (Done):** Isolated ENet UDP ping (no `CE_ID_JOIN_REQUEST`, `<= 50 ms` green / `51–150 ms` amber / `> 150 ms` or unreachable red, never blocking Connect): auto-ping + `Re-ping` in the Public room confirm modal, plus manual `Ping` beside `Connect` (2:1 row) with a collapsible status line on Direct Connect.
   - **Phase 6 (Planned):** Live in-room ENet ping (`t.peer->roundTripTime` in Lobby, `EdenRoomTab`, and Overlay without full-list redraws), in-game 1-tap `Reconnect` (`MSG_RECONNECT` routed through `startService` + `can_reconnect` flag + 500 ms IPC backoff in `eden_room.c`), Public rooms `"My games"` filter (via `Library.handToRooms`) & sort, pinned/favorite rooms in `recents.txt` (preserved on rejoin, sorted first, unpinned-only cap across serialize/parse), and native C tests wired into `tests/test_eden.py` using vendored zstd/ENet.
   - **Phase 7 (Pending / Deferred):** Host Eden Room UI & server in `EdenRoomService`.
3. **In-Game Status (Phase 5):** Integrated into Peanuts' built-in Overlay (`Room`, using `IconSpan.ROOM` in Pill mode); in-game chat UI stays out of scope for Phase 5.
4. **Test APK Configuration:** Side-by-side custom app ID (`-PnxGenericHost=true -PnxAppId=custom -PnxLabel="Peanuts Eden"`).
