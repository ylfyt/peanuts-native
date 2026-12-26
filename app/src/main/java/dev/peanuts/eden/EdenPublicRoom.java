package dev.peanuts.eden;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Public Eden lobby room model, lobby API URL normalization/validation, and in-memory search/filter helpers
 * (pure Java, no Android imports, JVM-testable).
 */
public final class EdenPublicRoom {
    public static final String DEFAULT_API_URL = "https://api.ynet-fun.xyz/lobby";
    public static final int MAX_BODY_BYTES = 1024 * 1024;
    public static final int COMPAT_NET_VERSION = 1;

    public enum Sort {
        MOST_PLAYERS("most_players", "Most players"),
        LEAST_PLAYERS("least_players", "Least players"),
        NAME_ASC("name_asc", "A-Z"),
        NAME_DESC("name_desc", "Z-A");

        public final String key;
        public final String label;

        Sort(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public static Sort fromKey(String key) {
            if (key != null) {
                for (Sort s : values()) {
                    if (s.key.equals(key)) return s;
                }
            }
            return MOST_PLAYERS;
        }
    }

    public static final class Player {
        public final String nickname;
        public final String gameName;

        public Player(String nickname, String gameName) {
            this.nickname = cleanText(nickname);
            this.gameName = cleanText(gameName);
        }
    }

    public final String address;
    public final int port;
    public final String name;
    public final String description;
    public final boolean hasPassword;
    public final int maxPlayers;
    public final int netVersion;
    public final long preferredGameId;
    public final String preferredGameName;
    public final List<Player> players;

    private EdenPublicRoom(
            String address, int port, String name, String description,
            boolean hasPassword, int maxPlayers, int netVersion,
            long preferredGameId, String preferredGameName, List<Player> players) {
        this.address = address;
        this.port = port;
        this.name = name;
        this.description = description;
        this.hasPassword = hasPassword;
        this.maxPlayers = maxPlayers;
        this.netVersion = netVersion;
        this.preferredGameId = preferredGameId;
        this.preferredGameName = preferredGameName;
        this.players = players;
    }

    /** Validates and builds a public room entry, returning null when host/port/slots/version are unusable. */
    public static EdenPublicRoom create(
            String address, int port, String name, String description,
            boolean hasPassword, int maxPlayers, int netVersion,
            long preferredGameId, String preferredGameName, List<Player> players) {
        String h = EdenRoomConfig.cleanHost(address);
        if (EdenRoomConfig.hostError(h) != null) return null;
        if (port < 1 || port > 65535) return null;
        if (maxPlayers < 1 || netVersion != COMPAT_NET_VERSION) return null;
        String safeName = cleanText(name);
        if (safeName.isEmpty()) safeName = h + ":" + port;
        List<Player> safePlayers = players == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(players));
        return new EdenPublicRoom(
                h, port, safeName, cleanText(description),
                hasPassword, maxPlayers, netVersion,
                preferredGameId, cleanText(preferredGameName), safePlayers);
    }

    public String countLabel() {
        return players.size() + "/" + maxPlayers;
    }

    public String subtitleDisplay() {
        if (!preferredGameName.isEmpty()) return preferredGameName;
        if (!description.isEmpty()) return description;
        return "Any game";
    }

    public boolean isFull() {
        return players.size() >= maxPlayers;
    }

    /** Deduplicates players' current game names (case-insensitive), sorted by count desc then A-Z. */
    public String activeGamesDisplay() {
        if (players.isEmpty()) return "";
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Player p : players) {
            String g = cleanText(p.gameName);
            if (g.isEmpty()) continue;
            String k = g.toLowerCase(Locale.ROOT);
            if (!labels.containsKey(k)) {
                labels.put(k, g);
                counts.put(k, 1);
            } else {
                counts.put(k, counts.get(k) + 1);
            }
        }
        if (labels.isEmpty()) return "";
        List<String> keys = new ArrayList<>(labels.keySet());
        keys.sort((a, b) -> {
            int cmp = Integer.compare(counts.get(b), counts.get(a));
            return cmp != 0 ? cmp : a.compareTo(b);
        });
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) sb.append(", ");
            String k = keys.get(i);
            int c = counts.get(k);
            sb.append(labels.get(k));
            if (c > 1) sb.append(" (").append(c).append(')');
        }
        return sb.toString();
    }

    /** Parses hex Switch title IDs into unsigned 64-bit longs, ignoring null, blank, invalid, and {@code 0}. */
    public static Set<Long> parseTitleIds(Collection<String> hexIds) {
        if (hexIds == null || hexIds.isEmpty()) return Collections.emptySet();
        Set<Long> out = new HashSet<>();
        for (String raw : hexIds) {
            if (raw == null) continue;
            String s = raw.trim();
            if (s.isEmpty()) continue;
            try {
                long id = Long.parseUnsignedLong(s, 16);
                if (id != 0L) out.add(id);
            } catch (NumberFormatException ignored) {}
        }
        return out.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(out);
    }

    /** Collapses newlines, tabs, and repeated whitespace from untrusted third-party room strings into single spaces. */
    public static String cleanText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        boolean inSpace = true;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c) || c < ' ') {
                if (!inSpace) {
                    sb.append(' ');
                    inSpace = true;
                }
            } else {
                sb.append(c);
                inSpace = false;
            }
        }
        int len = sb.length();
        if (len > 0 && sb.charAt(len - 1) == ' ') sb.setLength(len - 1);
        return sb.toString();
    }

    /** Normalizes a user-supplied lobby API URL or bare host to {@code https://...}; returns {@link #DEFAULT_API_URL} if blank. */
    public static String normalizeApiUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return DEFAULT_API_URL;
        if (!s.contains("://")) s = "https://" + s;
        if (s.regionMatches(true, 0, "https://", 0, 8)) {
            int q = s.indexOf('?', 8);
            if (q < 0) {
                int slash = s.indexOf('/', 8);
                if (slash < 0 || slash == s.length() - 1) {
                    if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
                    s = s + "/lobby";
                }
            }
        }
        return s;
    }

    /** Returns null if the normalized lobby URL is a valid {@code https://} URL, or a user-facing error message. */
    public static String urlError(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return null;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return "Lobby URL must not contain spaces.";
        }
        int schemeSep = s.indexOf("://");
        if (schemeSep >= 0) {
            String scheme = s.substring(0, schemeSep).toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme)) return "Lobby URL must start with https://";
        }
        String norm = normalizeApiUrl(s);
        try {
            URI u = new URI(norm);
            if (!"https".equalsIgnoreCase(u.getScheme())) return "Lobby URL must start with https://";
            String host = u.getHost();
            if (host == null || host.isEmpty()) return "Enter a valid lobby host or URL.";
            int port = u.getPort();
            if (port == 0 || port > 65535) return "Lobby URL port must be 1 to 65535.";
            return null;
        } catch (URISyntaxException e) {
            return "Enter a valid https:// lobby URL.";
        }
    }

    /** Client-side in-memory filtering and sorting of public rooms. */
    public static List<EdenPublicRoom> filter(
            List<EdenPublicRoom> rooms, String query,
            boolean openOnly, boolean notFullOnly,
            boolean myGamesOnly, Set<Long> installedTitleIds, Sort sort) {
        if (rooms == null || rooms.isEmpty()) return Collections.emptyList();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Set<Long> owned = installedTitleIds == null ? Collections.emptySet() : installedTitleIds;
        List<EdenPublicRoom> out = new ArrayList<>();
        for (EdenPublicRoom r : rooms) {
            if (openOnly && r.hasPassword) continue;
            if (notFullOnly && r.isFull()) continue;
            if (myGamesOnly && r.preferredGameId != 0L && !owned.contains(r.preferredGameId)) continue;
            if (!q.isEmpty() && !matches(r, q)) continue;
            out.add(r);
        }
        if (out.size() > 1) {
            out.sort(comparatorFor(sort != null ? sort : Sort.MOST_PLAYERS));
        }
        return out;
    }

    private static Comparator<EdenPublicRoom> comparatorFor(Sort sort) {
        return (a, b) -> {
            int cmp = 0;
            switch (sort) {
                case MOST_PLAYERS:
                    cmp = Integer.compare(b.players.size(), a.players.size());
                    break;
                case LEAST_PLAYERS:
                    cmp = Integer.compare(a.players.size(), b.players.size());
                    break;
                case NAME_ASC:
                    cmp = a.name.compareToIgnoreCase(b.name);
                    break;
                case NAME_DESC:
                    cmp = b.name.compareToIgnoreCase(a.name);
                    break;
            }
            if (cmp != 0) return cmp;
            cmp = a.name.compareToIgnoreCase(b.name);
            if (cmp != 0) return cmp;
            cmp = a.address.compareToIgnoreCase(b.address);
            if (cmp != 0) return cmp;
            return Integer.compare(a.port, b.port);
        };
    }

    private static boolean matches(EdenPublicRoom r, String q) {
        if (r.name.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (r.preferredGameName.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (r.description.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (r.address.toLowerCase(Locale.ROOT).contains(q)) return true;
        for (Player p : r.players) {
            if (p.nickname.toLowerCase(Locale.ROOT).contains(q)) return true;
            if (p.gameName.toLowerCase(Locale.ROOT).contains(q)) return true;
        }
        return false;
    }
}
