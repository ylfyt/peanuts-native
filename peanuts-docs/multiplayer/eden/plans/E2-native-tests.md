# E2: Wire Native C Tests into `tests/test_eden.py`

Companion plan to [README.md](../README.md). Status: **Planned**.

## Goal

Automatically compile and run all 4 Eden native C test suites whenever `tests/test_eden.py` runs (developer + CI regression safety, zero user-facing change).

## Plan

- Add `t_eden_dispatch`, `t_coop_eden`, and `t_eden_lobby` alongside existing `t_eden_host` in the `Native` test class of `tests/test_eden.py`, compiled against vendored `third_party/zstd/zstddeclib.c` and `third_party/enet/*.c` (requires only `cc`, no system `libzstd-dev`).
- Skip `t_eden_lobby` when `sys.platform != 'linux'` (uses Linux abstract `AF_UNIX` sockets).
- Add a second-peer chat broadcast receipt assertion to `engine/peanuts/coop_eden/tests/t_eden_lobby.c`.

## Verification

- `python3 -m unittest tests/test_eden.py` compiles and passes `t_eden_host`, `t_eden_dispatch`, `t_coop_eden`, and `t_eden_lobby` using only `cc` + vendored zstd/ENet.
- Second-peer chat broadcast receipt passes in `t_eden_lobby`.
