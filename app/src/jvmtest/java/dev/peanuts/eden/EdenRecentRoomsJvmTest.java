package dev.peanuts.eden;

import java.util.Collections;
import java.util.List;

public final class EdenRecentRoomsJvmTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        List<EdenRecentRooms.Entry> list = Collections.emptyList();
        list = EdenRecentRooms.record(list, "10.0.0.5", 24872, "Mario\tClub\nFun", "p\\w\t1\n2", 1000L, false);
        list = EdenRecentRooms.record(list, "10.0.0.6", 24872, "Zelda Public", "", 2000L, true);
        check(list.size() == 2, "2 entries");
        check("10.0.0.6".equals(list.get(0).host) && list.get(0).isPublic, "newest first + isPublic");

        // Re-joining 10.0.0.5 with empty roomName preserves old sanitized name & updates password/order/isPublic
        list = EdenRecentRooms.record(list, "10.0.0.5", 24872, "", "p\\w\t1\n2", 3000L, false);
        check(list.size() == 2, "dedupe keeps size 2");
        check("10.0.0.5".equals(list.get(0).host) && !list.get(0).isPublic, "re-joined moved to top");
        check("Mario Club Fun".equals(list.get(0).roomName), "preserved sanitized name: " + list.get(0).roomName);

        String saved = EdenRecentRooms.serialize(list);
        List<EdenRecentRooms.Entry> parsed = EdenRecentRooms.parse(saved);
        check(parsed.size() == 2, "round-trip count");
        check("p\\w\t1\n2".equals(parsed.get(0).password), "escaped password round-trip");
        check("Mario Club Fun".equals(parsed.get(0).roomName), "round-trip roomName");
        check(parsed.get(0).lastJoinedMs == 3000L && !parsed.get(0).isPublic, "round-trip timestamp + direct flag");
        check(parsed.get(1).isPublic, "round-trip public flag");

        // Cap at MAX_RECENT (10)
        for (int i = 1; i <= 15; i++) {
            list = EdenRecentRooms.record(list, "10.1.0." + i, 24872 + i, "Room " + i, "", 4000L + i, i % 2 == 0);
        }
        check(list.size() == EdenRecentRooms.MAX_RECENT, "capped at 10");
        check("10.1.0.15".equals(list.get(0).host), "latest kept");

        list = EdenRecentRooms.remove(list, "10.1.0.15", 24887);
        check(list.size() == EdenRecentRooms.MAX_RECENT - 1, "remove works");

        // Backward compatibility with legacy 5/6-column lines (default pinned=false) + 7-column pinned=1 + corrupt lines skipped
        List<EdenRecentRooms.Entry> legacy = EdenRecentRooms.parse(
                "v=1\nbadline\n0.0.0.0\t24872\tBad\t\t1\n"
                        + "10.0.0.8\t24872\tLegacy Direct\t\t99\n"
                        + "10.0.0.9\t24875\tSaved Public\tpass\t100\t1\n"
                        + "10.0.0.10\t24876\tFav Room\t\t101\t0\t1\n");
        check(legacy.size() == 3, "legacy parse skips corrupt: " + legacy.size());
        check("10.0.0.10".equals(legacy.get(0).host) && legacy.get(0).pinned, "pinned sorted first");
        check("10.0.0.8".equals(legacy.get(1).host) && !legacy.get(1).isPublic && !legacy.get(1).pinned, "5-col defaults false");
        check("10.0.0.9".equals(legacy.get(2).host) && legacy.get(2).isPublic && !legacy.get(2).pinned, "6-col defaults pinned=false");

        // Independent MAX_PINNED (40) and MAX_RECENT (10) caps, pin-at-cap no-op, unpin-at-cap succeeds
        StringBuilder badLines = new StringBuilder();
        for (int i = 0; i < 505; i++) badLines.append("badline\n");
        badLines.append("10.3.9.9\t24872\tUnreachable\t\t1\t0\t1\n");
        check(EdenRecentRooms.parse(badLines.toString()).isEmpty(), "parse stops at 500 lines");

        StringBuilder bigFile = new StringBuilder("v=1\n");
        for (int i = 1; i <= 12; i++) {
            bigFile.append("10.3.0.").append(i).append("\t24872\tUnp ").append(i).append("\t\t").append(i).append("\t0\t0\n");
        }
        // Duplicate key (case-insensitive) + pinned rows appearing after 12 unpinned rows
        bigFile.append("10.3.0.1\t24872\tDup Ignored\t\t999\t0\t1\n");
        bigFile.append("my.host.com\t24872\tPin A\t\t100\t0\t1\n");
        bigFile.append("MY.HOST.COM\t24872\tPin A Dup\t\t101\t0\t0\n");
        bigFile.append("10.4.0.2\t24872\tPin B\t\t102\t1\t1\n");
        for (int i = 0; i < 600; i++) {
            bigFile.append("10.5.").append(i / 250).append('.').append((i % 250) + 1).append("\t24872\tOverflow\t\t1\t0\t1\n");
        }
        List<EdenRecentRooms.Entry> parsedBig = EdenRecentRooms.parse(bigFile.toString());
        int pinCount = 0, unpCount = 0;
        for (EdenRecentRooms.Entry e : parsedBig) {
            if (e.pinned) pinCount++;
            else unpCount++;
        }
        check(pinCount == EdenRecentRooms.MAX_PINNED, "parse caps pinned at 40: " + pinCount);
        check(unpCount == EdenRecentRooms.MAX_RECENT, "parse caps unpinned at 10: " + unpCount);
        check("my.host.com".equals(parsedBig.get(0).host) && "Pin A".equals(parsedBig.get(0).roomName), "pin after 10+ unpinned kept & deduped");
        check("10.4.0.2".equals(parsedBig.get(1).host) && parsedBig.get(1).isPublic, "second pin kept");

        // Serialize -> parse preserves >10 total rows (40 pinned + 10 recent)
        List<EdenRecentRooms.Entry> rtBig = EdenRecentRooms.parse(EdenRecentRooms.serialize(parsedBig));
        check(rtBig.size() == EdenRecentRooms.MAX_PINNED + EdenRecentRooms.MAX_RECENT, "round-trip 50 total rows: " + rtBig.size());

        // Pinning a recent room while already at MAX_PINNED returns exact same reference (no-op)
        List<EdenRecentRooms.Entry> blockedPin = EdenRecentRooms.togglePin(rtBig, "10.3.0.1", 24872);
        check(blockedPin == rtBig, "pin at cap is exact no-op");
        // Missing key returns exact same reference
        check(EdenRecentRooms.togglePin(rtBig, "10.9.9.9", 24872) == rtBig, "toggle missing is exact no-op");

        // Unpinning while at MAX_PINNED succeeds and moves to top of unpinned (trims oldest unpinned)
        List<EdenRecentRooms.Entry> unpinnedAtCap = EdenRecentRooms.togglePin(rtBig, "my.host.com", 24872);
        check(unpinnedAtCap != rtBig, "unpin at cap succeeds");
        int unpAfter = 0, pinAfter = 0;
        EdenRecentRooms.Entry firstUnp = null;
        for (EdenRecentRooms.Entry e : unpinnedAtCap) {
            if (e.pinned) pinAfter++;
            else {
                if (firstUnp == null) firstUnp = e;
                unpAfter++;
            }
        }
        check(pinAfter == EdenRecentRooms.MAX_PINNED - 1, "pin count decremented");
        check(unpAfter == EdenRecentRooms.MAX_RECENT, "unpinned stays capped at 10");
        check(firstUnp != null && "my.host.com".equals(firstUnp.host), "unpinned moved to top of recent");

        // Re-joining a pinned room keeps its exact position, preserves empty roomName, updates password/ts/isPublic
        List<EdenRecentRooms.Entry> pins = Collections.emptyList();
        pins = EdenRecentRooms.record(pins, "10.6.0.1", 24872, "First", "", 100L, false);
        pins = EdenRecentRooms.record(pins, "10.6.0.2", 24872, "Second", "", 101L, false);
        pins = EdenRecentRooms.record(pins, "10.6.0.3", 24872, "Third", "", 102L, false);
        pins = EdenRecentRooms.togglePin(pins, "10.6.0.1", 24872);
        pins = EdenRecentRooms.togglePin(pins, "10.6.0.2", 24872); // pinned order: Second, First; recent: Third
        check("10.6.0.2".equals(pins.get(0).host) && "10.6.0.1".equals(pins.get(1).host), "newly pinned goes to top of pinned");

        pins = EdenRecentRooms.record(pins, "10.6.0.1", 24872, "", "pw", 500L, true);
        check("10.6.0.2".equals(pins.get(0).host) && "10.6.0.1".equals(pins.get(1).host), "re-join keeps pinned position");
        check("First".equals(pins.get(1).roomName) && "pw".equals(pins.get(1).password) && pins.get(1).isPublic && pins.get(1).pinned,
                "re-join preserves name and updates metadata in place");
        check("10.6.0.3".equals(pins.get(2).host) && !pins.get(2).pinned && pins.size() == 3, "pinned not duplicated into recent");

        // movePin ordering + no-op identity
        check(EdenRecentRooms.movePin(pins, "10.6.0.2", 24872, 0) == pins, "move delta=0 no-op");
        check(EdenRecentRooms.movePin(pins, "10.6.0.2", 24872, -1) == pins, "move top up no-op");
        check(EdenRecentRooms.movePin(pins, "10.6.0.1", 24872, 1) == pins, "move bottom down no-op");
        check(EdenRecentRooms.movePin(pins, "10.6.0.3", 24872, -1) == pins, "move unpinned no-op");
        check(EdenRecentRooms.movePin(pins, "10.9.9.9", 24872, 1) == pins, "move missing no-op");

        List<EdenRecentRooms.Entry> moved = EdenRecentRooms.movePin(pins, "10.6.0.1", 24872, -1);
        check("10.6.0.1".equals(moved.get(0).host) && "10.6.0.2".equals(moved.get(1).host) && "10.6.0.3".equals(moved.get(2).host),
                "movePin up swaps order");
        List<EdenRecentRooms.Entry> movedBack = EdenRecentRooms.movePin(moved, "10.6.0.1", 24872, 1);
        check("10.6.0.2".equals(movedBack.get(0).host) && "10.6.0.1".equals(movedBack.get(1).host), "movePin down swaps back");

        System.out.println("ok");
    }
}
