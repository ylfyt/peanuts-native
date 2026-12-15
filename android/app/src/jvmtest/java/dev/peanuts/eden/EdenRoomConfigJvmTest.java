package dev.peanuts.eden;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Pure-JVM self-check for {@link EdenRoomConfig}. */
public final class EdenRoomConfigJvmTest {
    private static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError("failed: " + what);
    }

    public static void main(String[] args) {
        // Accept all unicast IPv4 ranges (LAN, Tailscale 100.*, public IP) and domains
        check(EdenRoomConfig.hostError("192.168.1.50") == null, "LAN IPv4");
        check(EdenRoomConfig.hostError("100.64.12.34") == null, "Tailscale IPv4");
        check(EdenRoomConfig.hostError("100.101.102.103") == null, "Tailscale CGNAT IPv4");
        check(EdenRoomConfig.hostError("8.8.8.8") == null, "public IPv4");
        check(EdenRoomConfig.hostError("127.0.0.1") == null, "loopback IPv4");
        check(EdenRoomConfig.hostError("play.example.com") == null, "domain name");
        check(EdenRoomConfig.hostError("localhost") == null, "localhost");

        // Reject invalid / unusable hosts
        check(EdenRoomConfig.hostError("") != null, "empty host");
        check(EdenRoomConfig.hostError("0.0.0.0") != null, "0.0.0.0 rejected");
        check(EdenRoomConfig.hostError("255.255.255.255") != null, "broadcast rejected");
        check(EdenRoomConfig.hostError("224.0.0.1") != null, "multicast rejected");
        check(EdenRoomConfig.hostError("192.168.1.256") != null, "octet > 255");
        check(EdenRoomConfig.hostError("192.168.1.1:24872") != null, "colon in host");
        check(EdenRoomConfig.hostError("http://example.com") != null, "scheme in host");
        check(EdenRoomConfig.hostError("bad..domain") != null, "empty DNS label");

        // Port & username & password checks
        check(EdenRoomConfig.parsePort("") == EdenRoomConfig.DEFAULT_PORT, "blank port -> 24872");
        check(EdenRoomConfig.portError("24872") == null, "default port");
        check(EdenRoomConfig.portError("0") != null, "port 0");
        check(EdenRoomConfig.portError("65536") != null, "port 65536");
        check(EdenRoomConfig.usernameError("") == null, "blank username");
        check(EdenRoomConfig.usernameError("abc") != null, "short username");
        check(EdenRoomConfig.usernameError("Alice_01") == null, "valid username");
        check(EdenRoomConfig.usernameError("invalid@name") != null, "bad char username");
        check(EdenRoomConfig.passwordError("secret") == null, "password");
        check(EdenRoomConfig.passwordError("a\nb") != null, "newline in password");

        // Serialize + parse round-trip
        EdenRoomConfig c = new EdenRoomConfig(true, "100.80.1.2", 24872, "PlayerOne", "my-pass");
        EdenRoomConfig round = EdenRoomConfig.parse(c.serialize());
        check(round.enabled && round.active(), "active after round-trip");
        check("100.80.1.2".equals(round.host) && round.port == 24872, "host/port round-trip");
        check("PlayerOne".equals(round.username) && "my-pass".equals(round.password), "nick/pass round-trip");

        List<String> want = Arrays.asList(
                "DM_EDEN_ROOM=100.80.1.2:24872",
                "DM_EDEN_NICK=PlayerOne",
                "DM_EDEN_PASS=my-pass",
                "DM_UID=0123456789abcdef0123456789abcdef");
        check(want.equals(round.envLines("0123456789abcdef0123456789abcdef")), "envLines");

        EdenRoomConfig off = new EdenRoomConfig(false, "100.80.1.2", 24872, "PlayerOne", "my-pass");
        check(Collections.emptyList().equals(off.envLines("0123456789abcdef0123456789abcdef")), "off -> empty env");
        System.out.println("ok");
    }
}
