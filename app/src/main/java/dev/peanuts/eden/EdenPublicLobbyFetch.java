package dev.peanuts.eden;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import dev.peanuts.ctl.Json;

/**
 * On-demand HTTPS client + defensive pure-Java JSON parser for Eden's public lobby endpoint (JVM-testable).
 */
final class EdenPublicLobbyFetch {
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_REDIRECTS = 3;

    private EdenPublicLobbyFetch() {}

    static List<EdenPublicRoom> fetch(String rawUrl) throws IOException {
        String err = EdenPublicRoom.urlError(rawUrl);
        if (err != null) throw new IOException(err);
        String url = EdenPublicRoom.normalizeApiUrl(rawUrl);
        String body = httpGetHttps(url);
        return parseJson(body);
    }

    private static String httpGetHttps(String startUrl) throws IOException {
        String cur = startUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL u = new URL(cur);
            if (!"https".equalsIgnoreCase(u.getProtocol())) {
                throw new IOException("Only https:// lobby URLs are allowed.");
            }
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            try {
                int code = c.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == 307 || code == 308) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) throw new IOException("Redirect without target.");
                    cur = new URL(u, loc).toString();
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IOException("Lobby server returned HTTP " + code + ".");
                }
                return readBounded(c.getInputStream(), EdenPublicRoom.MAX_BODY_BYTES);
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("Too many redirects from lobby server.");
    }

    private static String readBounded(InputStream in, int maxBytes) throws IOException {
        if (in == null) throw new IOException("Empty response from lobby server.");
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        try (InputStream src = in) {
            while ((n = src.read(buf)) >= 0) {
                if (n == 0) continue;
                total += n;
                if (total > maxBytes) throw new IOException("Lobby response too large (> 1 MB).");
                out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static List<EdenPublicRoom> parseJson(String body) throws IOException {
        if (body == null || body.trim().isEmpty()) {
            throw new IOException("Empty response from lobby server.");
        }
        Object parsed;
        try {
            parsed = Json.read(body);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid JSON from lobby server.");
        }
        if (!(parsed instanceof Map)) {
            throw new IOException("Unexpected response format (expected JSON object).");
        }
        Object roomsObj = ((Map<?, ?>) parsed).get("rooms");
        if (!(roomsObj instanceof List)) {
            throw new IOException("Unexpected response format (missing rooms list).");
        }
        List<?> rooms = (List<?>) roomsObj;
        List<EdenPublicRoom> out = new ArrayList<>(rooms.size());
        for (Object item : rooms) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> o = (Map<?, ?>) item;
            List<EdenPublicRoom.Player> players = Collections.emptyList();
            Object playersObj = o.get("players");
            if (playersObj instanceof List && !((List<?>) playersObj).isEmpty()) {
                List<?> pa = (List<?>) playersObj;
                players = new ArrayList<>(pa.size());
                for (Object pi : pa) {
                    if (!(pi instanceof Map)) continue;
                    Map<?, ?> po = (Map<?, ?>) pi;
                    players.add(new EdenPublicRoom.Player(
                            optStr(po, "nickname"),
                            optStr(po, "gameName")));
                }
            }
            EdenPublicRoom room = EdenPublicRoom.create(
                    optStr(o, "address"),
                    optInt(o, "port", -1),
                    optStr(o, "name"),
                    optStr(o, "description"),
                    optBool(o, "hasPassword", false),
                    optInt(o, "maxPlayers", 0),
                    optInt(o, "netVersion", 0),
                    optLong(o, "preferredGameId", 0L),
                    optStr(o, "preferredGameName"),
                    players);
            if (room != null) out.add(room);
        }
        return out;
    }

    private static String optStr(Map<?, ?> m, String key) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : "";
    }

    private static int optInt(Map<?, ?> m, String key, int def) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (NumberFormatException ignored) {}
        }
        return def;
    }

    private static long optLong(Map<?, ?> m, String key, long def) {
        Object v = m.get(key);
        if (v instanceof BigInteger) {
            BigInteger bi = (BigInteger) v;
            if (bi.signum() >= 0 && bi.bitLength() <= 64) return bi.longValue();
            return def;
        }
        if (v instanceof Integer || v instanceof Long) {
            long x = ((Number) v).longValue();
            return x >= 0 ? x : def;
        }
        if (v instanceof String) {
            try { return Long.parseUnsignedLong(((String) v).trim()); } catch (NumberFormatException ignored) {}
        }
        return def;
    }

    private static boolean optBool(Map<?, ?> m, String key, boolean def) {
        Object v = m.get(key);
        return v instanceof Boolean ? (Boolean) v : def;
    }
}
