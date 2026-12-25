package dev.peanuts.eden;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Persistent recent joined Eden rooms list (pure Java, JVM-testable).
 * Stored in {@code files/eden/recents.txt} on successful room join, deduplicated by {@code host:port}
 * (newest first, capped at {@value #MAX_RECENT} entries).
 */
public final class EdenRecentRooms {
    public static final int MAX_RECENT = 10;

    public static final class Entry {
        public final String host;
        public final int port;
        public final String roomName;
        public final String password;
        public final long lastJoinedMs;
        public final boolean isPublic;

        public Entry(String host, int port, String roomName, String password, long lastJoinedMs, boolean isPublic) {
            this.host = EdenRoomConfig.cleanHost(host);
            this.port = port >= 1 && port <= 65535 ? port : EdenRoomConfig.DEFAULT_PORT;
            this.roomName = cleanName(roomName);
            this.password = password == null ? "" : password;
            this.lastJoinedMs = Math.max(0L, lastJoinedMs);
            this.isPublic = isPublic;
        }

        public String key() {
            return host.toLowerCase(Locale.ROOT) + ":" + port;
        }

        public String addressLabel() {
            return host + ":" + port;
        }

        public String displayName() {
            return !roomName.isEmpty() ? roomName : addressLabel();
        }
    }

    private EdenRecentRooms() {}

    static String cleanName(String raw) {
        if (raw == null) return "";
        return raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
    }

    private static String escapeField(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '\t': sb.append("\\t"); break;
                case '\r': sb.append("\\r"); break;
                case '\n': sb.append("\\n"); break;
                default: sb.append(c); break;
            }
        }
        return sb.toString();
    }

    private static String unescapeField(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case '\\': sb.append('\\'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'n': sb.append('\n'); break;
                    default: sb.append(n); break;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static List<Entry> record(
            List<Entry> current, String host, int port, String roomName, String password, long nowMs, boolean isPublic) {
        String h = EdenRoomConfig.cleanHost(host);
        if (EdenRoomConfig.hostError(h) != null || port < 1 || port > 65535) {
            return current != null ? current : Collections.emptyList();
        }
        String cleanedName = cleanName(roomName);
        String key = h.toLowerCase(Locale.ROOT) + ":" + port;
        List<Entry> next = new ArrayList<>();
        String prevName = "";
        if (current != null) {
            for (Entry e : current) {
                if (e.key().equals(key)) {
                    if (prevName.isEmpty()) prevName = e.roomName;
                } else {
                    next.add(e);
                }
            }
        }
        String finalName = !cleanedName.isEmpty() ? cleanedName : prevName;
        next.add(0, new Entry(h, port, finalName, password, nowMs, isPublic));
        if (next.size() > MAX_RECENT) {
            next = new ArrayList<>(next.subList(0, MAX_RECENT));
        }
        return Collections.unmodifiableList(next);
    }

    public static List<Entry> remove(List<Entry> current, String host, int port) {
        if (current == null || current.isEmpty()) return Collections.emptyList();
        String key = EdenRoomConfig.cleanHost(host).toLowerCase(Locale.ROOT) + ":" + port;
        List<Entry> next = new ArrayList<>();
        for (Entry e : current) {
            if (!e.key().equals(key)) next.add(e);
        }
        return Collections.unmodifiableList(next);
    }

    public static String serialize(List<Entry> entries) {
        StringBuilder sb = new StringBuilder("v=1\n");
        if (entries != null) {
            int count = Math.min(entries.size(), MAX_RECENT);
            for (int i = 0; i < count; i++) {
                Entry e = entries.get(i);
                sb.append(e.host).append('\t')
                        .append(e.port).append('\t')
                        .append(escapeField(e.roomName)).append('\t')
                        .append(escapeField(e.password)).append('\t')
                        .append(e.lastJoinedMs).append('\t')
                        .append(e.isPublic ? '1' : '0').append('\n');
            }
        }
        return sb.toString();
    }

    public static List<Entry> parse(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        List<Entry> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
                line = line.substring(0, line.length() - 1);
            }
            if (line.isEmpty() || line.startsWith("v=")) continue;
            String[] f = line.split("\t", -1);
            if (f.length < 5) continue;
            String h = EdenRoomConfig.cleanHost(f[0]);
            int p = EdenRoomConfig.parsePort(f[1]);
            if (EdenRoomConfig.hostError(h) != null || p < 1 || p > 65535) continue;
            String name = unescapeField(f[2]);
            String pass = unescapeField(f[3]);
            long ts = 0L;
            try { ts = Long.parseLong(f[4].trim()); } catch (NumberFormatException ignored) {}
            boolean pub = f.length >= 6 && "1".equals(f[5].trim());
            out.add(new Entry(h, p, name, pass, ts, pub));
            if (out.size() >= MAX_RECENT) break;
        }
        return Collections.unmodifiableList(out);
    }
}
