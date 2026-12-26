# E7: In-Game Room Tab: Chat / Players Switcher

Companion plan to [README.md](../README.md). Status: **Planned**.

## Goal

Split the Players list and Chat feed inside the in-game `EdenRoomTab` into a segmented switcher (`Chat` / `Players (count)`) so Chat stays immediately visible at the top even in large rooms with dozens of players, while preserving all boundaries in [README.md](../README.md#contracts).

## Plan

### UI (`app/src/main/java/dev/peanuts/eden/EdenRoomTab.java`)

- Replace the stacked `PLAYERS` and `CHAT` section headers with a horizontal `RadioGroup` (`tabBar`) containing two `RadioButton`s:
  - **Chat** (selected by default on every SidePanel open; no persistence across reopens).
  - **Players** (shows live player count once styled, e.g. `Players (2/8)` when connected with `slots > 0`, `Players (2)` when `slots == 0`, or `Players` when offline/disconnected).
- **`PanelPolish.segmented()` 12-char constraint:**
  - `PanelPolish.apply()` runs on the SidePanel container right after `EdenRoomTab.fill()` returns, and `PanelPolish.segmented()` only styles a horizontal `RadioGroup` as a pill bar if every `RadioButton` label is `<= 12` characters at that moment.
  - Initialize the buttons in the constructor with `"Chat"` (4 chars) and `"Players"` (7 chars) and set `setEllipsize(TextUtils.TruncateAt.END)`.
  - Apply the dynamic `"Players (2/8)"` label only once `tabBar` has been styled (`tabBar.getTag() != null`, e.g. in `onAttachedToWindow()` and subsequent `render()` calls) so `PanelPolish.segmented()` always activates and never falls back to vertical radio buttons.
- **Visibility & layout:**
  - Keep the room header card and action buttons (`Send message` + `Disconnect`, or `Reconnect`) above `tabBar`.
  - Below `tabBar`, toggle `chatBox.setVisibility(showingChat ? VISIBLE : GONE)` and `playersBox.setVisibility(showingChat ? GONE : VISIBLE)`.
  - Remove the now-redundant `sectionHead("PLAYERS")` and `sectionHead("CHAT")` views (and the unused `sectionHead()` helper if no other callers remain).
  - Switching tabs updates visibility immediately without re-fetching or rebuilding lists; incoming `onLobbyState()` updates continue to refresh both containers and the `Players (count)` tab label.

## Verification

- **Python / Docs / Build checks:**
  - `PN_SKIP_LINT=1 python3 -m unittest tests/test_eden.py packer/tests/test_docs.py packer/tests/test_android_api31.py`
  - `ANDROID_HOME=/tmp/android-sdk make dev`
- **On-Device:**
  - Join a large room, open SidePanel -> `Players` (`Room` sub-tab): opens on **Chat** by default with chat visible immediately (no scrolling past players), segmented pill matches `[ Local | Room ]` styling, and the Players button displays `Players (N/M)`.
  - Switch to **Players** and back to **Chat** via touch and gamepad D-pad; close and reopen SidePanel to confirm it resets to **Chat**.
  - Disconnect (manual or fatal): `Reconnect` button appears above `tabBar`, and `Players` label drops the count cleanly to `Players`.
