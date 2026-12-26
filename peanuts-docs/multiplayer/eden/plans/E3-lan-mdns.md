# E3: LAN mDNS Discovery (`_peanuts-eden._udp`)

Companion plan to [README.md](../README.md). Status: **Optional / Pending**.

## Goal

Auto-discover hosted Eden rooms on the same Wi-Fi network without typing room codes or IPs, staying self-contained in `dev/peanuts/eden/` (zero changes to `dev/peanuts/local/`) and reusing the existing `CHANGE_WIFI_MULTICAST_STATE` permission in `AndroidManifest.xml`.

## Plan

- **TXT record (`EdenLanTxt.java`, pure Java, strictly validated):**
  - Service type `_peanuts-eden._udp`, service name `Eden-<8 random hex>`.
  - Fields: `v=1`, `n=<roomName>` (`<= 64B` UTF-8), `c=<count>/<slots>`, `p=<port>`, `l=0|1` (password locked), `h=<hostNick>` (optional, `<= 20B`).
- **Host beacon (`EdenLanBeacon.java`, owned by `EdenRoomService`):**
  - Starts when `hostStart` succeeds, updates throttled when player count changes, and stops on `stopAll()`, `failHost()`, `onTaskRemoved()`, and `onDestroy()`.
  - Runs in `EdenRoomService` (main process) so it stays advertised while playing in `:game`.
  - Acquires a Wi-Fi multicast lock only on API 31-32 and API 33 before T extensions 7.
- **Guest browser (`EdenLanBrowser.java`, owned by `EdenLobbyActivity`):**
  - Active only while `EdenLobbyActivity` is in the foreground on the Hub (stops in `onStop()` and when entering Lobby or Public rooms).
  - Uses `registerServiceInfoCallback` on API 34+ and serialized `resolveService` on API 31-33, with a `2000 ms` lost grace window so count re-registrations never flicker.
  - Filters out this device's own IPs and non-LAN IPv4 addresses.
- **Hub UI (`EdenLobbyActivity.java`):**
  - **"Nearby on Wi-Fi"** card above **Pinned rooms** / **Recent rooms** (hidden when empty).
  - Shows room name, lock icon (if `l=1`), `count/slots` chip, and `ip:port`. Tapping an open room connects in 1 tap; tapping a locked room opens Direct Connect pre-filled with focus on Password.

## Verification

- **JVM:** `EdenLanTxtJvmTest` in `tests/test_eden.py` covering strict TXT encode/decode and malformed input rejection.
- **API 31-35:** `packer/tests/test_android_api31.py` and `scripts/check-min-api.py` confirm any API 33/34 `SdkExtensions` and `NsdManager` calls are guarded.
- **On-Device:** Two devices on the same Wi-Fi discover a hosted room in **Nearby on Wi-Fi** and join (open 1-tap, locked pre-filled).
