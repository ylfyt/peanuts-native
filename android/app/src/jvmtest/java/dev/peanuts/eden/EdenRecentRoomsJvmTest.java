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

        // Backward compatibility with legacy 5-column lines (default isPublic=false) + 6-column isPublic=1 + corrupt lines skipped
        List<EdenRecentRooms.Entry> legacy = EdenRecentRooms.parse(
                "v=1\nbadline\n0.0.0.0\t24872\tBad\t\t1\n"
                        + "10.0.0.8\t24872\tLegacy Direct\t\t99\n"
                        + "10.0.0.9\t24875\tSaved Public\tpass\t100\t1\n");
        check(legacy.size() == 2, "legacy parse skips corrupt: " + legacy.size());
        check("10.0.0.8".equals(legacy.get(0).host) && !legacy.get(0).isPublic, "5-col defaults isPublic=false");
        check("10.0.0.9".equals(legacy.get(1).host) && legacy.get(1).isPublic, "6-col isPublic=true");

        System.out.println("ok");
    }
}
