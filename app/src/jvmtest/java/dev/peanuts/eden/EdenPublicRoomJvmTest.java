package dev.peanuts.eden;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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
        check(EdenPublicRoom.filter(both, "", true, false).size() == 1, "openOnly filter");
        check(EdenPublicRoom.filter(both, "", false, true).size() == 1, "notFullOnly filter");
        check(EdenPublicRoom.filter(both, "alice", false, false).size() == 1, "search player nick");
        check(EdenPublicRoom.filter(both, "smash", false, false).size() == 1, "search game");
        check(EdenPublicRoom.filter(both, "missing", false, false).isEmpty(), "search miss");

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
                        + "\"preferredGameName\":\"MK8\",\"players\":[null,{\"nickname\":\"P1\",\"gameName\":null}]}"
                        + "]}");
        check(parsed.size() == 1, "parsed valid count: " + parsed.size());
        check("Room One".equals(parsed.get(0).name), "parsed sanitized name");
        check("".equals(parsed.get(0).description), "parsed null description");
        check(parsed.get(0).players.size() == 1 && "P1".equals(parsed.get(0).players.get(0).nickname), "parsed player");

        System.out.println("ok");
    }
}
