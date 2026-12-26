# Host Eden Room on Android

Companion plan to [README.md](README.md). Status: **Implemented (pending on-device verification)**.

## Goal

Let an Android device host a private Eden-compatible multiplayer room (network version 1, ENet, default UDP port `24872`) over Wi-Fi LAN or Tailscale/VPN so Eden PC and other Peanuts Android devices can join and play together without an external server, while keeping `engine/peanuts/coop/`, `app/src/main/java/dev/peanuts/local/`, and `libnxhost.so` free of server code.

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
  - `eden_host_unban(h, ipv4_str)` / `eden_host_clear_bans(h)` / `eden_host_ban_list(h, ...)`
  - Update `tests/t_coop_eden.c` and `tests/t_eden_lobby.c` to call `eden_host_create` / `eden_host_destroy` directly. Delete `tests/eden_server.c` and remove all `#ifdef COOP_EDEN_TEST_SERVER` blocks from `coop_eden.h` / `eden_room.c` (no shim).
- **Thread safety (ENet single-thread rule):**
  - `ENetHost` and `ENetPeer` are not thread-safe. Push `kick`, `ban`, `unban`, and `clear_bans` commands onto a mutex-protected queue and drain them on the `eden_host` pthread (same `enqueue`/`take_q` pattern as `eden_lobby.c`), keeping `poll()` outside any lock.
  - Use a short `5 ms` `poll()` loop on the `eden_host` pthread so `eden_host_destroy()` (`pthread_join`) returns promptly.
- **Room settings & validation:**
  - Room name (`1..64` chars, single-line sanitized), port (`1..65535`, default `24872`), max slots (`2..16`, default `8`, **includes the host's loopback slot**, so `2` = host + 1 guest, `8` = host + 7 guests), optional password.
  - **Host-slot reservation:** Reserve 1 slot for `htonl(INADDR_LOOPBACK)` until the host's loopback client has joined so auto-reconnecting guests cannot lock the host out of a small room on restart.
  - Allocate extra ENet peer slots above `slots` (e.g. `slots + 4`) so refused or pinging clients can still receive `CE_ID_ROOM_IS_FULL` / `CE_ID_HOST_BANNED` instead of silently timing out.
  - Return a clear user-facing error in `err_out` if UDP bind fails (e.g., `"Port 24872 is already in use"`).
- **Refusal, kick & ban disconnect semantics:**
  - Vendored `third_party/enet/peer.c` calls `enet_peer_reset_queues()` immediately inside both `enet_peer_disconnect` and `enet_peer_disconnect_now`, wiping unacknowledged reliable packets. Always send refusal, kick, and ban packets followed by **`enet_peer_disconnect_later(peer, 0)`** (never `enet_peer_disconnect` + flush), and set a short `enet_peer_timeout` on rejected peers so dead clients cannot hold the `slots + 4` extra peer slots for 30 seconds.
- **Host moderation:**
  - **Kick (by nick):** Sends `CE_ID_HOST_KICKED` + `enet_peer_disconnect_later(peer, 0)`, broadcasts `CE_STATUS_MEMBER_KICKED` + updated `CE_ID_ROOM_INFORMATION`. Never allows kicking the host's own loopback peer (`peer->address.host == htonl(INADDR_LOOPBACK)`).
  - **Ban (by nick -> ENet transport IPv4):** Sends `CE_ID_HOST_BANNED` + `enet_peer_disconnect_later(peer, 0)`, adds the real UDP source address **`peer->address.host`** (not the fake in-room virtual IP `member_t.ip`) to an in-memory session ban list (capped at `64` entries), broadcasts `CE_STATUS_MEMBER_BANNED`, and rejects future `CE_ID_JOIN_REQUEST` from that IPv4 with `CE_ID_HOST_BANNED` + `enet_peer_disconnect_later(peer, 0)`. Never allows banning `htonl(INADDR_LOOPBACK)`.
  - **Unban / Clear bans:** Removes an IPv4 (or clears all entries) from the session ban list.
- **Packet validation & clean shutdown:**
  - Check `r.bad` in **every** packet handler (`CE_ID_JOIN_REQUEST`, `CE_ID_SET_GAME_INFO`, `CE_ID_CHAT_MESSAGE`, relay), clamp nick/password/chat lengths (`500` bytes max for chat, matching Eden), and ignore non-`CE_ID_JOIN_REQUEST` packets from unjoined peers.
  - Validate non-`255.255.255.255` client-supplied virtual IPs in `CE_ID_JOIN_REQUEST` with `ce_valid_unicast_ipv4()`.
  - In `join()`, check the **ban list first** (before `CE_ID_ROOM_IS_FULL` and `CE_ID_WRONG_PASSWORD`) so banned peers cannot probe passwords or see the wrong refusal.
  - `eden_host_destroy()` sends `CE_ID_CLOSE_ROOM` to all remote connected peers (**skipping `htonl(INADDR_LOOPBACK)`** so the host's own loopback client does not enter `EDEN_LOBBY_FAILED` on a clean close), flushes ENet, joins the server thread, and closes the UDP socket.

---

## 3. Android Service, Foreground Notification & Config

- **Foreground notification (hosting only, API 31 to 35 safe):**
  - Show a low-priority ongoing notification (`"Hosting Eden Room"` with room name, player count `N/M`, and a `"Close room"` action) **only while the host server is active**; Join mode remains zero-notification.
  - Prevents Android 12+ from freezing/killing the hosted room when the user switches apps (e.g. to WhatsApp/Discord to share the IP:port).
  - Declare `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />`, add `android:foregroundServiceType="specialUse"` on `<service android:name="dev.peanuts.eden.EdenRoomService">`, and include `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="..." />` inside `<service>` (required on `targetSdk 35` / Android 14+; avoids `MissingForegroundServiceTypeException` and Android 15's `dataSync` timeout).
  - **API guards (`minSdk 31`, `packer/tests/test_android_api31.py`):**
    - Guard `startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)` with `if (Build.VERSION.SDK_INT >= 34)`, falling back to 2-arg `startForeground(id, n)` on API 31 to 33.
    - `POST_NOTIFICATIONS` is **already declared** in `app/src/ondevice/AndroidManifest.xml` (merged into every APK); request it at runtime only inside `if (Build.VERSION.SDK_INT >= 33)` when starting Host. If denied, `startForeground()` still keeps the service alive without blocking hosting.
  - **Start & update behavior:**
    - Start `ACTION_HOST` with `startService()` from the foreground activity (not `startForegroundService()`), and call `startForeground()` synchronously inside `onStartCommand(ACTION_HOST)` so a fast stop cannot trigger `ForegroundServiceDidNotStartInTimeException`.
    - Put `Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP` on the notification's `PendingIntent` so tapping it does not stack duplicate `EdenLobbyActivity` instances.
    - Only call `NotificationManager.notify()` when the displayed room name or `N/M` count changes (not on every chat message; matches `GameHold.java:L108`).
  - **Swipe-away / Recents termination:** Keep `android:stopWithTask="true"` on `EdenRoomService` and handle `onTaskRemoved(Intent)` explicitly. Run `eden_host_destroy()` **synchronously** in `onTaskRemoved()` (fast because of the `5 ms` `poll()` loop) before calling `stopForeground(STOP_FOREGROUND_REMOVE)` and `stopSelf()` so `CE_ID_CLOSE_ROOM` is actually sent and flushed before Android kills the process.
  - Stop the foreground notification immediately when hosting stops, on `ACTION_DISCONNECT`, at the start of `ACTION_CONNECT` (if switching from Host to Join), or on `onTaskRemoved`.
- **Host config (`EdenHostConfig.java`, pure Java / JVM-testable):**
  - Persisted atomically in `files/eden/host.txt` (already excluded from cloud backup via `<exclude domain="file" path="eden" />` in `data_extraction_rules.xml`).
  - Stores room name, port, max slots, and optional password; shares `username` with `files/eden/room.txt`.
  - Reuse `EdenRoomConfig`'s existing `parsePort`, `portError`, and `passwordError` validators so Host and Join rules never drift.
- **Shareable IPv4 helper (`EdenRoom.java`):**
  - Enumerate active non-loopback IPv4 addresses via `NetworkInterface` so the Lobby displays a 1-tap copyable `IP:port` chip.
  - Exclude cellular and virtual-junk interfaces (`rmnet`, `ccmni`, `clat`, `v4-`, `dummy`, `ifb`, `ip6tnl`, `sit`, matching `dev.peanuts.local.LanAddress`) and link-local `169.254.0.0/16`.
  - Only label `100.64.0.0/10` as `"Tailscale"` when it comes from a VPN/tunnel interface (`tun*` / `tailscale*` or `NetworkCapabilities.TRANSPORT_VPN`), so carrier CGNAT on mobile data is never mislabeled as Tailscale or LAN.
- **Service lifecycle (`EdenRoomService.java`):**
  - Add `ACTION_HOST` + `isHosting` state (Kick/Ban stays in `EdenLobbyActivity` for v1).
  - Include `b.putBoolean("hosting", isHosting)` in the existing `MSG_STATUS` bundle and expose it on `EdenInGameOverlay` (no new IPC message types) so the `:game` process knows when hosting is active.
  - Guard `refreshState()` with `opGen` so late callbacks after `stopAll()` never overwrite `OFF` with a stale `FAILED` banner.
  - On `eden_host_create` bind failure, dispatch a `FAILED` state containing `err_out` before calling `stopForeground(STOP_FOREGROUND_REMOVE)` and `stopSelf()` (do not route through `stopAll()`, which clears the error to `OFF`).
  - At the start of `ACTION_CONNECT`, stop any active `eden_host` and remove the foreground notification before joining a remote room.
  - Do not record loopback host sessions (`127.0.0.1`) in `Recent rooms` (`files/eden/recents.txt`); last host settings are persisted in `files/eden/host.txt` instead.
  - Closing the room stops both `eden_host` and the loopback `eden_lobby` client, removes the notification, and calls `stopSelf()`.

---

## 4. UI (`EdenLobbyActivity.java` & `EdenRoomTab.java`)

- **Hub screen (`EdenLobbyActivity`):** Add a `Host a Room` action tile to the Hub grid (see [hub-plan.md](hub-plan.md)) opening a Host Room `Sheet` modal (plain `LinearLayout` inside `Sheet.setView(...)`) with Room Name (default `"<username>'s Room"`), optional Port (hint `24872`, blank defaults to `24872`, `1..65535` if entered), Max Players (`2..16`, default `8`), optional Password, and `Start hosting` (reusing the Hub's shared Username).
- **Active Host Lobby (`EdenLobbyActivity`):**
  - Show a `"Host"` badge and a compact copyable address bar (e.g. `LAN 192.168.1.42:24872` / `Tailscale 100.x.y.z:24872` + 1-tap Copy).
  - Change the Disconnect confirmation to `"Close room?"` (warning that all connected players will be disconnected).
  - Tapping any remote player opens a `Sheet` with **Kick** and **Ban** actions (with confirmation), plus a `"Banned (N)"` button to view/unban session-banned IPs when non-empty.
- **In-game (`EdenRoomTab.java`):**
  - Read `hosting` from `EdenInGameOverlay` (fed by `MSG_STATUS`) to show `"Hosting · N/M"` in the header and confirm `"Close room?"` on Disconnect.

---

## 5. Verification Plan

| Layer | Check / Test | Pass Criteria |
|---|---|---|
| **Native C** | `t_eden_host` (wired into `tests/test_eden.py` with vendored ENet/zstd; `t_coop_eden` & `t_eden_lobby` migrated off `COOP_EDEN_TEST_SERVER`) | Ephemeral-port bind, host loopback + 2 remote clients, host-slot reservation on full room, truncated/invalid packet rejection (`r.bad` + `ce_valid_unicast_ipv4`), chat & LDN/proxy relay, `ROOM_IS_FULL` delivered + peer disconnected via `enet_peer_disconnect_later` (extra ENet peer slots above `slots`), `kick` (`CE_ID_HOST_KICKED` + `CE_STATUS_MEMBER_KICKED`), `ban` by `peer->address.host` checked before `ROOM_IS_FULL`/`WRONG_PASSWORD` (`CE_ID_HOST_BANNED` + rejoin rejected even with a different virtual IP), `unban` (rejoin succeeds), self-kick/ban guard (`htonl(INADDR_LOOPBACK)`), queued kick/ban thread safety under ASan/TSan, and `eden_host_destroy` (`CE_ID_CLOSE_ROOM` to remote peers only, skipping loopback) |
| **JVM** | `EdenHostConfigJvmTest` | Room name/optional port/slots validation (reusing `EdenRoomConfig` validators), `host.txt` serialize/parse round-trip, and IPv4 LAN/Tailscale classification (filtering `rmnet`/`ccmni`/`clat`/`v4-`/`169.254` and carrier CGNAT) |
| **Manifest / API Lint / Docs** | `tests/test_eden.py`, `packer/tests/test_android_api31.py`, `packer/tests/test_docs.py` | Foreground service declaration valid; API 34 `startForeground` & API 33 `POST_NOTIFICATIONS` guards pass lint; Join mode stays zero-notification; `libnxhost.so` does not link `eden_host.c`; no leftover `COOP_EDEN_TEST_SERVER` |
| **On-Device** | Phone hosts over Wi-Fi LAN & Tailscale (mobile data on/off) | Ongoing hosting notification appears while server is active, updates only on name/count change, opens existing Lobby without stacking duplicates, and clears on close; bind failure shows error in Host sheet; clean close shows zero error banner; swiping the app from Android Recents immediately stops the server, clears the notification, and sends `CE_ID_CLOSE_ROOM` to peers; Eden PC / second phone joins, exchanges chat, plays local-wireless game, tests Kick/Ban |

---

## 6. Easier Room Sharing & Discovery (TBD)

Not required for the initial Host Room milestone; revisit after basic hosting and `ip:port` join are verified.

- **7/10-char Crockford Base32 room code (TBD):** Case-insensitive, no symbols (`0-9A-Z` minus `I, L, O, U`), matching `dev.peanuts.local.RoomCode`'s alphabet. `7` chars for default port `24872`, `10` chars for custom port (covers all IPv4). Raw `ip:port` / hostname stays supported alongside it.
- **Copy invite link / clipboard chip (TBD):** `Copy invite` link (deep link scheme to pre-fill Direct Connect on tap) and/or a 1-tap clipboard paste chip when the clipboard holds an `ip:port`, room code, or invite link.
- **LAN mDNS / UDP broadcast discovery (TBD):** Advertise hosted rooms on the same Wi-Fi so nearby devices see them and join without typing an address.
