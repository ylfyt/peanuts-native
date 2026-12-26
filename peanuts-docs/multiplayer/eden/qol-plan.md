# QoL, Reliability & Native Test Automation

Companion plan to [README.md](README.md). Status: **Planned** (remaining items).

## Goal

Finish the remaining quality-of-life, reliability, and test-automation improvements for Eden Room while preserving all boundaries in [README.md](README.md#contracts) (`engine/peanuts/coop/`, `app/src/main/java/dev/peanuts/local/`, `PlayersTab.java`, `SidePanel.java`, `Rail.java`, `MainActivity.java`, and `Hud.java` untouched).

---

## 1. In-Game 1-Tap Reconnect

- **Scope:** Transient network drops already auto-retry every 3 s in `EDEN_LOBBY_RECONNECTING`; this covers fatal disconnects (`EDEN_LOBBY_FAILED`, e.g., room closed or kicked).
- **Service & IPC (`EdenRoomService.java`, `EdenInGameOverlay.java`):**
  - Store `activeNick` alongside `activeHost`/`activePort`/`activePass`/`activePublic` (cleared on explicit Disconnect or app exit).
  - Add `MSG_RECONNECT` to the `Messenger` IPC and route it through `EdenRoomService.connect(this, ...)` (`startService`) so the service is marked started again after `stopSelf()` and is not destroyed when the user exits the game.
  - Send a `can_reconnect` boolean in `MSG_STATUS` (cleared on explicit Disconnect and `onServiceDisconnected`).
- **Fast IPC re-attach (`engine/peanuts/coop_eden/eden_room.c`):**
  - Keep the 10 s refusal backoff only for direct ENet mode (`!n->ipc[0]`); in IPC mode (`n->ipc[0]`), use a `500 ms` delay (matching `drop()`) so `:game` re-attaches right after `EdenRoomService` reconnects.
- **UI (`EdenRoomTab.java`):**
  - When `FAILED`/`OFF` and `canReconnect` is true, show a 1-tap `Reconnect` button directly in `EdenRoomTab` so players can rejoin mid-game without returning to the Library.

---

## 2. Pinned / Favorite Rooms

- **Store (`EdenRecentRooms.java`):**
  - Add a backward-compatible optional 7th column `pinned` (`0`/`1`, defaulting to `false` for 5/6-column files) and `togglePin(current, host, port)`.
  - Apply `MAX_RECENT = 10` only to *unpinned* entries across `record()`, `togglePin()` (trimming excess unpinned rooms when unpinning), `serialize()`, and `parse()` (with a separate higher sanity cap on total rows in `parse()` so pinned rooms past 10 are never silently dropped on save/reload).
  - Preserve `pinned` when deduplicating in `record()`, and keep pinned entries sorted ahead of unpinned entries in both `record()` and `togglePin()`.
- **UI (`EdenLobbyActivity.java`):**
  - Add a compact pin toggle button on each Recent room row alongside Fill (`ic_edit`) and Remove (`ic_close`).

---

## 3. Wire Native C Tests into `tests/test_eden.py`

- Add `t_eden_dispatch`, `t_coop_eden`, and `t_eden_lobby` to the `Native` test class in `tests/test_eden.py`, compiled against vendored `third_party/zstd/zstddeclib.c` and `third_party/enet/*.c` (requires only `cc`, no system `libzstd-dev`), skipping `t_eden_lobby` when `sys.platform != 'linux'` (abstract `AF_UNIX` sockets).
- Add a second-peer chat broadcast receipt assertion to `engine/peanuts/coop_eden/tests/t_eden_lobby.c`.

---

## 4. LAN mDNS Discovery (`_peanuts-eden._udp`, Optional / Pending)

- Self-contained in `dev/peanuts/eden/` (zero changes to `dev/peanuts/local/`); reuses existing `CHANGE_WIFI_MULTICAST_STATE` permission in `AndroidManifest.xml`.
- **TXT record (`EdenLanTxt.java`, pure Java, strictly validated):** Service type `_peanuts-eden._udp`, service name `Eden-<8 random hex>`. Fields: `v=1`, `n=<roomName>` (`<= 64B` UTF-8), `c=<count>/<slots>`, `p=<port>`, `l=0|1` (password locked), `h=<hostNick>` (optional, `<= 20B`).
- **Host beacon (`EdenLanBeacon.java`, owned by `EdenRoomService`):** Starts when `hostStart` succeeds, updates throttled when player count changes, and stops on `stopAll()`, `failHost()`, `onTaskRemoved()`, and `onDestroy()`. Runs in `EdenRoomService` (main process) so it stays advertised while playing in `:game`. Acquires a Wi-Fi multicast lock only on API 31-32 and API 33 before T extensions 7.
- **Guest browser (`EdenLanBrowser.java`, owned by `EdenLobbyActivity`):** Active only while `EdenLobbyActivity` is in the foreground on the Hub (stops in `onStop()` and when entering Lobby or Public rooms). Uses `registerServiceInfoCallback` on API 34+ and serialized `resolveService` on API 31-33, with a `2000 ms` lost grace window so count re-registrations never flicker. Filters out this device's own IPs and non-LAN IPv4 addresses.
- **Hub UI:** **"Nearby on Wi-Fi"** card right above `Recent rooms` (hidden when empty). Shows room name, lock icon (if `l=1`), `count/slots` chip, and `ip:port`. Tapping an open room connects in 1 tap; tapping a locked room opens Direct Connect pre-filled with focus on Password.

---

## Verification Plan

| Layer | Check / Test | Pass Criteria |
|---|---|---|
| **Native C** | `t_eden_lobby`, `t_coop_eden`, `t_eden_dispatch` (via `tests/test_eden.py`) | Second-peer chat broadcast received; `500 ms` IPC retry backoff after refusal; compiles with only `cc` + vendored zstd/ENet |
| **JVM & Wiring** | `EdenRecentRoomsJvmTest`, `EdenLanTxtJvmTest` (when un-deferred), `tests/test_eden.py` | 7th-col `pinned`, preserve-on-`record`, pinned-first sort, >10 total rows survive serialize/parse; mDNS TXT encode/decode (when un-deferred) |
| **API 31-35** | `packer/tests/test_android_api31.py`, `scripts/check-min-api.py` | Any API 33/34 `SdkExtensions` & `NsdManager` calls guarded |
| **On-Device** | Recents, In-game `EdenRoomTab`, Nearby on Wi-Fi | In-game `Reconnect` keeps service started across game exit & re-attaches `:game` promptly; pinned rooms stay at top and never evict; Nearby on Wi-Fi discovers hosted room on LAN & joins |
