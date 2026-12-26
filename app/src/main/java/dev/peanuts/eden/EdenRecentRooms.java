package dev.peanuts.eden;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Persistent pinned and recent joined Eden rooms list (pure Java, JVM-testable).
 * Stored in {@code files/eden/recents.txt}, deduplicated by {@code host:port}
 * (pinned first up to {@value #MAX_PINNED}, then unpinned newest-first up to {@value #MAX_RECENT}).
 */
public final class EdenRecentRooms {
    public static final int MAX_RECENT = 10;
    public static final int MAX_PINNED = 40;
    private static final int MAX_PARSE_LINES = 500;

    public static final class Entry {
        public final String host;
        public final int port;
        public final String roomName;
        public final String password;
        public final long lastJoinedMs;
        public final boolean isPublic;
        public final boolean pinned;

        public Entry(String host, int port, String roomName, String password, long lastJoinedMs, boolean isPublic) {
            this(host, port, roomName, password, lastJoinedMs, isPublic, false);
        }

        public Entry(String host, int port, String roomName, String password, long lastJoinedMs, boolean isPublic, boolean pinned) {
            this.host = EdenRoomConfig.cleanHost(host);
            this.port = port >= 1 && port <= 65535 ? port : EdenRoomConfig.DEFAULT_PORT;
            this.roomName = cleanName(roomName);
            this.password = password == null ? "" : password;
            this.lastJoinedMs = Math.max(0L, lastJoinedMs);
            this.isPublic = isPublic;
            this.pinned = pinned;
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

    /** Deduplicates case-insensitively by {@code host:port}, orders pinned before unpinned, and applies independent caps. */
    private static List<Entry> normalize(List<Entry> entries) {
        if (entries == null || entries.isEmpty()) return Collections.emptyList();
        List<Entry> pinned = new ArrayList<>();
        List<Entry> unpinned = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Entry e : entries) {
            if (e == null || !seen.add(e.key())) continue;
            if (e.pinned) {
                if (pinned.size() < MAX_PINNED) pinned.add(e);
            } else if (unpinned.size() < MAX_RECENT) {
                unpinned.add(e);
            }
        }
        List<Entry> out = new ArrayList<>(pinned.size() + unpinned.size());
        out.addAll(pinned);
        out.addAll(unpinned);
        return Collections.unmodifiableList(out);
    }

    public static List<Entry> record(
            List<Entry> current, String host, int port, String roomName, String password, long nowMs, boolean isPublic) {
        String h = EdenRoomConfig.cleanHost(host);
        if (EdenRoomConfig.hostError(h) != null || port < 1 || port > 65535) {
            return current != null ? current : Collections.emptyList();
        }
        String cleanedName = cleanName(roomName);
        String key = h.toLowerCase(Locale.ROOT) + ":" + port;
        List<Entry> base = normalize(current);
        List<Entry> next = new ArrayList<>(base.size() + 1);
        Entry existing = null;
        int existingIdx = -1;
        for (int i = 0; i < base.size(); i++) {
            Entry e = base.get(i);
            if (e.key().equals(key)) {
                existing = e;
                existingIdx = i;
                break;
            }
        }
        String finalName = !cleanedName.isEmpty() ? cleanedName : (existing != null ? existing.roomName : "");
        if (existing != null && existing.pinned) {
            // Re-joining a pinned room updates metadata in place without changing its pinned position.
            next.addAll(base);
            next.set(existingIdx, new Entry(h, port, finalName, password, nowMs, isPublic, true));
            return normalize(next);
        }
        next.add(new Entry(h, port, finalName, password, nowMs, isPublic, false));
        for (Entry e : base) {
            if (!e.key().equals(key)) next.add(e);
        }
        return normalize(next);
    }

    /**
     * Toggles the pinned state for {@code host:port}.
     * Returns the exact {@code current} reference on any no-op (missing entry, or already at {@value #MAX_PINNED} when pinning).
     */
    public static List<Entry> togglePin(List<Entry> current, String host, int port) {
        if (current == null || current.isEmpty()) return current;
        String key = EdenRoomConfig.cleanHost(host).toLowerCase(Locale.ROOT) + ":" + port;
        List<Entry> base = normalize(current);
        Entry target = null;
        int pinnedCount = 0;
        for (Entry e : base) {
            if (e.pinned) pinnedCount++;
            if (e.key().equals(key)) target = e;
        }
        if (target == null) return current;
        if (!target.pinned && pinnedCount >= MAX_PINNED) return current;

        boolean nextPinned = !target.pinned;
        Entry updated = new Entry(target.host, target.port, target.roomName, target.password, target.lastJoinedMs, target.isPublic, nextPinned);
        List<Entry> next = new ArrayList<>(base.size());
        next.add(updated);
        for (Entry e : base) {
            if (!e.key().equals(key)) next.add(e);
        }
        return normalize(next);
    }

    /**
     * Moves a pinned entry by {@code delta} ({@code -1} up, {@code +1} down) within the pinned group.
     * Returns the exact {@code current} reference on any no-op ({@code delta == 0}, missing/unpinned entry, or out-of-bounds).
     */
    public static List<Entry> movePin(List<Entry> current, String host, int port, int delta) {
        if (current == null || current.isEmpty() || delta == 0) return current;
        String key = EdenRoomConfig.cleanHost(host).toLowerCase(Locale.ROOT) + ":" + port;
        List<Entry> base = normalize(current);
        List<Entry> pinned = new ArrayList<>();
        List<Entry> unpinned = new ArrayList<>();
        int idx = -1;
        for (Entry e : base) {
            if (e.pinned) {
                if (e.key().equals(key)) idx = pinned.size();
                pinned.add(e);
            } else {
                unpinned.add(e);
            }
        }
        if (idx < 0) return current;
        int to = idx + delta;
        if (to < 0 || to >= pinned.size()) return current;
        Entry moving = pinned.remove(idx);
        pinned.add(to, moving);
        List<Entry> out = new ArrayList<>(pinned.size() + unpinned.size());
        out.addAll(pinned);
        out.addAll(unpinned);
        return Collections.unmodifiableList(out);
    }

    public static List<Entry> remove(List<Entry> current, String host, int port) {
        if (current == null || current.isEmpty()) return Collections.emptyList();
        String key = EdenRoomConfig.cleanHost(host).toLowerCase(Locale.ROOT) + ":" + port;
        List<Entry> next = new ArrayList<>();
        for (Entry e : current) {
            if (!e.key().equals(key)) next.add(e);
        }
        return normalize(next);
    }

    public static String serialize(List<Entry> entries) {
        StringBuilder sb = new StringBuilder("v=1\n");
        for (Entry e : normalize(entries)) {
            sb.append(e.host).append('\t')
                    .append(e.port).append('\t')
                    .append(escapeField(e.roomName)).append('\t')
                    .append(escapeField(e.password)).append('\t')
                    .append(e.lastJoinedMs).append('\t')
                    .append(e.isPublic ? '1' : '0').append('\t')
                    .append(e.pinned ? '1' : '0').append('\n');
        }
        return sb.toString();
    }

    public static List<Entry> parse(String text) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        List<Entry> pinned = new ArrayList<>();
        List<Entry> unpinned = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int linesSeen = 0;
        for (String line : text.split("\n")) {
            if (++linesSeen > MAX_PARSE_LINES) break;
            if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
                line = line.substring(0, line.length() - 1);
            }
            if (line.isEmpty() || line.startsWith("v=")) continue;
            String[] f = line.split("\t", -1);
            if (f.length < 5) continue;
            String h = EdenRoomConfig.cleanHost(f[0]);
            int p = EdenRoomConfig.parsePort(f[1]);
            if (EdenRoomConfig.hostError(h) != null || p < 1 || p > 65535) continue;
            String key = h.toLowerCase(Locale.ROOT) + ":" + p;
            if (!seen.add(key)) continue;
            String name = unescapeField(f[2]);
            String pass = unescapeField(f[3]);
            long ts = 0L;
            try { ts = Long.parseLong(f[4].trim()); } catch (NumberFormatException ignored) {}
            boolean pub = f.length >= 6 && "1".equals(f[5].trim());
            boolean pin = f.length >= 7 && "1".equals(f[6].trim());
            Entry e = new Entry(h, p, name, pass, ts, pub, pin);
            if (pin) {
                if (pinned.size() < MAX_PINNED) pinned.add(e);
            } else if (unpinned.size() < MAX_RECENT) {
                unpinned.add(e);
            }
            if (pinned.size() >= MAX_PINNED && unpinned.size() >= MAX_RECENT) break;
        }
        List<Entry> out = new ArrayList<>(pinned.size() + unpinned.size());
        out.addAll(pinned);
        out.addAll(unpinned);
        return Collections.unmodifiableList(out);
    }
}
