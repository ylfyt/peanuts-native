package dev.peanuts.eden;

public final class EdenLobbyStateJvmTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        EdenLobbyState empty = EdenLobbyState.parse("");
        check(empty.state == EdenLobbyState.OFF, "empty state off");
        check(!empty.isSessionOpen(), "empty not open");
        check(empty.badgeLabel().isEmpty(), "empty badge");
        check(empty.rttMs == -1, "empty rttMs");

        EdenLobbyState fallback = EdenLobbyState.parse("H\t0\t0\t\t\t0\t\t\t\t-1\n");
        check(fallback.state == EdenLobbyState.OFF, "fallback state");
        check(fallback.fakeIp.isEmpty(), "fallback fakeIp empty: " + fallback.fakeIp);
        check(fallback.rttMs == -1, "fallback rttMs");

        // Legacy 9-column header (no rtt_ms column)
        String raw = ""
                + "H\t2\t8\tMario Club\t\t42\t192.168.1.50:24872\tTester\t192.168.1.2\n"
                + "M\tHostPlayer\t192.168.1.1\tSuper Mario 3D World\t010028600ebda000\t2.0.0\n"
                + "M\tBotPlayer\t192.168.1.3\tMario Kart 8 Deluxe\t0100152000022000\n"
                + "M\tTester\t192.168.1.2\t\t0000000000000000\t\n"
                + "C\t10\t1\t\tTester joined the room\n"
                + "C\t11\t0\tHostPlayer\thello world\t4980\n";
        EdenLobbyState s = EdenLobbyState.parse(raw);
        check(s.state == EdenLobbyState.CONNECTED, "connected state");
        check(s.isSessionOpen(), "session open");
        check(s.slots == 8, "slots");
        check("Mario Club".equals(s.roomName), "room name");
        check(s.version == 42, "version");
        check("192.168.1.2".equals(s.fakeIp), "fakeIp");
        check(s.rttMs == -1, "legacy 9-col rttMs omitted");
        check("3/8".equals(s.badgeLabel()), "badgeLabel: " + s.badgeLabel());
        check("3/8".equals(s.roomHudText(false)), "roomHudText guest no rtt");
        check("3/8".equals(s.roomHudText(true)), "roomHudText host no rtt");
        check(s.members.size() == 3, "members count");
        check("Super Mario 3D World".equals(s.members.get(0).gameName), "member game");
        check("2.0.0".equals(s.members.get(0).gameVersion), "member gameVersion");
        check("Super Mario 3D World (2.0.0)".equals(s.members.get(0).gameDisplay()), "gameDisplay with version");
        check("Mario Kart 8 Deluxe".equals(s.members.get(1).gameDisplay()), "gameDisplay without version");
        check("In lobby".equals(s.members.get(2).gameDisplay()), "gameDisplay in lobby");
        check(s.chat.size() == 2, "chat count");
        check(s.chat.get(0).system && "Tester joined the room".equals(s.chat.get(0).text) && s.chat.get(0).timePrefix().isEmpty(), "sys chat");
        check(!s.chat.get(1).system && "HostPlayer".equals(s.chat.get(1).sender) && "hello world".equals(s.chat.get(1).text), "user chat");
        check("[01:23] ".equals(s.chat.get(1).timePrefix(java.util.TimeZone.getTimeZone("UTC"))), "chat timePrefix: " + s.chat.get(1).timePrefix(java.util.TimeZone.getTimeZone("UTC")));

        // 10-column header with valid RTT, slots > 0 and slots == 0, guest vs host HUD
        EdenLobbyState withRtt = EdenLobbyState.parse("H\t2\t8\tMario Club\t\t42\t192.168.1.50:24872\tTester\t192.168.1.2\t42\n"
                + "M\tA\t192.168.1.1\t\t0000000000000000\t\n"
                + "M\tB\t192.168.1.2\t\t0000000000000000\t\n");
        check(withRtt.rttMs == 42, "rttMs 42");
        check("2/8 \u00b7 42ms".equals(withRtt.roomHudText(false)), "roomHudText guest with rtt: " + withRtt.roomHudText(false));
        check("2/8".equals(withRtt.roomHudText(true)), "roomHudText host hides rtt");

        EdenLobbyState noSlotsRtt = EdenLobbyState.parse("H\t2\t0\tRoom\t\t1\t1.2.3.4:24872\tMe\t192.168.1.2\t99\n"
                + "M\tMe\t192.168.1.2\t\t0000000000000000\t\n");
        check("1 \u00b7 99ms".equals(noSlotsRtt.roomHudText(false)), "no slots guest rtt");
        check("1".equals(noSlotsRtt.roomHudText(true)), "no slots host hides rtt");

        // 0, negative, and invalid RTT normalize to -1
        for (String bad : new String[]{"0", "-5", "abc"}) {
            EdenLobbyState b = EdenLobbyState.parse("H\t2\t8\tR\t\t1\th:1\tMe\t1.2.3.4\t" + bad + "\n");
            check(b.rttMs == -1, "bad rtt normalized: " + bad);
            check("0/8".equals(b.roomHudText(false)), "bad rtt hidden in hud: " + bad);
        }
        EdenLobbyState ctorZero = new EdenLobbyState(EdenLobbyState.CONNECTED, 4, "R", "", 1, "h:1", "Me", "1.2.3.4", 0,
                java.util.Collections.emptyList(), java.util.Collections.emptyList());
        check(ctorZero.rttMs == -1, "ctor normalizes 0 to -1");

        // pingTier thresholds
        check(EdenLobbyState.pingTier(-1) == -1 && EdenLobbyState.pingTier(0) == -1, "tier none");
        check(EdenLobbyState.pingTier(1) == 0 && EdenLobbyState.pingTier(50) == 0, "tier green");
        check(EdenLobbyState.pingTier(51) == 1 && EdenLobbyState.pingTier(150) == 1, "tier amber");
        check(EdenLobbyState.pingTier(151) == 2 && EdenLobbyState.pingTier(500) == 2, "tier red");

        EdenLobbyState conn = EdenLobbyState.parse("H\t1\t8\tMario Club\t\t1\t192.168.1.50:24872\tTester\t0.0.0.0\t42\n");
        check("reconnecting".equals(conn.roomHudText(false)) && "reconnecting".equals(conn.roomHudText(true)), "connecting roomHud");

        EdenLobbyState reconn = EdenLobbyState.parse("H\t3\t8\tMario Club\tlost\t43\t192.168.1.50:24872\tTester\t0.0.0.0\t-1\n");
        check(reconn.isSessionOpen(), "reconnecting open");
        check("!".equals(reconn.badgeLabel()), "reconn badge");
        check("reconnecting".equals(reconn.roomHudText(false)) && "reconnecting".equals(reconn.roomHudText(true)), "reconn roomHud");

        EdenLobbyState failed = EdenLobbyState.parse("H\t4\t0\t\tWrong room password.\t9\t192.168.1.50:24872\tTester\t0.0.0.0\t42\n");
        check(!failed.isSessionOpen(), "failed closed");
        check("Wrong room password.".equals(failed.error), "failed error");
        check(failed.badgeLabel().isEmpty(), "failed badge empty");
        check("offline".equals(failed.roomHudText(false)) && "offline".equals(failed.roomHudText(true)), "failed roomHud");

        System.out.println("ok");
    }
}
