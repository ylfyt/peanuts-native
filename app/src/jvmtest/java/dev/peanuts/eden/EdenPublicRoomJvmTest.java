package dev.peanuts.eden;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public final class EdenPublicRoomJvmTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void expectParseFail(String body, String label) {
        try {
            EdenPublicLobbyFetch.parseJson(body);
            throw new AssertionError("expected parseJson failure for " + label);
        } catch (IOException expected) {
            // expected
        }
    }

    public static void main(String[] args) throws Exception {
        check(EdenPublicRoom.DEFAULT_API_URL.equals(EdenPublicRoom.normalizeApiUrl("")), "blank -> default");
        check("https://example.org/lobby".equals(EdenPublicRoom.normalizeApiUrl("example.org")), "bare host");
        check("https://example.org/lobby".equals(EdenPublicRoom.normalizeApiUrl("https://example.org")), "https bare host");
        check("https://example.org/lobby".equals(EdenPublicRoom.normalizeApiUrl("https://example.org/")), "https trailing slash");
        check("https://example.org/custom".equals(EdenPublicRoom.normalizeApiUrl("https://example.org/custom")), "full https");
        check(EdenPublicRoom.urlError("http://example.org/lobby") != null, "reject http");
        check(EdenPublicRoom.urlError("https://bad host.org") != null, "reject spaces");
        check(EdenPublicRoom.urlError("https://api.ynet-fun.xyz:0/lobby") != null, "reject port 0");
        check(EdenPublicRoom.urlError("https://api.ynet-fun.xyz:70000/lobby") != null, "reject port > 65535");
        check(EdenPublicRoom.urlError("api.ynet-fun.xyz") == null, "accept bare host");
        check(EdenPublicRoom.urlError("https://api.ynet-fun.xyz") == null, "accept https host");
        check(EdenPublicRoom.urlError("https://api.ynet-fun.xyz/lobby") == null, "accept https url");

        check(EdenPublicRoom.create("0.0.0.0", 24872, "Bad", "", false, 8, 1, 0, "", null) == null, "reject 0.0.0.0");
        check(EdenPublicRoom.create("10.0.0.2", 0, "Bad", "", false, 8, 1, 0, "", null) == null, "reject port 0");
        check(EdenPublicRoom.create("10.0.0.2", 24872, "Bad", "", false, 0, 1, 0, "", null) == null, "reject 0 slots");
        check(EdenPublicRoom.create("10.0.0.2", 24872, "Bad", "", false, 8, 2, 0, "", null) == null, "reject netVersion != 1");

        EdenPublicRoom openMario = EdenPublicRoom.create(
                "10.0.0.5", 24872, "  Mario\n\tParty\n  Club  ", "Join\r\nnow!",
                false, 4, 1, 0L, "Mario\tKart 8",
                Arrays.asList(new EdenPublicRoom.Player("Alice", "Mario Kart 8"), new EdenPublicRoom.Player("Bob", "")));
        EdenPublicRoom lockedFull = EdenPublicRoom.create(
                "room.example.org", 24875, "Locked Room", "Private",
                true, 1, 1, 0L, "Smash",
                Collections.singletonList(new EdenPublicRoom.Player("Host", "Smash")));
        check(openMario != null && lockedFull != null, "valid rooms");
        check("Mario Party Club".equals(openMario.name), "sanitized name: " + openMario.name);
        check("Join now!".equals(openMario.description), "sanitized desc");
        check("2/4".equals(openMario.countLabel()), "countLabel");
        check(!openMario.isFull() && lockedFull.isFull(), "isFull check");

        List<EdenPublicRoom> both = Arrays.asList(openMario, lockedFull);
        check(EdenPublicRoom.filter(both, "", true, false, false, null, null).size() == 1, "openOnly filter");
        check(EdenPublicRoom.filter(both, "", false, true, false, null, null).size() == 1, "notFullOnly filter");
        check(EdenPublicRoom.filter(both, "alice", false, false, false, null, null).size() == 1, "search player nick");
        check(EdenPublicRoom.filter(both, "smash", false, false, false, null, null).size() == 1, "search game");
        check(EdenPublicRoom.filter(both, "missing", false, false, false, null, null).isEmpty(), "search miss");
        check(EdenPublicRoom.filter(null, "x", true, true, true, null, null).isEmpty(), "null rooms");

        // Hex title ID parsing
        Set<Long> owned = EdenPublicRoom.parseTitleIds(Arrays.asList(
                "0100152000022000", " 01006a800016e000 ", "0000000000000000", "", null, "not-hex", "FFFFFFFFFFFFFFFF"));
        check(owned.size() == 3, "parseTitleIds count: " + owned.size());
        check(owned.contains(0x0100152000022000L), "parseTitleIds mk8");
        check(owned.contains(0x01006A800016E000L), "parseTitleIds smash");
        check(owned.contains(-1L), "parseTitleIds max uint64");
        check(EdenPublicRoom.parseTitleIds(null).isEmpty(), "parseTitleIds null");

        // My games filter + all 4 sorts (mixed-case + tie-breakers) + Sort.fromKey fallback
        EdenPublicRoom anyRoom = EdenPublicRoom.create("10.0.0.1", 24872, "alpha", "", false, 8, 1, 0L, "",
                Collections.singletonList(new EdenPublicRoom.Player("P1", "MK8")));
        EdenPublicRoom mk8Room = EdenPublicRoom.create("10.0.0.2", 24872, "Zebra", "", false, 8, 1, 0x0100152000022000L, "MK8",
                Arrays.asList(new EdenPublicRoom.Player("P1", "MK8"), new EdenPublicRoom.Player("P2", "mk8"),
                        new EdenPublicRoom.Player("P3", "Smash"), new EdenPublicRoom.Player("P4", "")));
        EdenPublicRoom otherRoom = EdenPublicRoom.create("10.0.0.3", 24872, "Beta", "", false, 8, 1, 0x0100999999999000L, "Other",
                Collections.singletonList(new EdenPublicRoom.Player("P1", "Other")));
        EdenPublicRoom tieA = EdenPublicRoom.create("10.0.0.1", 24873, "beta", "", false, 8, 1, 0L, "", null);
        check(anyRoom != null && mk8Room != null && otherRoom != null && tieA != null, "sort rooms");

        List<EdenPublicRoom> myRooms = EdenPublicRoom.filter(
                Arrays.asList(anyRoom, mk8Room, otherRoom), null, false, false, true, owned, EdenPublicRoom.Sort.MOST_PLAYERS);
        check(myRooms.size() == 2 && myRooms.get(0) == mk8Room && myRooms.get(1) == anyRoom, "myGames includes 0 and owned");
        List<EdenPublicRoom> myEmpty = EdenPublicRoom.filter(
                Arrays.asList(anyRoom, mk8Room, otherRoom), "", false, false, true, Collections.emptySet(), EdenPublicRoom.Sort.MOST_PLAYERS);
        check(myEmpty.size() == 1 && myEmpty.get(0) == anyRoom, "myGames empty library keeps 0");

        List<EdenPublicRoom> least = EdenPublicRoom.filter(
                Arrays.asList(mk8Room, anyRoom, otherRoom, tieA), "", false, false, false, null, EdenPublicRoom.Sort.LEAST_PLAYERS);
        check(least.get(0) == tieA && least.get(1) == anyRoom && least.get(2) == otherRoom && least.get(3) == mk8Room, "sort least");

        List<EdenPublicRoom> asc = EdenPublicRoom.filter(
                Arrays.asList(mk8Room, otherRoom, tieA, anyRoom), "", false, false, false, null, EdenPublicRoom.Sort.NAME_ASC);
        check(asc.get(0) == anyRoom && asc.get(1) == tieA && asc.get(2) == otherRoom && asc.get(3) == mk8Room, "sort asc mixed-case + tie");

        List<EdenPublicRoom> desc = EdenPublicRoom.filter(
                Arrays.asList(mk8Room, otherRoom, anyRoom), "", false, false, false, null, EdenPublicRoom.Sort.NAME_DESC);
        check(desc.get(0) == mk8Room && desc.get(1) == otherRoom && desc.get(2) == anyRoom, "sort desc mixed-case");

        check(EdenPublicRoom.Sort.fromKey("name_desc") == EdenPublicRoom.Sort.NAME_DESC, "fromKey valid");
        check(EdenPublicRoom.Sort.fromKey("bogus") == EdenPublicRoom.Sort.MOST_PLAYERS, "fromKey bogus");
        check(EdenPublicRoom.Sort.fromKey(null) == EdenPublicRoom.Sort.MOST_PLAYERS, "fromKey null");

        // activeGamesDisplay dedup (case-insensitive), counts (>1 only), count desc then A-Z
        check("MK8 (2), Smash".equals(mk8Room.activeGamesDisplay()), "activeGamesDisplay: " + mk8Room.activeGamesDisplay());
        check("".equals(tieA.activeGamesDisplay()), "activeGamesDisplay empty");

        // Defensive JSON parsing checks (pure-Java dev.peanuts.ctl.Json)
        expectParseFail("", "empty");
        expectParseFail("<html>502 Bad Gateway</html>", "html");
        expectParseFail("[]", "array root");
        expectParseFail("null", "null root");
        expectParseFail("{\"other\":123}", "missing rooms");
        expectParseFail("{\"rooms\":\"not-array\"}", "non-array rooms");
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 80; i++) deep.append("{\"a\":");
        deep.append("1");
        for (int i = 0; i < 80; i++) deep.append("}");
        expectParseFail(deep.toString(), "deeply nested");

        List<EdenPublicRoom> parsed = EdenPublicLobbyFetch.parseJson(
                "{\"rooms\":["
                        + "123,"
                        + "{\"address\":\"0.0.0.0\",\"port\":24872,\"maxPlayers\":4,\"netVersion\":1},"
                        + "{\"address\":\"10.0.0.5\",\"port\":24872,\"name\":\"Room\\nOne\",\"description\":null,"
                        + "\"hasPassword\":false,\"maxPlayers\":4,\"netVersion\":1,\"preferredGameId\":18446744073709551615,"
                        + "\"preferredGameName\":\"MK8\",\"players\":[null,{\"nickname\":\"P1\",\"gameName\":null}]},"
                        + "{\"address\":\"10.0.0.6\",\"port\":24872,\"name\":\"Room Two\",\"description\":\"\","
                        + "\"hasPassword\":false,\"maxPlayers\":4,\"netVersion\":1,\"preferredGameId\":\"18446744073709551615\","
                        + "\"preferredGameName\":\"MK8\",\"players\":[]},"
                        + "{\"address\":\"10.0.0.7\",\"port\":24872,\"name\":\"Room Three\",\"description\":\"\","
                        + "\"hasPassword\":false,\"maxPlayers\":4,\"netVersion\":1,\"preferredGameId\":18446744073709551616,"
                        + "\"preferredGameName\":\"\",\"players\":[]},"
                        + "{\"address\":\"10.0.0.8\",\"port\":24872,\"name\":\"Room Four\",\"description\":\"\","
                        + "\"hasPassword\":false,\"maxPlayers\":4,\"netVersion\":1,\"preferredGameId\":-1,"
                        + "\"preferredGameName\":\"\",\"players\":[]}"
                        + "]}");
        check(parsed.size() == 4, "parsed valid count: " + parsed.size());
        check("Room One".equals(parsed.get(0).name), "parsed sanitized name");
        check("".equals(parsed.get(0).description), "parsed null description");
        check(parsed.get(0).preferredGameId == -1L, "parsed unquoted uint64: " + Long.toUnsignedString(parsed.get(0).preferredGameId));
        check(parsed.get(1).preferredGameId == -1L, "parsed quoted uint64: " + Long.toUnsignedString(parsed.get(1).preferredGameId));
        check(parsed.get(2).preferredGameId == 0L, "parsed overflow uint64 -> 0");
        check(parsed.get(3).preferredGameId == 0L, "parsed negative id -> 0");
        check(parsed.get(0).players.size() == 1 && "P1".equals(parsed.get(0).players.get(0).nickname), "parsed player");

        System.out.println("ok");
    }
}
