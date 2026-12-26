package dev.peanuts.eden;

/**
 * Pure-JVM tests for {@link EdenHostConfig}: validation, optional port default, host.txt round-trip,
 * and IPv4 LAN / Tailscale classification (filtering cellular CGNAT and link-local addresses).
 */
public final class EdenHostConfigJvmTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        check(EdenHostConfig.defaultRoomName("").equals("Peanuts Room"), "default empty");
        check(EdenHostConfig.defaultRoomName(" Alice ").equals("Alice's Room"), "default named");

        check(EdenHostConfig.roomNameError("") != null, "empty name");
        check(EdenHostConfig.roomNameError("   \t\n ") != null, "blank name");
        check(EdenHostConfig.roomNameError("My Room") == null, "valid name");
        check(EdenHostConfig.roomNameError("a".repeat(64)) == null, "64-byte name");
        check(EdenHostConfig.roomNameError("a".repeat(65)) != null, "65-byte name");

        // Optional port defaults to 24872 when blank; rejects invalid values
        check(EdenHostConfig.parsePort("") == EdenRoomConfig.DEFAULT_PORT, "blank port default");
        check(EdenHostConfig.parsePort("  ") == EdenRoomConfig.DEFAULT_PORT, "spaces port default");
        check(EdenHostConfig.portError("") == null, "blank port ok");
        check(EdenHostConfig.parsePort("25000") == 25000, "custom port");
        check(EdenHostConfig.portError("0") != null, "port 0 invalid");
        check(EdenHostConfig.portError("65536") != null, "port 65536 invalid");

        check(EdenHostConfig.parseSlots("") == EdenHostConfig.DEFAULT_SLOTS, "blank slots default");
        check(EdenHostConfig.slotsError("1") != null, "slots 1 invalid");
        check(EdenHostConfig.slotsError("2") == null, "slots 2 ok");
        check(EdenHostConfig.slotsError("16") == null, "slots 16 ok");
        check(EdenHostConfig.slotsError("17") != null, "slots 17 invalid");

        check(EdenHostConfig.passwordError("ok") == null, "short pass");
        check(EdenHostConfig.passwordError("a".repeat(64)) != null, "long pass");
        check(EdenHostConfig.passwordError("a\nb") != null, "multiline pass");

        // Round-trip
        EdenHostConfig orig = new EdenHostConfig("Mario\nParty\tNight", 25001, 6, "secret=pw");
        EdenHostConfig parsed = EdenHostConfig.parse(orig.serialize());
        check(parsed.roomName.equals("Mario Party Night"), "round-trip name");
        check(parsed.port == 25001, "round-trip port");
        check(parsed.slots == 6, "round-trip slots");
        check(parsed.password.equals("secret=pw"), "round-trip pass");

        // IPv4 classification
        check("Wi-Fi".equals(EdenHostConfig.classifyInterfaceIp("wlan0", "192.168.1.42", false)), "wifi lan");
        check("Wi-Fi".equals(EdenHostConfig.classifyInterfaceIp("swlan0", "10.0.0.5", false)), "hotspot 10.x");
        check("Wi-Fi".equals(EdenHostConfig.classifyInterfaceIp("eth0", "172.16.5.9", false)), "eth 172.16");
        check(EdenHostConfig.classifyInterfaceIp("eth0", "172.32.0.1", false) == null, "172.32 public");
        check(EdenHostConfig.classifyInterfaceIp("rmnet0", "10.12.34.56", false) == null, "cellular 10.x");
        check(EdenHostConfig.classifyInterfaceIp("ccmni0", "100.64.10.20", false) == null, "cellular cgnat");
        check(EdenHostConfig.classifyInterfaceIp("wlan0", "100.64.10.20", false) == null, "non-vpn cgnat");
        check("VPN".equals(EdenHostConfig.classifyInterfaceIp("tun0", "100.101.102.103", false)), "tun0 vpn");
        check("VPN".equals(EdenHostConfig.classifyInterfaceIp("tailscale0", "100.64.0.1", false)), "tailscale0 vpn");
        check("VPN".equals(EdenHostConfig.classifyInterfaceIp("ppp0", "100.127.255.1", true)), "vpn transport");
        check("VPN".equals(EdenHostConfig.classifyInterfaceIp("tun0", "10.8.0.2", false)), "wireguard/openvpn 10.x");
        check("VPN".equals(EdenHostConfig.classifyInterfaceIp("zt0", "192.168.192.10", true)), "zerotier vpn transport");
        check(EdenHostConfig.classifyInterfaceIp("wlan0", "169.254.1.2", false) == null, "link-local");
        check(EdenHostConfig.classifyInterfaceIp("lo", "127.0.0.1", false) == null, "loopback");

        System.out.println("ok");
    }
}
