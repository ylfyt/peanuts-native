# QoL, Reliability & Native Test Automation

Companion plan to [README.md](README.md). Status: **Planned**.

## Goal

Add six quality-of-life, reliability, and test-automation improvements to Eden Room while preserving all boundaries in [README.md](README.md#contracts) (`engine/peanuts/coop/`, `app/src/main/java/dev/peanuts/local/`, `PlayersTab.java`, `SidePanel.java`, `Rail.java`, `MainActivity.java`, and `Hud.java` untouched).

---

## 1. Easier Room Sharing & Discovery (Done; LAN mDNS Pending)

- **Crockford Base32 Room Code & Pure-Java Parser (`app/src/main/java/dev/peanuts/eden/EdenRoomCode.java`, pure Java, JVM-testable):**
  - Case-insensitive, no symbols (`0-9A-Z` minus `I, L, O, U`; `O -> 0`, `I/L -> 1`; spaces and `-` stripped on decode). Covers all IPv4 addresses (Wi-Fi LAN, Tailscale/VPN `100.64.x.y`, ZeroTier, public IP).
  - **7 chars** when port is default `24872` (32-bit IPv4 in 35 bits, top 3 bits must be `0`; formatted `XXXX-XXX` for display).
  - **10 chars** when port is custom `1..65535` (48-bit `(ip << 16) | port` in 50 bits, top 2 bits must be `0`; formatted `XXXXX-XXXXX` for display).
  - Rejects unusable IPv4s (`0.x.x.x`, `127.x.x.x`, `>= 224.0.0.0`) and invalid ports.
  - **Strict disambiguation:** Generated codes always start with `0`–`3` (7-char) or `0`–`7` (10-char). Reject `I`, `L`, and `O` as the first character when decoding a room code, and require a dot (`.`) for domains (except `localhost` in `EdenRoomConfig`), so single-label words like `laptop1` or `livingroom` are never accepted as domains or misread as room codes.
  - **Invite link encode/parse & strict Paste extraction:** `peanuts-eden://join/<CODE>` for IPv4 addresses and `peanuts-eden://join?h=<host>&p=<port>` for dotted domains (never includes the room password). Put the entire clipboard/link/`host:port`/code parser in pure-Java `EdenRoomCode` (using `java.net.URI` or manual parsing, never `android.net.Uri`) with a `1024`-char input cap, trailing-punctuation trimming (`.`, `,`, `)`, `;`, `!`, `?`), and strict rules: codes must be 7 or 10 chars, links must match `peanuts-eden://join`, and pasted hosts/IPs must contain a dot (`.`) (single-label words rejected with a toast).
- **Direct Connect, Invite Links & Clipboard Paste (`AndroidManifest.xml`, `EdenLobbyActivity.java`):**
  - Add `android:launchMode="singleTask"` to `EdenLobbyActivity` (keeps `android:exported="false"`).
  - Add exported `<activity-alias android:name="${applicationId}.EdenJoin" android:targetActivity="dev.peanuts.eden.EdenLobbyActivity" android:exported="true">` with `ACTION_VIEW` + `CATEGORY_DEFAULT` + `CATEGORY_BROWSABLE` and `<data android:scheme="peanuts-eden" android:host="join" />` (no `pathPrefix`, so empty-path `?h=<host>&p=<port>` links match).
  - Save the pending deep-link URI in `onCreate()` (only when `savedInstanceState == null`) and `onNewIntent()` (calling `setIntent(intent)`), clear the intent data after consuming so theme/language recreation never re-opens an old invite, and open Direct Connect in `onResume()` (not `onStart()`) so warm-start links arriving while the Hub is visible are never dropped.
  - Ignore deep links with a notice whenever `EdenRoomService.current().isSessionOpen()` is true (covers `CONNECTING`, `CONNECTED`, and `RECONNECTING`). Before opening Direct Connect for a deep link, dismiss `usernameDialog`, `hostDialog`, and `publicConfirmDialog` (also dismiss `usernameDialog` in `onStop()`), and always pre-fill Password as `""` so an older room's saved password never leaks over plaintext UDP.
  - On cold-started invite links (`isTaskRoot()`), pressing Back or the header back arrow while `isInLobby(EdenRoomService.current())` starts `MainActivity` (`FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP`) before `finish()` so players land in the Library instead of exiting back to the chat app.
  - **Dedicated Room code (OTP-style) vs Host & Port mode with switch button:** Defaults to **Room code** mode (large `24 sp` centered bold monospace ALL CAPS box with live `-> a.b.c.d:port` preview) and remembers the last used mode (`eden_direct_ip_mode` pref) across opens. A compact `[Use IP]` / `[Use code]` button switches modes; Recent `Edit` opens in `Host & Port` mode and deep links open in the matching mode.
  - **Shared pure-Java resolver & safe splitting:** Put the shared resolver in `EdenRoomCode`. Track `boolean portEditedByUser` in `Host & Port` mode (starts `false`, set `true` only on user edits to `directPortIn`, reset to `false` on `Paste`) and pass it to the resolver so a stale saved custom port never overrides a pasted/typed `host:port` or link; only override when `portEditedByUser` is `true` (and report a port error if invalid). Split `host:port` and `peanuts-eden://...` only on `Paste`, `Ping`, or `Connect` (never mid-keystroke inside `TextWatcher`), require a dot (`.`) for domains (except `localhost`), never re-decode a host split from `host:port`, and save the resolved IP/host (never the raw code or link) via `EdenRoom.save(...)`.
  - Add a 1-tap **`Paste`** button next to the switch button (reads clipboard only on tap so Android 12+ never fires an unsolicited `"pasted from your clipboard"` toast when opening the Hub). Strictly accepts a 7/10-char room code, a `peanuts-eden://join` invite link (including when embedded inside a copied share message), or an IP / dotted domain (with optional `:port`), auto-switches to the matching mode, clears `directPassIn` whenever the pasted host or port differs from the current target, and rejects random/single-word clipboard text with a short toast.
- **Host Lobby Share Sheet (`EdenLobbyActivity.java`):**
  - Remove the `Wi-Fi` / `VPN` chip bar from the Host Lobby so Chat and Players keep full vertical space.
  - Add a **Share** icon button in the top-right app bar while hosting (alongside Disconnect), loading `pi_share` via `Icons.get(this, "share", ...)` with fallback to `android.R.drawable.ic_menu_share` when `null`.
  - **Compact Host header (360 dp safe):** Combine the separate `Host` chip and status chip into a single `"Host · 1/8"` chip while hosting so the room title keeps usable width on narrow phones.
  - Tapping **Share** opens a tracked `shareDialog` **Share room** sheet listing each available address (with Refresh if offline) as a compact card: bold **Room code** and smaller **IP:Port** on the left, with three compact icon+label buttons on the right (**Code** / **IP** with `ic_copy`, and **Share** opening the Android share sheet with room name, code, `IP:Port`, and `peanuts-eden://join/<CODE>`, no password, wrapped in `try/catch (ActivityNotFoundException)`). Dismiss `shareDialog` in `onStop()`, `onDestroy()`, and `applyDisconnectedModeUi()`.
- **LAN mDNS Discovery (`_peanuts-eden._udp`, Pending):**
  - Self-contained in `dev/peanuts/eden/` (zero changes to `dev/peanuts/local/`); reuses existing `CHANGE_WIFI_MULTICAST_STATE` permission in `AndroidManifest.xml`.
  - **TXT record (`EdenLanTxt.java`, pure Java, strictly validated):** Service type `_peanuts-eden._udp`, service name `Eden-<8 random hex>`. Fields: `v=1`, `n=<roomName>` (<= 64B UTF-8), `c=<count>/<slots>`, `p=<port>`, `l=0|1` (password locked), `h=<hostNick>` (optional, <= 20B).
  - **Host beacon (`EdenLanBeacon.java`, owned by `EdenRoomService`):** Starts when `hostStart` succeeds, updates throttled when player count changes, and stops on `stopAll()`, `failHost()`, `onTaskRemoved()`, and `onDestroy()`. Runs in `EdenRoomService` (main process) so it stays advertised while playing in `:game`. Acquires a Wi-Fi multicast lock only on API 31-32 and API 33 before T extensions 7.
  - **Guest browser (`EdenLanBrowser.java`, owned by `EdenLobbyActivity`):** Active only while `EdenLobbyActivity` is in the foreground on the Hub (stops in `onStop()` and when entering Lobby or Public rooms). Uses `registerServiceInfoCallback` on API 34+ and serialized `resolveService` on API 31-33, with a `2000 ms` lost grace window so count re-registrations never flicker. Filters out this device's own IPs and non-LAN IPv4 addresses.
  - **Hub UI:** **"Nearby on Wi-Fi"** card right above `Recent rooms` (hidden when empty). Shows room name, lock icon (if `l=1`), `count/slots` chip, and `ip:port`. Tapping an open room connects in 1 tap; tapping a locked room opens Direct Connect pre-filled with focus on Password.

---

## 2. Live In-Room Ping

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

## 3. In-Game 1-Tap Reconnect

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

## 4. Public Rooms "My Games" Filter & Sort (Done)

- **Model & JSON (`Json.java`, `EdenPublicRoom.java`, `EdenPublicLobbyFetch.java`, pure Java, JVM-testable):**
  - In `dev/peanuts/ctl/Json.java`, when `Long.parseLong` overflows on an unsigned integer (digits only, `<= 20` chars), return `new java.math.BigInteger(n)` (instead of precision-losing `Double`) so unquoted uint64 IDs survive parsing.
  - In `EdenPublicLobbyFetch.optLong(...)`, handle `BigInteger` (`signum() >= 0 && bitLength() <= 64` via `.longValue()`) as well as unsigned decimal strings (`Long.parseUnsignedLong`).
  - Add a `Sort` enum with four modes: `MOST_PLAYERS` (default: player count desc -> name A-Z case-insensitive), `LEAST_PLAYERS` (player count asc -> name A-Z case-insensitive), `NAME_ASC` (`A-Z` case-insensitive), and `NAME_DESC` (`Z-A` case-insensitive), each with deterministic `address` + `port` tie-breakers, a stable preference key/label, and `Sort.fromKey(String)` falling back to `MOST_PLAYERS`.
  - Extend `filter(...)` (null-safe for `rooms`, `query`, `installedTitleIds`, and `sort`) with `boolean myGamesOnly`, `Set<Long> installedTitleIds`, and `Sort sort`:
    - When `myGamesOnly` is `true`, keep rooms where `r.preferredGameId == 0L` ("Any game") **or** `installedTitleIds` contains `r.preferredGameId`.
  - Add pure-Java hex title-ID set parsing (`parseTitleIds(Collection<String>)`, `Long.parseUnsignedLong(s, 16)`, ignoring null/blank/invalid/`0L`).
  - Add pure-Java `activeGamesDisplay()` to `EdenPublicRoom`: collects non-empty `player.gameName` entries, deduplicates case-insensitively with counts (formatting `(N)` only when `count > 1`), sorts by count desc then A-Z case-insensitively, and joins with `, ` (returns `""` when nobody is in a game).
- **Library Hook (`Library.java`, `EdenRoom.java`):**
  - Forward all scanned `LibraryScanner.Title.titleId` strings from `dev.peanuts.ui.Library.handToRooms(...)` directly into `EdenRoom.setScannedTitleIds(...)` (thread-safe immutable `Set<Long>` snapshot plus a `boolean hasScanned` flag and scan-completion listener). Covers all scanned games in the library (Ready, Build needed, Building, Not Supported Yet, custom Build folders, packs beside dumps, and unbuilt dumps) while keeping `dev/peanuts/local/` and `MainActivity.java` untouched.
  - Also load persisted title IDs from `dev.peanuts.app.Game.load(ctx)` off the main thread (same reflection pattern as `dev.peanuts.local.RoomBrowser.games(ctx)`) and union them with `EdenRoom`'s scanned title IDs so games added individually outside the game folder and cold starts (invite link / process recreation) still match `My games`.
- **UI & Persistence (`EdenLobbyActivity.java`):**
  - **Search row with fixed-width room count:** Place `publicCountText` formatted as `filtered + "/" + total` (no spaces) to the right of the search box styled as a matching rounded box (`pn_tint` fill, `12 dp` radius, `1 dp` `pn_card_stroke` border, `MATCH_PARENT` height, centered, `minWidth = 72 dp`, single-line). Show `"—"` while loading or on error so the top row stays visually balanced and the search bar never shifts horizontally.
  - **Single filter chip bar + Sort picker sheet (no duplicate chips):**
    - Left (`HorizontalScrollView` with `weight=1` so it never crowds the right side on 360 dp phones): all three direct-toggle filter chips once (`Open` active by default, `Not full`, `My games`).
    - Right: active sort chip (`Most players` / `Least players` / `A-Z` / `Z-A`) opening a `Sheet.setSingleChoiceItems(...)` picker (reusing `Sheet`, matching `Library.sortDialog`).
  - **Live scan update & unscanned hint:** Register a scan listener on `EdenRoom` while `EdenLobbyActivity` is active so background scan completion triggers `renderPublicRooms()`. Whenever `myGamesOnly && !EdenRoom.hasScanned()`, show a clear note to open Home first so the game folder can scan (shown even when `"Any game"` rooms are present, and never falsely shown after an empty folder finishes scanning).
  - **Confirm popup "Playing now" & bottom-left Ping:**
    - In `onPublicRoomClicked(...)`, when `r.activeGamesDisplay()` is non-empty, display a compact `Playing now` block right under the room subtitle clamped to `maxLines = 2` with `TruncateAt.END` (`...`). Attach an `OnLayoutChangeListener` that updates `Show more` / `Show less` toggle visibility **only while `!expanded`**, checking `layout != null && layout.getLineCount() > 0 && layout.getEllipsisCount(layout.getLineCount() - 1) > 0` and posting the visibility change via `gamesText.post(...)` so `AlertDialog` re-measures its height outside the active layout pass (handles first layout and in-place `orientation|screenSize` rotation without clipping fields below).
    - Move Ping out of the body into the `Sheet`'s bottom-left neutral button (`setNeutralButton("Ping…", null)`). Fetch `d.getButton(AlertDialog.BUTTON_NEUTRAL)` immediately after `new Sheet(...).create()` (not inside `onShowListener`, since `Dialog.show()` posts it asynchronously and would leave `"Ping…"` clickable during the initial ping). Apply `btn.setAlpha(enabled ? 1f : 0.42f)` whenever toggling enabled state (since `setTextColor(int)` drops the default disabled color state list). Tap re-pings without dismissing: disabled `Ping…` while checking, color-coded `38 ms` when reachable, red `Offline` when unreachable; disabled while connecting. In `cancelPublicPing(true)`, reset the label to `"Ping"` so a failed Connect never leaves an enabled button stuck on `"Ping…"`.
  - **Preferences:** Persist `publicOpenOnly` (default `true`), `publicNotFullOnly` (default `false`), `publicMyGamesOnly` (default `false`), and `publicSort` (default `MOST_PLAYERS`) in `"peanuts"` `SharedPreferences` across opens.

---

## 5. Pinned / Favorite Rooms

- **Store (`EdenRecentRooms.java`):**
  - Add a backward-compatible optional 7th column `pinned` (`0`/`1`, defaulting to `false` for 5/6-column files) and `togglePin(current, host, port)`.
  - Apply `MAX_RECENT = 10` only to *unpinned* entries across `record()`, `togglePin()` (trimming excess unpinned rooms when unpinning), `serialize()`, and `parse()` (with a separate higher sanity cap on total rows in `parse()` so pinned rooms past 10 are never silently dropped on save/reload).
  - Preserve `pinned` when deduplicating in `record()`, and keep pinned entries sorted ahead of unpinned entries in both `record()` and `togglePin()`.
- **UI (`EdenLobbyActivity.java`):**
  - Add a compact pin toggle button on each Recent room row alongside Fill (`ic_edit`) and Remove (`ic_close`).

---

## 6. Wire Native C Tests into `tests/test_eden.py`

- Add a `Native` test class in `tests/test_eden.py` that compiles and runs `t_eden_dispatch`, `t_coop_eden`, and `t_eden_lobby` against vendored `third_party/zstd/zstddeclib.c` and `third_party/enet/*.c` (requires only `cc`, no system `libzstd-dev`), skipping `t_eden_lobby` when `sys.platform != 'linux'` (abstract `AF_UNIX` sockets).
- Add a second-peer chat broadcast receipt assertion to `engine/peanuts/coop_eden/tests/t_eden_lobby.c`.

---

## Verification Plan

| Layer | Check / Test | Pass Criteria |
|---|---|---|
| **Native C** | `t_eden_lobby`, `t_coop_eden`, `t_eden_dispatch` (via `tests/test_eden.py`) | Live `rtt_ms` populated on connect & reset to `-1` on drop; second-peer chat broadcast received; `500 ms` IPC retry backoff after refusal; compiles with only `cc` + vendored zstd/ENet |
| **JVM & Wiring** | `EdenRoomCodeJvmTest`, `EdenRoomConfigJvmTest`, `EdenLanTxtJvmTest`, `EdenLobbyStateJvmTest`, `EdenPublicRoomJvmTest`, `EdenRecentRoomsJvmTest`, `tests/test_eden.py` | 7/10-char Crockford Base32 & `peanuts-eden://` round-trips, short-hostname disambiguation (`laptop1`, `livingroom` rejected in both `EdenRoomCodeJvmTest` and `EdenRoomConfigJvmTest`), shared resolver precedence (`portEdited=false` with stale custom port, `portEdited=true` overriding a 10-char code, `1234567:25000` not re-decoding as a room code), embedded share-message paste parsing with trailing punctuation and >1 KB / hostile input rejection, invalid/loopback/multicast rejection; manifest alias (`${applicationId}.EdenJoin`, no `pathPrefix`), `EdenLobbyActivity` stays `exported="false"` with `launchMode="singleTask"`; mDNS TXT encode/decode (when un-deferred); `rttMs` parsing/HUD formatting; `Library.handToRooms(...)` -> `EdenRoom.setScannedTitleIds(...)` wiring assertion in `tests/test_eden.py`; `parseJson` uint64 (`18446744073709551615` unquoted and quoted), `My games` filter (match, miss, `preferredGameId == 0` included, empty/null library), all 4 sorts (`MOST_PLAYERS`, `LEAST_PLAYERS`, `NAME_ASC`, `NAME_DESC`) with mixed-case (`"Zebra"` vs `"alpha"`) + tie-breakers, `Sort.fromKey` fallback, hex `parseTitleIds`, and `activeGamesDisplay()` dedup/counts/order; 7th-col `pinned`, preserve-on-`record`, pinned-first sort, >10 total rows survive serialize/parse |
| **API 31-35** | `packer/tests/test_android_api31.py`, `scripts/check-min-api.py` | All API 33/34 `SdkExtensions` & `NsdManager` calls guarded; manifest alias clean |
| **On-Device** | Share sheet, Direct Connect, Nearby on Wi-Fi, Lobby, Public rooms, Recents, In-game `EdenRoomTab` | Top-right Share icon opens Share sheet (Copy code / IP:Port / invite link / Share); Nearby on Wi-Fi discovers hosted room on LAN & joins; room code / paste / deep link pre-fill & connect; live ping updates without chat/player view jank; in-game `Reconnect` keeps service started across game exit & re-attaches `:game` promptly; `My games` (incl. individually added games & cold start), `Sort` sheet picker, fixed-width count, confirm popup `Playing now` 2-line toggle across rotation, and bottom-left Ping button (`Ping…` disabled on open, dimmed while disabled, resets to `Ping` on failed Connect) work; pinned rooms stay at top and never evict |
