# QoL, Reliability & Native Test Automation

Companion plan to [README.md](README.md). Status: **Planned**.

## Goal

Add six quality-of-life, reliability, and test-automation improvements to Eden Room while preserving all boundaries in [README.md](README.md#contracts) (`engine/peanuts/coop/`, `app/src/main/java/dev/peanuts/local/`, `PlayersTab.java`, `SidePanel.java`, `Rail.java`, `MainActivity.java`, and `Hud.java` untouched).

---

## 1. Live In-Room Ping

- **Native (`engine/peanuts/coop_eden/eden_lobby.{h,c}`, `eden_lobby_jni.c`):**
  - Add `int rtt_ms` (`-1` when unavailable) to `eden_lobby_snapshot_t`.
  - While `CONNECTED`, read `t.peer->roundTripTime` from the thread-local ENet peer (zero extra packets), throttled to ~2 s updates.
  - Reset `rtt_ms = -1` after every `memset(&l->snap, 0, ...)` and on disconnect/drop/fail so it never flashes `0 ms` green.
  - Append `rtt_ms` as an optional 10th column on the `H` snapshot line.
- **UI (`EdenLobbyState.java`, `EdenLobbyActivity.java`, `EdenRoomTab.java`):**
  - Parse `rttMs` (default `-1`).
  - Display color-coded `42 ms` (`<= 50 ms` green, `51–150 ms` amber, `> 150 ms` red) in the `EdenLobbyActivity` Lobby header and in-game `EdenRoomTab` subtitle (`Connected · 42 ms`).
  - Append `· 42ms` to the Overlay text (`3/8 · 42ms` via `EdenLobbyState.roomHudText()`, keeping `Hud.room(text, level)`'s existing single state color so `Hud.java` stays untouched).
  - **No full-list redraws on ping ticks:** Update header/subtitle ping independently of chat/member `version` so 2 s ping updates never rebuild up to 200 chat `TextView`s or jank scroll position.

---

## 2. In-Game 1-Tap Reconnect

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

## 3. Public Rooms "My Games" Filter & Sort

- **Model (`EdenPublicRoom.java`):**
  - Extend `filter(...)` with an optional `Set<Long> installedTitleIds` filter (matching `r.preferredGameId`) and a `Sort` enum (`DEFAULT`, `MOST_PLAYERS`, `OPEN_FIRST`). Pure Java, JVM-testable.
- **UI (`Library.java`, `EdenRoom.java`, `EdenLobbyActivity.java`):**
  - Hand Home's live scanned title IDs from `dev.peanuts.ui.Library.handToRooms(...)` directly into `EdenRoom` (covers custom Build folders, packs beside dumps, and unbuilt dumps while keeping `dev/peanuts/local/` and `MainActivity.java` untouched).
  - Add a `My games` toggle chip alongside `Open` / `Not full`, plus a compact sort chip in `EdenLobbyActivity`.

---

## 4. Pinned / Favorite Rooms

- **Store (`EdenRecentRooms.java`):**
  - Add a backward-compatible optional 7th column `pinned` (`0`/`1`, defaulting to `false` for 5/6-column files) and `togglePin(current, host, port)`.
  - Apply `MAX_RECENT = 10` only to *unpinned* entries across `record()`, `togglePin()` (trimming excess unpinned rooms when unpinning), `serialize()`, and `parse()` (with a separate higher sanity cap on total rows in `parse()` so pinned rooms past 10 are never silently dropped on save/reload).
  - Preserve `pinned` when deduplicating in `record()`, and keep pinned entries sorted ahead of unpinned entries in both `record()` and `togglePin()`.
- **UI (`EdenLobbyActivity.java`):**
  - Add a compact pin toggle button on each Recent room row alongside Fill (`ic_edit`) and Remove (`ic_close`).

---

## 5. Wire Native C Tests into `tests/test_eden.py`

- Add a `Native` test class in `tests/test_eden.py` that compiles and runs `t_eden_dispatch`, `t_coop_eden`, and `t_eden_lobby` against vendored `third_party/zstd/zstddeclib.c` and `third_party/enet/*.c` (requires only `cc`, no system `libzstd-dev`), skipping `t_eden_lobby` when `sys.platform != 'linux'` (abstract `AF_UNIX` sockets).
- Add a second-peer chat broadcast receipt assertion to `engine/peanuts/coop_eden/tests/t_eden_lobby.c`.

---

## 6. Easier Room Sharing & Discovery (TBD)

- **7/10-char Crockford Base32 room code (TBD):** Case-insensitive, no symbols (`0-9A-Z` minus `I, L, O, U`), matching `dev.peanuts.local.RoomCode`'s alphabet. `7` chars for default port `24872`, `10` chars for custom port (covers all IPv4). Raw `ip:port` / hostname stays supported alongside it.
- **Copy invite link / clipboard chip (TBD):** `Copy invite` link (deep link scheme to pre-fill Direct Connect on tap) and/or a 1-tap clipboard paste chip when the clipboard holds an `ip:port`, room code, or invite link.
- **LAN mDNS / UDP broadcast discovery (TBD):** Advertise hosted rooms on the same Wi-Fi so nearby devices see them and join without typing an address.

---

## Verification Plan

| Layer | Check / Test | Pass Criteria |
|---|---|---|
| **Native C** | `t_eden_lobby`, `t_coop_eden`, `t_eden_dispatch` (via `tests/test_eden.py`) | Live `rtt_ms` populated on connect & reset to `-1` on drop; second-peer chat broadcast received; `500 ms` IPC retry backoff after refusal; compiles with only `cc` + vendored zstd/ENet |
| **JVM** | `EdenLobbyStateJvmTest`, `EdenPublicRoomJvmTest`, `EdenRecentRoomsJvmTest` | `rttMs` parsing/HUD formatting; `installedTitleIds` + `Sort`; 7th-col `pinned`, preserve-on-`record`, pinned-first sort, >10 total rows survive serialize/parse |
| **On-Device** | Lobby, Public rooms, Recents, In-game `EdenRoomTab` | Live ping updates without chat/player view jank; in-game `Reconnect` keeps service started across game exit & re-attaches `:game` promptly; `My games` & sort work; pinned rooms stay at top and never evict |
