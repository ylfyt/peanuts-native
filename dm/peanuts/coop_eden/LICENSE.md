# License of this folder: GPL-3.0-or-later

The files here are a C port of the multiplayer room and the local-wireless emulation of [Eden](https://git.eden-emu.dev/eden-emu/eden)
(`src/network/room.cpp`, `room_member.cpp`, `packet.cpp`, `src/core/internal_network/socket_proxy.cpp`, `src/core/hle/service/ldn/lan_discovery.cpp` and the headers
beside them), which comes from yuzu and Citra. All of them are licensed GPL-3.0-or-later, and so is this folder: each file keeps its SPDX copyright lines (Eden
Emulator Project, yuzu Emulator Project, Citra Emulator Project, and this project's contributors). The full license text is [COPYING](COPYING).

The rest of nxnative is MIT ([LICENSE](../../../LICENSE)). The Android host links these files by default (`NX_COOP`, `android/host/CMakeLists.txt`), and a
`libnxhost.so` or APK built with them is a combined work under GPL-3.0-or-later as a whole; see [android/NOTICE.md](../../../android/NOTICE.md). Built with
`-DNX_COOP=OFF`, none of this folder is in it, and `nn::ldn` and `nn::socket` keep their offline answers.

The module's transport is [ENet](https://github.com/lsalzman/enet) 1.3.18 (MIT, Lee Salzman), unmodified, in [dm/third_party/enet](../../third_party/enet/README.md). Its
MIT license permits the combination; its notice is in `dm/third_party/enet/LICENSE`. Payloads are decoded with the tree's zstd decoder (BSD, `dm/third_party/zstd`).

| File | From Eden |
|---|---|
| `eden_wire.c` | `network/packet.cpp`, the message formats of `network/room.cpp` and `room_member.cpp`; the zstd frames of proxy payloads (Eden compresses them; this writes stored blocks) |
| `eden_room.c` | `network/room_member.cpp`: the client (joining, the member list, the fake address) |
| `eden_server.c` | `network/room.cpp`: the room (nicknames, password, address assignment, relaying) |
| `coop_ldn.c` | `core/hle/service/ldn/lan_discovery.cpp`, `ldn_types.h`: the access point and station logic |
| `coop_vnet.c` | `core/internal_network/socket_proxy.cpp`: the datagram sockets and the proxy packets |
| `coop.h`, `coop_eden.h` | the headers of those, and this project's interface to the host (`dm/host/hle_coop.c`) |
