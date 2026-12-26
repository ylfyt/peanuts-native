# E6: In-Game Chat & Room Pop-ups (TBD)

Companion note to [README.md](../README.md). Status: **TBD**.

## Goal

Explore surfacing live Eden Room chat messages (and optionally room status events like reconnecting/disconnected) over gameplay using Peanuts Native's existing in-game notification system (`dev.peanuts.ui.Popups`).

## Short Analysis

- **Built-in UI already exists (`dev.peanuts.ui.Popups` + `PopupQueue`):**
  - Renders non-blocking cards over `GameActivity` (touches and controller input pass through) and automatically honors **Settings > App > Pop-ups** (on/off, screen edge/corner, duration, size, max stacked, and sound).
  - Supports `info`, `success`, `warning`, sticky `hold`/`end`, and a `weak` signal badge.
- **1-line vs 2-line queue behavior (`PopupQueue.java`):**
  - **2-line (`Popups.info(a, sender, msg, key)`):** `PopupQueue` treats two-line cards as "big", so only one shows at a time (each new message replaces the previous card).
  - **1-line (`Popups.info(a, sender + ": " + msg, key)`):** short messages stack up to 4 at once (per user setting).
- **Spam & sound control in busy public rooms:**
  - Without a shared `key`, active public rooms can fill `PopupQueue`'s 32-item queue and repeatedly trigger pop-ups and sounds long after a chat burst ends.
  - Reusing a shared key (e.g. `"eden-chat"`) slides the new text into the active card in place (`retext()`) without re-playing the pop-up sound or building a backlog.
- **IPC cost:**
  - `EdenRoomService` currently omits full snapshots while `EdenRoomTab` is closed (`watchedClients` empty). Pushing only newly arrived chat items (e.g. a lightweight `MSG_CHAT` event tracking the last seen chat ID) avoids streaming full room snapshots on every ping/member update.
- **Sensible defaults to decide before implementing:**
  - Skip system join/leave spam and self-sent messages; suppress pop-ups while `EdenRoomTab` is open and visible.
  - Open choices: 2-line single card vs 1-line stacked; whether to also show room status events (`hold` on `RECONNECTING`, `warning` on `FAILED`, `success` on reconnected); whether to add a dedicated Eden chat pop-up toggle or rely solely on **Settings > App > Pop-ups**.
