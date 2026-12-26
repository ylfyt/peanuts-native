package dev.peanuts.eden;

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
        check(EdenRoomConfig.hostError("laptop1") != null, "single-label laptop1 rejected");
        check(EdenRoomConfig.hostError("livingroom") != null, "single-label livingroom rejected");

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

        // Serialize + parse round-trip (and legacy enabled= line ignored)
        EdenRoomConfig c = new EdenRoomConfig("100.80.1.2", 24872, "PlayerOne", "my-pass");
        EdenRoomConfig round = EdenRoomConfig.parse(c.serialize());
        check("100.80.1.2".equals(round.host) && round.port == 24872, "host/port round-trip");
        check("PlayerOne".equals(round.username) && "my-pass".equals(round.password), "nick/pass round-trip");

        EdenRoomConfig legacy = EdenRoomConfig.parse("v=1\nenabled=1\nhost=play.example.com\nport=25000\nusername=Alice\npassword=pw\n");
        check("play.example.com".equals(legacy.host) && legacy.port == 25000, "legacy enabled= ignored");
        check("Alice".equals(legacy.username) && "pw".equals(legacy.password), "legacy nick/pass");
        System.out.println("ok");
    }
}
