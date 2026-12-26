# E5: Drop `peanuts-eden://join` Invite Links (Share Code + IP Only)

Companion plan to [README.md](../README.md). Status: **Done**.

## Goal

Remove `peanuts-eden://join` custom-scheme invite links and the exported `${applicationId}.EdenJoin` activity-alias (custom URI schemes are not clickable in WhatsApp and similar chat apps), keeping Android Share clean with only the Room code and `IP:Port`.

## Plan

- **Share message (`EdenLobbyActivity.java`):**
  - Update `shareRoomMessage(roomName, formattedCodeOrNull, ipPort)` so the shared text contains only:
    ```text
    Join <Room Name> on Peanuts Eden
    Room Code: <CODE>
    IP: <ip:port>
    ```
    (dropping the `peanuts-eden://join/...` line, changing `IP:Port:` to `IP:`, and omitting the `Room Code:` line when `rawCode == null` so the IP is never printed twice).
  - In `openShareSheet()`, remove `link` and the `if (link != null)` guard so the Share button always renders, and pass `rawCode != null ? fmtCode : null`.
  - Remove `pendingJoinLink`, `captureJoinIntent(...)`, `onNewIntent(...)`, `onResume()` (only called `consumePendingJoinLink()`), `consumePendingJoinLink()`, and the `joinLink` parameter overload on `openDirectConnectSheet(...)`.
  - Swap the Direct Connect header buttons to `[ Use IP / Use code ] [ Paste ]` (putting `Paste` on the far right):
    - `Use IP` / `Use code`: tonal button (`PUi.Kind.TONAL`) with existing `pi_sync` (`Icons.get(this, "sync", Icons.Ink.NORMAL)`) as a `14 dp` compound start drawable (`5 dp` padding).
    - `Paste`: tonal button (`PUi.Kind.TONAL`) styled in `pn_accent` (matching the Hub's **Reorder** button color) with new 4-line `ic_paste.xml` (Material `content_paste`, tinted `pn_accent`) as a `14 dp` compound start drawable (`5 dp` padding).
- **Manifest (`app/src/main/AndroidManifest.xml`):**
  - Delete the exported `${applicationId}.EdenJoin` `<activity-alias>` and `<data android:scheme="peanuts-eden" android:host="join" />` intent filter (`EdenLobbyActivity` stays `exported="false"`).
- **Parser (`EdenRoomCode.java`):**
  - Remove `LINK_PREFIX`, `inviteLink(...)`, `parseInviteLink(...)`, `parseInviteQuery(...)`, `percentDecode(...)`, `hexDigit(...)`, `hasPrefixIgnoreCase(...)`, unused `ByteArrayOutputStream` / `StandardCharsets` imports, and `peanuts-eden://` handling in `parsePaste(...)` and `resolveDirectConnect(...)`.
  - Keep strict single-value 7/10-char Crockford Base32 room code and `IP[:port]` / dotted-domain parsing in `parsePaste(...)`.
  - For multi-line Share text (e.g. copied from WhatsApp), scan every line within `MAX_INPUT_CHARS` using explicit prefix matching: `room code` + optional spaces + `:`, and `ip:port` or `ip` + optional spaces + `:` (checking `ip:port` before `ip` so legacy `"IP:Port: 192.168.1.5:24872"` splits cleanly). Keep the first valid `codeEp` (`fromCode = true`) and first valid `ipEp` (`fromCode = false`, rejecting single-label hosts like `IP: laptop1`), and return `codeEp != null ? codeEp : ipEp` so Direct Connect auto-switches into **Room Code** mode whenever a valid code is present.
  - Update clipboard miss toast in `EdenLobbyActivity.java` to `"No room code or IP in clipboard."`.
- **Tests & Docs (`EdenRoomCodeJvmTest.java`, `tests/test_eden.py`, `README.md`):**
  - Update `EdenRoomCodeJvmTest` to remove invite-link tests and assert:
    - standard multi-line Share message (`Room Code:` + `IP:`) prefers Room Code (`fromCode == true`),
    - reversed order (`IP:` above `Room Code:`) still prefers Room Code,
    - padded spaces before `:` (`"IP   : 192.168.1.5:24872"`),
    - legacy `"IP:Port: 192.168.1.5:24872"` (two colons),
    - invalid Room Code falls back to valid `IP:`,
    - single-label `"IP: laptop1"` rejected,
    - old `peanuts-eden://join/...` rejected by both `parsePaste()` and `resolveDirectConnect()`.
  - Update `tests/test_eden.py` (`test_manifest_and_backup_rules`) to assert `${applicationId}.EdenJoin` and `peanuts-eden` scheme are absent while `EdenLobbyActivity` remains `exported="false"`.
  - Update `README.md` (How it works, Hub, Lobby, and Contracts) to remove invite-link references.

## Verification

- `tests/test_eden.py` (`EdenRoomCodeJvmTest` + `test_manifest_and_backup_rules`) and `packer/tests/test_docs.py` pass (`javac -Xlint:all -Werror`).
- `make dev` builds cleanly; tapping **Share** outputs only room name, `Room Code:`, and `IP:`, pasting that full message switches Direct Connect to **Room Code** mode, and `[ ↻ Use IP/code ] [ 📋 Paste ]` fits cleanly on narrow phones.
