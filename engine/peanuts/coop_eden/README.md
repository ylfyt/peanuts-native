# Co-op over an Eden-compatible room (side-by-side)

Local wireless for games that use `nn::ldn` and BSD datagram sockets: the phone joins an [Eden](https://git.eden-emu.dev/eden-emu/eden) multiplayer room side by side with Peanuts Local (`engine/peanuts/coop`), speaking Eden's room protocol (network version 1, ENet, default UDP port 24872) so a phone and Eden can play together over LAN, Tailscale/VPN, or public IP/domain. Licence: GPL-3.0-or-later, see [LICENSE.md](LICENSE.md). Initial C room/LDN/UDP port adapted from Peanuts Native PR #1210 by `blocker-3`.

## Side-by-side & Off by default

Peanuts Local (`DM_COOP` and `engine/peanuts/coop`) is left untouched. Nothing here runs unless `DM_EDEN_ROOM` is set to a valid host; unset, empty, `off` or `0` creates no Eden node and keeps `DM_COOP` / offline behaviour unchanged.

## Settings

| Variable | Meaning |
|---|---|
| `DM_EDEN_ROOM=<host\|IPv4>[:port]` | Join the Eden room at that IPv4 or domain name (optional `join:` prefix, port `24872` default). Accepts all unicast IPv4 ranges (LAN, Tailscale `100.*`, VPN, public IP) and DNS domain names |
| `DM_EDEN_NICK` | Nickname shown in the room: 4 to 20 chars (`A-Z a-z 0-9 space . _ -`); another value is replaced by `Peanuts-XXXX` |
| `DM_EDEN_PASS` | Optional room password (`nxlaunch.c` redacts it from run logs as `(hidden)`) |
| `DM_UID` | Player UID hex passed through `hle_coop.c` so multiple Peanuts devices in one room do not share the first-user constant UID |

Host mode (`eden_host.{h,c}`) is linked into `libnxeden.so` only (never into `libnxhost.so`) and runs inside `EdenRoomService` on Android using loopback self-join (`127.0.0.1:<port>`).

## Launcher

The Library header bar (`MainActivity.headerButtons` / `dev.peanuts.eden.EdenRoom`) opens a global Join modal (Host, Port, Username, optional Password) persisted in `files/eden/room.txt`. `PlayMode.java` applies `EdenRoom.env` at launch unless Peanuts Local was explicitly armed for that title (`files/local/armed`). Checked by `EdenRoomConfigJvmTest`.

## Security

Eden's room protocol transmits room traffic and game datagrams unencrypted over UDP. Do not reuse passwords used elsewhere.

## Known limitations

- **Silent chat drops on some public rooms:** Eden's room protocol sends `IdChatMessage` without echoing it back to the sender and has no "chat rejected" packet. The client displays your sent message locally immediately, so if a public room server silently drops guest chat (for example via custom server-side moderation, spam/nickname filters, or auth checks), it still appears on your screen without appearing for other players. Verified working on self-hosted Eden rooms and other public rooms on `api.ynet-fun.xyz`.
- **No web-service JWT auth token:** `eden_lobby.c` sends an empty `token` field in `IdJoinRequest` (matching Eden PC's `src/yuzu/multiplayer/lobby.cpp` for public lobby joins). Note that `https://api.ynet-fun.xyz/jwt/internal` returns a dummy string and `/jwt/external/<guid>` returns an empty `200 OK` body, so no web token UI is included.

## Tests

- `engine/peanuts/coop_eden/tests/t_eden_host.c`: validation, host-slot reservation, malformed packet guards, kick/ban/unban by transport IP, self-kick/ban guard, and `CE_ID_CLOSE_ROOM` skipping loopback.
- `engine/peanuts/coop_eden/tests/t_coop_eden.c` (with `eden_host.c`): codec, zstd frames, loopback room + LDN + virtual UDP, hostname resolution, and IP/port validation.
