# Host Eden Room on Android

Companion plan to [README.md](README.md). Status: **Planned**.

## Goal

Let an Android device host a private Eden-compatible multiplayer room (network version 1, ENet, default UDP port `24872`) over Wi-Fi LAN or Tailscale/VPN so Eden PC and other Peanuts Android devices can join and play together without an external server — while keeping `engine/peanuts/coop/`, `app/src/main/java/dev/peanuts/local/`, and `libnxhost.so` free of server code.

---

## 1. Architecture (Loopback Self-Join)

- Promote `engine/peanuts/coop_eden/tests/eden_server.c` into a standalone native server (`engine/peanuts/coop_eden/eden_host.{h,c}`), linked into **`libnxeden.so`** only (never into `libnxhost.so`).
- Run `eden_host` on a dedicated pthread inside `EdenRoomService` (main app process), listening on UDP `0.0.0.0:<port>` (`ENET_HOST_ANY`, default `24872`).
- Once the server binds successfully, `EdenRoomService` connects its existing `eden_lobby` client to **`127.0.0.1:<port>`** with the host's nickname and room password.
  - **Why:** Lobby UI, Chat, Member list, Overlay `"Room"`, in-game `EdenRoomTab`, `SetGameInfo`, and the `:game` `AF_UNIX` bridge all work identically with zero duplicated client/relay logic.
- **Private / LAN / Tailscale only:** Does **not** announce or register on `api.ynet-fun.xyz` (no unintended internet exposure or public-lobby moderation). Note that mobile cellular CGNAT generally blocks inbound UDP; Wi-Fi LAN and Tailscale/VPN are the expected transports.

---

## 2. Native Host Server (`eden_host.{h,c}` + `eden_lobby_jni.c`)

- Decouple from `coop_eden_node` into a standalone handle:
  - `eden_host_create(name, port, slots, pass, err_out, err_cap)`
  - `eden_host_destroy(h)`
  - `eden_host_kick(h, nick)`
  - `eden_host_ban(h, nick)`
  - `eden_host_unban(h, ipv4_str)` / `eden_host_ban_list(h, ...)`
  - Keep `tests/t_coop_eden.c` and `tests/t_eden_lobby.c` working cleanly with `eden_host` (or a thin test shim).
- **Room settings & validation:**
  - Room name (`1..64` chars, single-line sanitized), port (`1..65535`, default `24872`), max slots (`2..16`, default `8` — **includes the host's loopback slot**, so `2` = host + 1 guest, `8` = host + 7 guests), optional password.
  - Allocate extra ENet peer slots above `slots` (e.g. `slots + 4`) so refused or pinging clients can still receive `CE_ID_ROOM_IS_FULL` / `CE_ID_HOST_BANNED` instead of silently timing out, and disconnect refused peers after flushing the refusal packet.
  - Return a clear user-facing error if UDP bind fails (e.g., `"Port 24872 is already in use"`).
- **Host moderation:**
  - **Kick (by nick):** Sends `CE_ID_HOST_KICKED`, disconnects peer after flush, broadcasts `CE_STATUS_MEMBER_KICKED` + updated `CE_ID_ROOM_INFORMATION`. Never allows kicking the host's own loopback peer (`peer->address.host == htonl(INADDR_LOOPBACK)`).
  - **Ban (by nick → ENet transport IPv4):** Sends `CE_ID_HOST_BANNED`, disconnects peer after flush, adds the real UDP source address **`peer->address.host`** (not the fake in-room virtual IP `member_t.ip`) to an in-memory session ban list (capped at `64` entries), broadcasts `CE_STATUS_MEMBER_BANNED`, and rejects future `CE_ID_JOIN_REQUEST` from that IPv4 with `CE_ID_HOST_BANNED` + disconnect. Never allows banning `htonl(INADDR_LOOPBACK)`.
  - **Unban / Clear bans:** Removes an IPv4 (or clears all entries) from the session ban list.
- **Safety & clean shutdown:**
  - Validate incoming packet sizes, clamp nick/password/chat lengths (`500` bytes max for chat, matching Eden), and ignore non-`CE_ID_JOIN_REQUEST` packets from unjoined peers.
  - `eden_host_destroy` sends `CE_ID_CLOSE_ROOM` to all connected peers, flushes ENet, and closes the UDP socket before tearing down the host's loopback `eden_lobby` client.

---

## 3. Android Service, Foreground Notification & Config

- **Foreground notification (hosting only):**
  - Show a low-priority ongoing notification (`"Hosting Eden Room"` with room name, player count `N/M`, and a `"Close room"` action; tapping opens `EdenLobbyActivity`) **only while the host server is active** — Join mode remains zero-notification.
  - Prevents Android 12+ from freezing/killing the hosted room when the user switches apps (e.g. to WhatsApp/Discord to share the IP:port).
  - Declare `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />`, add `android:foregroundServiceType="specialUse"` on `<service android:name="dev.peanuts.eden.EdenRoomService">`, and include `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="..." />` inside `<service>` (required on `targetSdk 35` / Android 14+; avoids `MissingForegroundServiceTypeException` and Android 15's `dataSync` timeout). Declare `POST_NOTIFICATIONS` on Android 13+ (requested only when starting Host; if denied, `startForeground()` still keeps the service alive without blocking hosting).
  - **Immediate `startForeground()`:** Call `startForeground()` synchronously inside `onStartCommand(ACTION_HOST)` (not deferred until after `eden_host_create` finishes on a background thread) to avoid `ForegroundServiceStartNotAllowedException` / `ForegroundServiceDidNotStartInTimeException`. If UDP bind fails, immediately call `stopForeground(STOP_FOREGROUND_REMOVE)` and `stopSelf()`.
  - **Swipe-away / Recents termination:** Keep `android:stopWithTask="true"` on `EdenRoomService` and handle `onTaskRemoved(Intent)` explicitly so swiping the app away from Android Recents **always** stops the server, removes the foreground notification (`stopForeground(STOP_FOREGROUND_REMOVE)`), sends `CE_ID_CLOSE_ROOM` to connected peers via `eden_host_destroy()`, disconnects the loopback client, and calls `stopSelf()` — even while the ongoing hosting notification is active.
  - Stop the foreground notification immediately when hosting stops, on `ACTION_DISCONNECT`, or on `onTaskRemoved`.
- **Host config (`EdenHostConfig.java`, pure Java / JVM-testable):**
  - Persisted atomically in `files/eden/host.txt` (already excluded from cloud backup via `<exclude domain="file" path="eden" />` in `data_extraction_rules.xml`).
  - Stores room name, port, max slots, and optional password; shares `username` with `files/eden/room.txt`.
- **Shareable IPv4 helper (`EdenRoom.java`):**
  - Enumerates active non-loopback IPv4 addresses via `NetworkInterface` (prioritizing Tailscale `100.64.0.0/10` and private LAN `192.168.x.x` / `10.x.x.x` / `172.16–31.x.x`) so the Lobby displays a 1-tap copyable `IP:port` chip.
- **Service lifecycle (`EdenRoomService.java`):**
  - Add `ACTION_HOST` + `isHosting` state (plus `MSG_KICK` / `MSG_BAN` over `Messenger` IPC if in-game moderation is enabled).
  - Closing the room stops both `eden_host` and the loopback `eden_lobby` client, removes the notification, and calls `stopSelf()`.

---

## 4. UI (`EdenLobbyActivity.java` & `EdenRoomTab.java`)

- **Hub screen (`EdenLobbyActivity`):** Add a `Host a Room` action tile to the Hub grid (see [hub-plan.md](hub-plan.md)) opening a Host Room `Sheet` modal (plain `LinearLayout` inside `Sheet.setView(...)`) with Room Name (default `"<username>'s Room"`), Port (`24872`), Max Players (`2..16`, default `8`), optional Password, and `Start hosting` (reusing the Hub's shared Username).
- **Active Host Lobby (`EdenLobbyActivity`):**
  - Show a `"Host"` badge and a compact copyable address bar (e.g. `LAN 192.168.1.42:24872` / `Tailscale 100.x.y.z:24872` + 1-tap Copy).
  - Change the Disconnect confirmation to `"Close room?"` (warning that all connected players will be disconnected).
  - Tapping any remote player opens a `Sheet` with **Kick** and **Ban** actions (with confirmation), plus a `"Banned (N)"` button to view/unban session-banned IPs when non-empty.
- **In-game (`EdenRoomTab.java`):**
  - Show `"Hosting · N/M"` (plus live ping/status) in the header and confirm `"Close room?"` on Disconnect.

---

## 5. Verification Plan

| Layer | Check / Test | Pass Criteria |
|---|---|---|
| **Native C** | `t_eden_host` (wired into `tests/test_eden.py` with vendored ENet/zstd) | Ephemeral-port bind, host loopback + 2 remote clients, chat & LDN/proxy relay, `ROOM_IS_FULL` delivered + peer disconnected on full room (using extra ENet peer slots above `slots`), `kick` (`CE_ID_HOST_KICKED` + `CE_STATUS_MEMBER_KICKED`), `ban` by `peer->address.host` (`CE_ID_HOST_BANNED` + rejoin rejected even with a different virtual IP), `unban` (rejoin succeeds), self-kick/ban guard (`htonl(INADDR_LOOPBACK)`), and `eden_host_destroy` (`CE_ID_CLOSE_ROOM`) |
| **JVM** | `EdenHostConfigJvmTest` | Room name/port/slots validation, `host.txt` serialize/parse round-trip, and IPv4 LAN/Tailscale classification |
| **Manifest / Docs** | `tests/test_eden.py`, `packer/tests/test_docs.py` | Foreground service declaration valid; Join mode stays zero-notification; `libnxhost.so` does not link `eden_host.c` |
| **On-Device** | Phone hosts over Wi-Fi LAN & Tailscale | Ongoing hosting notification appears while server is active and clears on close; swiping the app from Android Recents immediately stops the server, clears the notification, and sends `CE_ID_CLOSE_ROOM` to peers; Eden PC / second phone joins, exchanges chat, plays local-wireless game, tests Kick/Ban, and receives clean room close |
