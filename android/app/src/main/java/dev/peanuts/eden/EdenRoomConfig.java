package dev.peanuts.eden;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Global settings for joining an Eden-compatible multiplayer room (pure Java, JVM-testable).
 * Stored in a plain file ({@code files/eden/room.txt}) so both the launcher process and {@code :game} always read the latest state.
 */
public final class EdenRoomConfig {
    public static final int DEFAULT_PORT = 24872;
    public static final int MAX_PASS_BYTES = 63;

    public final boolean enabled;
    public final String host;
    public final int port;
    public final String username;
    public final String password;

    public EdenRoomConfig(boolean enabled, String host, int port, String username, String password) {
        this.enabled = enabled;
        this.host = cleanHost(host);
        this.port = port >= 1 && port <= 65535 ? port : DEFAULT_PORT;
        this.username = username == null ? "" : username.trim();
        this.password = stripLines(password);
    }

    public static EdenRoomConfig empty() {
        return new EdenRoomConfig(false, "", DEFAULT_PORT, "", "");
    }

    public boolean active() {
        return enabled && hostError(host) == null && usernameError(username) == null && passwordError(password) == null;
    }

    public static String cleanHost(String raw) {
        return raw == null ? "" : raw.trim();
    }

    public static String hostError(String raw) {
        String h = cleanHost(raw);
        if (h.isEmpty()) return "Enter a host IP address or domain name.";
        if (h.contains("://") || h.indexOf('/') >= 0) return "Enter only the host IP or domain (no http:// or path).";
        if (h.indexOf(':') >= 0) return "Put the port in the Port field below.";
        if (h.length() > 253) return "Host name is too long.";
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '-';
            if (!ok) return "Host contains invalid characters.";
        }
        if (looksNumericIpv4(h)) return ipv4Error(h);
        if (h.startsWith(".") || h.endsWith(".")) return "Enter a valid domain name.";
        String[] labels = h.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                return "Enter a valid domain name.";
            }
        }
        return null;
    }

    private static boolean looksNumericIpv4(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < '0' || c > '9') && c != '.') return false;
        }
        return s.indexOf('.') >= 0;
    }

    private static String ipv4Error(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return "Enter a valid IPv4 address (4 numbers separated by dots).";
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 3) return "Enter a valid IPv4 address.";
            int v = Integer.parseInt(parts[i]);
            if (v > 255) return "IPv4 numbers must be 0 to 255.";
            o[i] = v;
        }
        boolean allZero = o[0] == 0 && o[1] == 0 && o[2] == 0 && o[3] == 0;
        boolean bcast = o[0] == 255 && o[1] == 255 && o[2] == 255 && o[3] == 255;
        boolean multicast = o[0] >= 224 && o[0] <= 239;
        if (allZero || bcast || multicast) return "Enter a usable host IPv4 address.";
        return null;
    }

    public static int parsePort(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return DEFAULT_PORT;
        try {
            int p = Integer.parseInt(s);
            return (p >= 1 && p <= 65535) ? p : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String portError(String raw) {
        return parsePort(raw) > 0 ? null : "Enter a port between 1 and 65535 (default 24872).";
    }

    public static String usernameError(String raw) {
        if (raw == null) return null;
        String u = raw.trim();
        if (u.isEmpty()) return null;
        if (u.length() < 4 || u.length() > 20) return "Username must be 4 to 20 characters (or blank for auto).";
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == ' ' || c == '.' || c == '_' || c == '-';
            if (!ok) return "Username allows A-Z, a-z, 0-9, space, . _ - only.";
        }
        return null;
    }

    public static String passwordError(String raw) {
        if (raw == null) return null;
        if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) return "Password must be a single line.";
        if (raw.getBytes(StandardCharsets.UTF_8).length > MAX_PASS_BYTES) return "Password is too long (max 63 bytes).";
        return null;
    }

    private static String stripLines(String s) {
        return s == null ? "" : s.replace("\r", "").replace("\n", "");
    }

    public String serialize() {
        return "v=1\n"
                + "enabled=" + (enabled ? "1" : "0") + "\n"
                + "host=" + stripLines(host) + "\n"
                + "port=" + port + "\n"
                + "username=" + stripLines(username) + "\n"
                + "password=" + stripLines(password) + "\n";
    }

    public static EdenRoomConfig parse(String text) {
        if (text == null || text.isEmpty()) return empty();
        boolean en = false;
        String h = "", user = "", pass = "";
        int p = DEFAULT_PORT;
        for (String line : text.split("\n")) {
            if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') line = line.substring(0, line.length() - 1);
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String k = line.substring(0, eq);
            String v = line.substring(eq + 1);
            switch (k) {
                case "enabled": en = "1".equals(v.trim()); break;
                case "host": h = v.trim(); break;
                case "port": { int parsed = parsePort(v); if (parsed > 0) p = parsed; break; }
                case "username": user = v.trim(); break;
                case "password": pass = v; break;
                default: break;
            }
        }
        return new EdenRoomConfig(en, h, p, user, pass);
    }

    public String summary() {
        if (!active()) return "Off";
        return host + ":" + port;
    }

    public List<String> envLines(String dmUid) {
        if (!active()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        out.add("DM_EDEN_ROOM=" + host + ":" + port);
        if (!username.isEmpty()) out.add("DM_EDEN_NICK=" + username);
        if (!password.isEmpty()) out.add("DM_EDEN_PASS=" + password);
        if (dmUid != null && !dmUid.isEmpty()) out.add("DM_UID=" + dmUid);
        return Collections.unmodifiableList(out);
    }
}
