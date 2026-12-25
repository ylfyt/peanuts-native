Source: https://github.com/lsalzman/enet v1.3.18 (tag `v1.3.18`, commit `2662c0de09e36f2a2030ccc2c528a3e4c9e8138a`), unmodified. The library's portable sources and the Unix
platform layer only: `callbacks.c`, `compress.c`, `host.c`, `list.c`, `packet.c`, `peer.c`, `protocol.c`, `unix.c` and `include/enet/` without `win32.h`. Left out: `win32.c`, the
autotools / CMake / premake files and the docs. License in LICENSE (MIT).

Use: the reliable UDP transport of Eden-compatible multiplayer rooms (`engine/peanuts/coop_eden`), which carry local wireless (`nn::ldn`) between players. Eden's room server and
clients use ENet 1.3.18 over one channel. `android/host/CMakeLists.txt` builds it as the static library `enet` with the `HAS_*` feature macros that ENet's own configure would find
on Android (bionic).
