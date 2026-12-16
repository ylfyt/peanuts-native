package dev.peanuts.eden;

import java.util.Collections;
import java.util.List;

public final class EdenRecentRoomsJvmTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        List<EdenRecentRooms.Entry> list = Collections.emptyList();
        list = EdenRecentRooms.record(list, "10.0.0.5", 24872, "Mario\tClub\nFun", "p\\w\t1\n2", 1000L);
        list = EdenRecentRooms.record(list, "10.0.0.6", 24872, "Zelda Room", "", 2000L);
        check(list.size() == 2, "2 entries");
        check("10.0.0.6".equals(list.get(0).host), "newest first");

        // Re-joining 10.0.0.5 with empty roomName preserves old sanitized name & updates password/order
        list = EdenRecentRooms.record(list, "10.0.0.5", 24872, "", "p\\w\t1\n2", 3000L);
        check(list.size() == 2, "dedupe keeps size 2");
        check("10.0.0.5".equals(list.get(0).host), "re-joined moved to top");
        check("Mario Club Fun".equals(list.get(0).roomName), "preserved sanitized name: " + list.get(0).roomName);

        String saved = EdenRecentRooms.serialize(list);
        List<EdenRecentRooms.Entry> parsed = EdenRecentRooms.parse(saved);
        check(parsed.size() == 2, "round-trip count");
        check("p\\w\t1\n2".equals(parsed.get(0).password), "escaped password round-trip");
        check("Mario Club Fun".equals(parsed.get(0).roomName), "round-trip roomName");
        check(parsed.get(0).lastJoinedMs == 3000L, "round-trip timestamp");

        // Cap at MAX_RECENT (10)
        for (int i = 1; i <= 15; i++) {
            list = EdenRecentRooms.record(list, "10.1.0." + i, 24872 + i, "Room " + i, "", 4000L + i);
        }
        check(list.size() == EdenRecentRooms.MAX_RECENT, "capped at 10");
        check("10.1.0.15".equals(list.get(0).host), "latest kept");

        list = EdenRecentRooms.remove(list, "10.1.0.15", 24887);
        check(list.size() == EdenRecentRooms.MAX_RECENT - 1, "remove works");

        // Invalid lines ignored
        List<EdenRecentRooms.Entry> corrupt = EdenRecentRooms.parse("v=1\nbadline\n0.0.0.0\t24872\tBad\t\t1\n10.0.0.8\t24872\tGood\t\t99\n");
        check(corrupt.size() == 1 && "10.0.0.8".equals(corrupt.get(0).host), "corrupt lines skipped");

        System.out.println("ok");
    }
}
