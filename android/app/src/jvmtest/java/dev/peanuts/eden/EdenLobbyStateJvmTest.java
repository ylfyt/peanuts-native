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
        check("3/8".equals(s.badgeLabel()), "badgeLabel: " + s.badgeLabel());
        check("3/8".equals(s.roomHudText()), "roomHudText");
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

        EdenLobbyState reconn = EdenLobbyState.parse("H\t3\t8\tMario Club\tlost\t43\t192.168.1.50:24872\tTester\t0.0.0.0\n");
        check(reconn.isSessionOpen(), "reconnecting open");
        check("!".equals(reconn.badgeLabel()), "reconn badge");
        check("reconnecting".equals(reconn.roomHudText()), "reconn roomHud");

        EdenLobbyState failed = EdenLobbyState.parse("H\t4\t0\t\tWrong room password.\t9\t192.168.1.50:24872\tTester\t0.0.0.0\n");
        check(!failed.isSessionOpen(), "failed closed");
        check("Wrong room password.".equals(failed.error), "failed error");
        check(failed.badgeLabel().isEmpty(), "failed badge empty");
        check("offline".equals(failed.roomHudText()), "failed roomHud");

        System.out.println("ok");
    }
}
