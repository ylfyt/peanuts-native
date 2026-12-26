# E1: In-Game 1-Tap Reconnect

Companion plan to [README.md](../README.md). Status: **Done**.

## Goal

Let a guest player rejoin their last room in 1 tap directly from the in-game `EdenRoomTab` after either a fatal disconnect (`EDEN_LOBBY_FAILED`, e.g. room closed, kicked, or connect timeout) or a manual **Disconnect** in-game, without leaving the game to the Library, while preserving all boundaries in [README.md](../README.md#contracts).

*(Transient network drops already auto-retry every 3 s in `EDEN_LOBBY_RECONNECTING`. Hosting mode stays excluded: closing a hosted room does not offer a guest reconnect.)*

## Plan

### 1. Service & Messenger IPC (`EdenRoomService.java`)

- **Track guest target:** store `activeNick` alongside `activeHost`, `activePort`, `activePass`, and `activePublic` in `ACTION_CONNECT`.
  - Add helpers `canReconnectTarget()` (`!hosting && !activeHost.isEmpty()`) and `clearActiveTarget()`.
  - Call `clearActiveTarget()` on `ACTION_HOST`, `failHost()`, `ACTION_DISCONNECT` (disconnect from Library / host notification), `onTaskRemoved()`, and native connect start failure (`r != 0`).
  - Refactor `stopAll()` into `stopAll(boolean clearTarget)`:
    - `ACTION_DISCONNECT` calls `stopAll(true)`.
    - `MSG_DISCONNECT` (manual disconnect from in-game `EdenRoomTab`) calls `stopAll(false)` so guest room credentials remain in memory while `:game` stays bound (host mode already has `activeHost == ""`, so `canReconnectTarget()` is `false`). When the user exits the game and `:game` unbinds after `stopSelf()`, Android destroys the service and drops the in-memory target.
- **Add `MSG_RECONNECT = 7`:**
  - If `pendingConnect || currentState.isSessionOpen() || !canReconnectTarget()`:
    - When `!currentState.isSessionOpen()` and `msg.replyTo != null`, push current state back to `msg.replyTo` so a disabled `reconnectBtn` recovers cleanly instead of waiting indefinitely.
    - Return without starting a new connection.
  - Route through `EdenRoomService.connect(EdenRoomService.this, activeHost, activePort, activeNick, activePass, activePublic)` (`startService`) so Android marks the service as started again after `stopSelf()` and does not destroy it when the user later exits the game.
  - When `connect(...)` returns `true`, set `pendingConnect = true` immediately so a second `MSG_RECONNECT` queued before `onStartCommand()` runs cannot start a duplicate reconnect.
  - When `connect(...)` returns `false`, move `currentState` to `EdenLobbyState.FAILED` with a bumped `version` and `"Could not reconnect. Return to Library to rejoin."`, update `currentRaw` with the shared 1-line `H` snapshot header helper, and call `dispatchState(...)`.
- **Send `can_reconnect` in `MSG_STATUS`:**
  - Include `b.putBoolean("can_reconnect", canReconnect)` on every `MSG_STATUS` push (`MSG_REGISTER`, `MSG_WATCH`, and `dispatchState`).
- **Avoid `OFF` flicker on reconnect start:**
  - Add a small `headerSnapshot(EdenLobbyState s)` helper (sanitizing `\t`/`\r`/`\n` in `roomName`, `error`, `address`, and `nick`).
  - In `ACTION_CONNECT`, normalize `activeNick = nick != null ? nick : ""` and populate `currentRaw = headerSnapshot(currentState)` using normalized `activeHost`/`activeNick` instead of raw intent extras or `""`, so a watching `EdenRoomTab` switches straight to `Connecting...` without flashing `OFF` or `"null"` while `IO.execute(...)` starts the native thread.

### 2. In-Game Overlay Link (`EdenInGameOverlay.java`)

- Bind with `Context.BIND_AUTO_CREATE` (instead of `0`) inside `bind()` so `EdenRoomService` stays bound and alive across `stopSelf()` on `FAILED` / `MSG_DISCONNECT` until `:game` exits and unbinds (still only attached when Eden mode is active).
- Track `private volatile boolean canReconnect;` updated from `b.getBoolean("can_reconnect", false)` on every `MSG_STATUS`, and cleared to `false` in `onServiceDisconnected()`.
- In `MSG_STATUS` when `"snapshot"` is absent and `msg.arg1 == EdenLobbyState.FAILED`, clear `hosting = false`, set `lobbyState` to a minimal `FAILED` state (`version = 0`), and notify listeners so reopening `EdenRoomTab` never flashes a stale `CONNECTED` room before `MSG_WATCH` delivers the full snapshot (`version > 0`).
- Expose `public boolean canReconnect()` and `public boolean reconnect()` (no-op returning `false` if `service == null || !canReconnect`; otherwise sends `MSG_RECONNECT`).
- In `disconnect()`:
  - Capture `boolean wasHosting = hosting;` before resetting `hosting = false`.
  - Send `MSG_DISCONNECT`. If the binder send fails (falling back to `EdenRoomService.disconnect(activity)`) or `wasHosting` is true, set `canReconnect = false`. Otherwise keep `canReconnect` intact for the guest room (confirmed by the service's `MSG_STATUS` reply).

### 3. In-Game UI (`EdenRoomTab.java`)

- Create a full-width `reconnectBtn` (`"Reconnect"`) in the constructor right below `actionsRow` so `SidePanel`'s `style` pass styles it identically to `sendBtn` / `disconnectBtn`.
- Visibility & tap behavior:
  - When `s.isSessionOpen()`: show `actionsRow` (`Send message`, `Disconnect`), hide `reconnectBtn`.
  - When `!s.isSessionOpen() && canReconnect`: hide `actionsRow`, show and enable `reconnectBtn`.
  - When `!s.isSessionOpen() && !canReconnect`: hide both.
  - On `reconnectBtn` click: disable `reconnectBtn` immediately to block double-taps, call `overlay.reconnect()`, and re-enable if `reconnect()` returns `false`.
- Subtitle text when `!s.isSessionOpen()`:
  - If `!s.error.isEmpty()`: show `s.error` in `Look.BAD`.
  - Else if `canReconnect`: show `"Disconnected from room. Tap Reconnect to rejoin."` in `Look.QUIET`.
  - Else: show `"Not in a room. Return to Library to rejoin or switch to Local."` in `Look.BAD`.
- Re-render guard in `onLobbyState()`:
  - Track `lastCanReconnect` and `lastIsHost` alongside `last` so changes to `canReconnect` or `isHost` always trigger `render(s)` even when `s.version == last.version && s.state == last.state` (e.g. `onServiceDisconnected()`).
  - Inside the `sameContent` early-return branch, re-enable `reconnectBtn` whenever `!s.isSessionOpen() && canReconnect` so a skipped `MSG_RECONNECT` reply never leaves the button stuck disabled.

### 4. Fast IPC Re-Attach (`engine/peanuts/coop_eden/eden_room.c`)

- In `on_receive()`'s refusal handler, split `retry_at` by mode:
  - IPC mode (`n->ipc[0]`): `t->retry_at = now_ms() + 500;` (matching `drop()`), so `:game` re-attaches right after `EdenRoomService` reconnects instead of waiting 10 s after `CE_ID_CLOSE_ROOM` / kick.
  - Direct ENet mode (`!n->ipc[0]`): keep `t->retry_at = now_ms() + 10000;`.

## Verification

- **Native C (`engine/peanuts/coop_eden/tests/t_eden_lobby.c`):**
  - Verify manual `eden_lobby_disconnect()` followed by `eden_lobby_connect()` re-attaches `:game` over `ipc:...` in under 2 s.
  - Because `eden_host` intentionally ignores kick/close on loopback (`127.0.0.1`), attach a `:game` IPC node to a local `AF_UNIX` listener, send `CE_ID_JOIN_SUCCESS`, then send `CE_ID_HOST_KICKED` and assert the node drops its IP and reconnects in `400..2000 ms` (proving the 500 ms IPC backoff replaced the 10 s delay).
- **Python / Docs / Build checks:**
  - `PN_SKIP_LINT=1 python3 -m unittest tests/test_eden.py packer/tests/test_docs.py packer/tests/test_android_api31.py`
  - `ANDROID_HOME=/tmp/android-sdk make dev`
- **On-Device:**
  - **Fatal disconnect:** host closes room or kicks guest mid-game -> `EdenRoomTab` shows error + `Reconnect`; host reopens -> tap `Reconnect` -> room reconnects, `:game` re-attaches within ~1 s, and exiting the game keeps `EdenRoomService` alive.
  - **Manual disconnect:** guest taps `Disconnect` in `EdenRoomTab` -> shows `Reconnect` -> tap `Reconnect` -> rejoins room and re-attaches `:game`.
  - **Host mode:** host taps `Close room` in `EdenRoomTab` -> no `Reconnect` button shown.
