package dev.peanuts.eden;

import java.nio.charset.StandardCharsets;

/**
 * Settings and pure-Java helpers for hosting a private Eden-compatible room (JVM-testable).
 * Stored in {@code files/eden/host.txt} (excluded from cloud backup via {@code eden}).
 */
public final class EdenHostConfig {
    public static final int MIN_SLOTS = 2;
    public static final int MAX_SLOTS = 16;
    public static final int DEFAULT_SLOTS = 8;
    public static final int MAX_ROOM_NAME_BYTES = 64;

    public static final class ShareAddr {
        public final String label;
        public final String ip;

        public ShareAddr(String label, String ip) {
            this.label = label;
            this.ip = ip;
        }

        public String formatted(int port) {
            return label + " " + ip + ":" + port;
        }
    }

    public final String roomName;
    public final int port;
    public final int slots;
    public final String password;

    public EdenHostConfig(String roomName, int port, int slots, String password) {
        this.roomName = cleanRoomName(roomName);
        this.port = port >= 1 && port <= 65535 ? port : EdenRoomConfig.DEFAULT_PORT;
        this.slots = slots >= MIN_SLOTS && slots <= MAX_SLOTS ? slots : DEFAULT_SLOTS;
        this.password = password == null ? "" : password.replace("\r", "").replace("\n", "");
    }

    public static EdenHostConfig empty() {
        return new EdenHostConfig("", EdenRoomConfig.DEFAULT_PORT, DEFAULT_SLOTS, "");
    }

    public static String cleanRoomName(String raw) {
        if (raw == null) return "";
        return raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
    }

    public static String defaultRoomName(String username) {
        String u = username == null ? "" : username.trim();
        return u.isEmpty() ? "Peanuts Room" : u + "'s Room";
    }

    public static String roomNameError(String raw) {
        String s = cleanRoomName(raw);
        if (s.isEmpty()) return "Enter a room name.";
        if (s.getBytes(StandardCharsets.UTF_8).length > MAX_ROOM_NAME_BYTES) {
            return "Room name is too long (max 64 bytes).";
        }
        return null;
    }

    public static int parsePort(String raw) {
        return EdenRoomConfig.parsePort(raw);
    }

    public static String portError(String raw) {
        return EdenRoomConfig.portError(raw);
    }

    public static int parseSlots(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return DEFAULT_SLOTS;
        try {
            int v = Integer.parseInt(s);
            return (v >= MIN_SLOTS && v <= MAX_SLOTS) ? v : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String slotsError(String raw) {
        return parseSlots(raw) > 0 ? null : "Enter max players between 2 and 16.";
    }

    public static String passwordError(String raw) {
        return EdenRoomConfig.passwordError(raw);
    }

    public String serialize() {
        return "v=1\n"
                + "room_name=" + cleanRoomName(roomName) + "\n"
                + "port=" + port + "\n"
                + "slots=" + slots + "\n"
                + "password=" + password + "\n";
    }

    public static EdenHostConfig parse(String text) {
        if (text == null || text.isEmpty()) return empty();
        String name = "", pass = "";
        int p = EdenRoomConfig.DEFAULT_PORT;
        int sl = DEFAULT_SLOTS;
        for (String line : text.split("\n")) {
            if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') line = line.substring(0, line.length() - 1);
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String k = line.substring(0, eq);
            String v = line.substring(eq + 1);
            switch (k) {
                case "room_name": name = cleanRoomName(v); break;
                case "port": { int parsed = parsePort(v); if (parsed > 0) p = parsed; break; }
                case "slots": { int parsed = parseSlots(v); if (parsed > 0) sl = parsed; break; }
                case "password": pass = v; break;
                default: break;
            }
        }
        return new EdenHostConfig(name, p, sl, pass);
    }

    /**
     * Classifies a candidate interface IPv4 as {@code "Wi-Fi"}, {@code "VPN"}, or {@code null}.
     * Filters cellular/virtual interfaces (matching {@code dev.peanuts.local.LanAddress}) and link-local {@code 169.254.0.0/16}.
     * Only labels {@code 100.64.0.0/10} as VPN when it comes from a VPN/tunnel interface so carrier CGNAT is ignored.
     */
    public static String classifyInterfaceIp(String ifName, String ipv4, boolean isVpnTransport) {
        if (ifName == null || ipv4 == null) return null;
        if (ifName.matches("(rmnet|ccmni|clat|v4-|dummy|ifb|ip6tnl|sit).*")) return null;
        String[] parts = ipv4.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 3) return null;
            try { o[i] = Integer.parseInt(parts[i]); } catch (NumberFormatException e) { return null; }
            if (o[i] < 0 || o[i] > 255) return null;
        }
        if (o[0] == 127 || o[0] == 0 || o[0] >= 224) return null;
        if (o[0] == 169 && o[1] == 254) return null;
        boolean cgnat = o[0] == 100 && o[1] >= 64 && o[1] <= 127;
        boolean tunnelIf = isVpnTransport || ifName.matches("(tun|tailscale).*");
        if (cgnat) return tunnelIf ? "VPN" : null;
        boolean rfc1918 = o[0] == 10
                || (o[0] == 172 && o[1] >= 16 && o[1] <= 31)
                || (o[0] == 192 && o[1] == 168);
        return rfc1918 ? (tunnelIf ? "VPN" : "Wi-Fi") : null;
    }
}
