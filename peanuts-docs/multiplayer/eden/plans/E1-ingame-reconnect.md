# E1: In-Game 1-Tap Reconnect

Companion plan to [README.md](../README.md). Status: **Planned**.

## Goal

Let a player rejoin a room in 1 tap directly from the in-game `EdenRoomTab` after a fatal disconnect (`EDEN_LOBBY_FAILED`, e.g. room closed or kicked) without leaving the game to the Library, while preserving all boundaries in [README.md](../README.md#contracts).

*(Transient network drops already auto-retry every 3 s in `EDEN_LOBBY_RECONNECTING`.)*

## Plan

- **Service & IPC (`EdenRoomService.java`, `EdenInGameOverlay.java`):**
  - Store `activeNick` alongside `activeHost`/`activePort`/`activePass`/`activePublic` (cleared on explicit Disconnect or app exit; guest rooms only).
  - Add `MSG_RECONNECT` to the `Messenger` IPC and route it through `EdenRoomService.connect(this, ...)` (`startService`) so the service is marked started again after `stopSelf()` and is not destroyed when the user exits the game.
  - Send a `can_reconnect` boolean in `MSG_STATUS` (cleared on explicit Disconnect and `onServiceDisconnected`).
- **Fast IPC re-attach (`engine/peanuts/coop_eden/eden_room.c`):**
  - Keep the 10 s refusal backoff only for direct ENet mode (`!n->ipc[0]`); in IPC mode (`n->ipc[0]`), use a `500 ms` delay (matching `drop()`) so `:game` re-attaches right after `EdenRoomService` reconnects.
- **UI (`EdenRoomTab.java`):**
  - When `FAILED`/`OFF` and `canReconnect` is true, show a 1-tap `Reconnect` button directly in `EdenRoomTab`.

## Verification

- **Native C (`t_eden_lobby` / `t_coop_eden`):** `500 ms` IPC retry backoff after refusal.
- **On-Device:** Fatal disconnect mid-game shows `Reconnect` in `EdenRoomTab`; tapping it reconnects, keeps `EdenRoomService` started across game exit, and re-attaches `:game` promptly.
