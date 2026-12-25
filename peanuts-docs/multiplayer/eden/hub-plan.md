# Eden Room Hub & `Sheet` Modals Redesign

Companion plan to [README.md](README.md). Status: **Implemented**.

## Goal

Replace the form-first Connect screen in `EdenLobbyActivity.java` with a clean **Hub / Dashboard** so frequent actions (1-tap Recent rejoin, Browse Public, Direct Connect, and future Host a Room) are front and center without a 4-field IP form or keyboard clutter on open. Keep `EdenRoomConfig`, `EdenRoomService`, `files/eden/room.txt`, `files/eden/recents.txt`, and all native C code unchanged.

---

## 1. Responsive Layout (Smartphone & Tablet)

Design the Hub, Public rooms, Lobby, and `Sheet` modals to feel natural on both **smartphones** (portrait & landscape) and **tablets** (e.g. wide landscape screens):

- **Hub action tiles:** 2-column grid on narrow/phone widths (`< 600 dp`), expanding cleanly to a 3-column row on wide/tablet screens (`>= 600 dp`) once **Host a Room** is added, with balanced spacing and full-width comfortable tap targets.
- **Content width & scrolling:** Cap/center content width cleanly on wide tablet screens (matching Peanuts' `PUi` card proportions so rows don't stretch awkwardly edge-to-edge) while keeping full-width cards on phones.
- **Landscape keyboard safety:** Pass a plain `LinearLayout` to `Sheet.setView(...)` — do **not** wrap modal bodies in a nested `ScrollView`, since `dev.peanuts.ui.Sheet` already wraps its message and custom view in one scrolling column (`Sheet.scrolling()`).

---

## 2. Header — Shared Username Pill (`EdenLobbyActivity.buildHeader`)

- Visible on the Hub screen (hidden in Public browse and Lobby): a compact clickable chip in the header trailing area (`ylfyt ✎`, or `Auto name ✎` when blank).
- Tapping it opens an **Edit Username `Sheet`** (`4–20 chars`, blank = auto `Peanuts-XXXX`), validated with `EdenRoomConfig.usernameError(...)` and saved to `files/eden/room.txt` while preserving saved `host`, `port`, and `password`.
- Direct Connect, 1-tap Recent joins, Public rooms, and future Host Room all read this shared username (keep a shared `savedUsername` field in `EdenLobbyActivity` and refresh the header pill whenever it changes — redirecting the existing `userIn` callers in `onPublicRoomClicked`, Public confirm modal sync, and Recent joins, and replacing `connectErrorBox` with `hubErrorBox`).

---

## 3. Hub Screen (`EdenLobbyActivity.buildHubView`, replaces `buildConnectForm`)

- **Inline error banner (`hubErrorBox`):** Hidden by default; shown if a 1-tap Recent join fails or if a modal was closed mid-connect and later fails.
- **Action tiles (`PUi.card`):**
  - **Browse Public** — subtitle `"Find open Eden rooms"` → switches to the existing full-height Public rooms view.
  - **Direct Connect** — subtitle shows saved `host:port` (or `"Join by IP or domain"`) → opens the **Direct Connect `Sheet`**.
  - **Host a Room** *(added by [host-plan.md](host-plan.md))* — drops straight into this action grid as the 3rd tile, opening the **Host Room `Sheet`** with zero layout rework.
- **Recent rooms card (`recentCard`):**
  - Placed directly below the action tiles (visible immediately without scrolling past a form; hidden when empty).
  - 1-tap row joins immediately using the shared username + entry's `host`/`port`/`password` with the existing `"Joining room"` `Sheet` spinner modal.
  - `ic_edit` button opens the **Direct Connect `Sheet` pre-filled** with that room's `host`, `port`, and `password`.
  - `ic_close` removes the entry (leaving room for the pinned-room `★` toggle from [qol-plan.md](qol-plan.md)).
- **Active session behavior:** Opening `EdenLobbyActivity` while already connected or hosting still jumps straight to the **Lobby** screen.

---

## 4. Direct Connect `Sheet` Modal (`openDirectConnectSheet`)

Reuses the same inline-loading and lifecycle pattern as the Public confirm modal:

- Compact **2:1 Host IP or domain + Port** row and **Password (optional)** field (pre-filled from `EdenRoom.read(this)`, or from a Recent entry when opened via `ic_edit`).
- Compact **Ping row** (left: `Ping: —` / `38 ms` / `unreachable` color-coded `<= 50 ms` green, `51–150 ms` amber, `> 150 ms` or unreachable red; right: **`Ping`** button, manual tap only — editing Host or Port cancels any in-flight ping via `PING_GEN` only if active).
- Inline **error banner** + inline **`ProgressBar` + `"Connecting..."`** row.
- **Connect:** validates Host + Port + shared Username, cancels any in-flight ping, saves `host`/`port`/`password` to `files/eden/room.txt`, disables inputs/`Ping`/`Connect`, and keeps the modal open until `CONNECTED` (auto-dismisses → Lobby) or `FAILED` (stays open with inline error to fix and retry immediately).
- **Cancel / dismiss:** disconnects only when currently connecting, calls `EdenRoomService.clearFailure()` if failed, and cancels any in-flight ping.
- **Lifecycle fallback (`onStop`/`onDestroy`):** safely dismisses the modal without aborting an in-flight connection; returning while still `CONNECTING` reuses the `"Joining room"` dialog.

---

## 5. Verification Plan

| Layer | Check / Test | Pass Criteria |
|---|---|---|
| **JVM & Wiring** | `tests/test_eden.py`, `tests/test_dialogs.py`, `tests/test_ingame_menus.py`, `packer/tests/test_docs.py` | All suites pass; `EdenRoomConfig` and `EdenRecentRooms` remain 100% backward-compatible |
| **Build** | Fake-engine APK build (`compileReleaseJavaWithJavac` + `:app:apk`) | Clean release build with zero warnings/errors |
| **On-Device (Phone & Tablet)** | Smartphone portrait/landscape + tablet landscape | Hub action tiles & Recent rooms look balanced on both form factors; `Sheet` modals remain scrollable and usable with keyboard open; Direct Connect ping/connect/cancel, Edit Username, Recent 1-tap & `ic_edit`, and Public browse all work cleanly |
