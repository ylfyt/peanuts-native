package dev.peanuts.eden;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Pure-Java Crockford Base32 room code encoder/decoder, {@code peanuts-eden://join} invite link parser,
 * strict clipboard paste extractor, and shared Direct Connect resolver (JVM-testable).
 *
 * <ul>
 *   <li><b>7 chars</b> for default port {@code 24872}: 32-bit IPv4 in 35 bits (top 3 bits zero; first char {@code 0-3}).</li>
 *   <li><b>10 chars</b> for custom port {@code 1..65535}: 48-bit {@code (ip << 16) | port} in 50 bits (top 2 bits zero; first char {@code 0-7}).</li>
 * </ul>
 */
public final class EdenRoomCode {
    private EdenRoomCode() {}

    public static final int DEFAULT_PORT = EdenRoomConfig.DEFAULT_PORT;
    public static final int MAX_INPUT_CHARS = 1024;
    static final String B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String LINK_PREFIX = "peanuts-eden://join";

    public static final class Endpoint {
        public final String host;
        public final int port;
        public final boolean fromCode;

        public Endpoint(String host, int port, boolean fromCode) {
            this.host = host;
            this.port = port;
            this.fromCode = fromCode;
        }
    }

    public static final class Resolved {
        public final Endpoint endpoint;
        public final String error;
        public final boolean portError;

        private Resolved(Endpoint endpoint, String error, boolean portError) {
            this.endpoint = endpoint;
            this.error = error;
            this.portError = portError;
        }

        static Resolved ok(Endpoint ep) {
            return new Resolved(ep, null, false);
        }

        static Resolved err(String msg, boolean portError) {
            return new Resolved(null, msg, portError);
        }

        public boolean isOk() {
            return endpoint != null;
        }
    }

    /** Encodes a usable unicast IPv4 and port into a 7-char (default port) or 10-char (custom port) room code, or null. */
    public static String encode(String ipv4, int port) {
        if (port < 1 || port > 65535) return null;
        Integer ip = parseUsableIpv4(ipv4);
        if (ip == null) return null;
        if (port == DEFAULT_PORT) {
            return b32(ip.intValue() & 0xFFFFFFFFL, 7);
        }
        long v = ((ip.intValue() & 0xFFFFFFFFL) << 16) | (port & 0xFFFFL);
        return b32(v, 10);
    }

    /** Formats a 7-char code as {@code XXXX-XXX} or a 10-char code as {@code XXXXX-XXXXX}. */
    public static String format(String code) {
        if (code == null) return "";
        String s = stripSpacesAndDashes(code.toUpperCase(Locale.ROOT));
        if (s.length() == 7) return s.substring(0, 4) + "-" + s.substring(4);
        if (s.length() == 10) return s.substring(0, 5) + "-" + s.substring(5);
        return code;
    }

    /** Strictly decodes a 7-char or 10-char Crockford Base32 room code, rejecting leading I/L/O and unusable IPv4s. */
    public static Endpoint decode(String raw) {
        if (raw == null || raw.length() > MAX_INPUT_CHARS) return null;
        String s = stripSpacesAndDashes(raw.toUpperCase(Locale.ROOT));
        int len = s.length();
        if (len != 7 && len != 10) return null;
        char first = s.charAt(0);
        // Reject I/L/O as the leading char so single-label words like "laptop1" or "livingroom" never decode.
        if (first == 'I' || first == 'L' || first == 'O') return null;
        long v = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == 'O') c = '0';
            else if (c == 'I' || c == 'L') c = '1';
            int idx = B32.indexOf(c);
            if (idx < 0) return null;
            v = (v << 5) | idx;
        }
        int ip;
        int port;
        if (len == 7) {
            if (v >= (1L << 32)) return null;
            ip = (int) v;
            port = DEFAULT_PORT;
        } else {
            if (v >= (1L << 48)) return null;
            ip = (int) (v >>> 16);
            port = (int) (v & 0xFFFFL);
            if (port < 1 || port > 65535) return null;
        }
        if (!isUsableIpv4(ip)) return null;
        return new Endpoint(formatIpv4(ip), port, true);
    }

    /** Builds a password-free {@code peanuts-eden://join} invite link for a usable IPv4 or dotted domain, or null. */
    public static String inviteLink(String host, int port) {
        if (host == null || port < 1 || port > 65535) return null;
        String code = encode(host, port);
        if (code != null) return LINK_PREFIX + "/" + code;
        String h = EdenRoomConfig.cleanHost(host);
        if (h.indexOf('.') >= 0 && EdenRoomConfig.hostError(h) == null) {
            return LINK_PREFIX + "?h=" + h + "&p=" + port;
        }
        return null;
    }

    /** Strictly parses {@code peanuts-eden://join/<CODE>} or {@code peanuts-eden://join?h=<host>&p=<port>}. */
    public static Endpoint parseInviteLink(String raw) {
        if (raw == null || raw.length() > MAX_INPUT_CHARS) return null;
        String s = trimTrailingPunct(raw.trim());
        if (s.length() < LINK_PREFIX.length() || !hasPrefixIgnoreCase(s, LINK_PREFIX)) return null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= ' ' || c == 0x7F) return null;
        }
        String rest = s.substring(LINK_PREFIX.length());
        int hash = rest.indexOf('#');
        if (hash >= 0) rest = rest.substring(0, hash);
        if (rest.isEmpty() || "/".equals(rest)) return null;
        if (rest.charAt(0) == '/' && rest.indexOf('?') < 0) {
            String path = rest.substring(1);
            if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            if (path.isEmpty() || path.indexOf('/') >= 0) return null;
            return decode(path);
        }
        String query;
        if (rest.charAt(0) == '?') {
            query = rest.substring(1);
        } else if (rest.startsWith("/?")) {
            query = rest.substring(2);
        } else {
            return null;
        }
        return parseInviteQuery(query);
    }

    /**
     * Strict clipboard parser: extracts an embedded {@code peanuts-eden://join} link from share text,
     * or matches a trimmed 7/10-char room code, {@code ip:port}/{@code domain:port}, or dotted host/IP.
     * Single-label words and oversized inputs (> {@link #MAX_INPUT_CHARS}) return null.
     */
    public static Endpoint parsePaste(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_INPUT_CHARS) return null;
        int limit = raw.length() - LINK_PREFIX.length();
        for (int idx = 0; idx <= limit; idx++) {
            if (!raw.regionMatches(true, idx, LINK_PREFIX, 0, LINK_PREFIX.length())) continue;
            int end = idx;
            while (end < raw.length()) {
                char c = raw.charAt(end);
                if (c <= ' ' || c == '"' || c == '\'' || c == '<' || c == '>') break;
                end++;
            }
            Endpoint ep = parseInviteLink(raw.substring(idx, end));
            if (ep != null) return ep;
            idx = end;
        }

        String t = trimTrailingPunct(raw.trim());
        if (t.isEmpty() || containsControlOrSpace(t)) return null;
        Endpoint hp = parseHostPort(t, true);
        if (hp != null) return hp;
        Endpoint code = decode(t);
        if (code != null) return code;
        if (t.indexOf('.') >= 0 && EdenRoomConfig.hostError(t) == null) {
            return new Endpoint(t, DEFAULT_PORT, false);
        }
        return null;
    }

    /**
     * Shared resolver for Direct Connect preview, Ping, and Connect.
     * Splits {@code host:port} / invite links only when called (never mid-keystroke), never re-decodes a host
     * split from {@code host:port}, and overrides an embedded/code port only when {@code portEditedByUser} is true.
     */
    public static Resolved resolveDirectConnect(String rawHost, String rawPort, boolean portEditedByUser) {
        if (rawHost == null) return Resolved.err("Enter a host IP, domain, or room code.", false);
        if (rawHost.length() > MAX_INPUT_CHARS) return Resolved.err("Host input is too long.", false);
        String h = rawHost.trim();
        if (h.isEmpty()) return Resolved.err("Enter a host IP, domain, or room code.", false);

        Endpoint base = null;
        if (hasPrefixIgnoreCase(h, "peanuts-eden://")) {
            base = parseInviteLink(h);
            if (base == null) return Resolved.err("Enter a valid peanuts-eden://join invite link.", false);
        } else {
            int colon = h.indexOf(':');
            if (colon >= 0 && h.indexOf(':', colon + 1) < 0 && !h.contains("://") && h.indexOf('/') < 0) {
                String hostPart = h.substring(0, colon).trim();
                String portPart = h.substring(colon + 1).trim();
                String hErr = EdenRoomConfig.hostError(hostPart);
                if (hErr != null) return Resolved.err(hErr, false);
                int parsedPort = parseStrictPort(portPart);
                if (parsedPort < 0) return Resolved.err("Enter a port between 1 and 65535.", false);
                base = new Endpoint(hostPart, parsedPort, false);
            } else if (h.indexOf('.') < 0 && !h.equalsIgnoreCase("localhost")) {
                base = decode(h);
                if (base == null) return Resolved.err("Enter a valid IP, dotted domain, or 7/10-char room code.", false);
            } else {
                String hErr = EdenRoomConfig.hostError(h);
                if (hErr != null) return Resolved.err(hErr, false);
                String pErr = EdenRoomConfig.portError(rawPort);
                if (pErr != null) return Resolved.err(pErr, true);
                return Resolved.ok(new Endpoint(h, EdenRoomConfig.parsePort(rawPort), false));
            }
        }

        if (portEditedByUser) {
            String pErr = EdenRoomConfig.portError(rawPort);
            if (pErr != null) return Resolved.err(pErr, true);
            return Resolved.ok(new Endpoint(base.host, EdenRoomConfig.parsePort(rawPort), base.fromCode));
        }
        return Resolved.ok(base);
    }

    private static Endpoint parseInviteQuery(String query) {
        if (query.isEmpty()) return null;
        String host = null;
        Integer port = null;
        String[] pairs = query.split("&", -1);
        for (String pair : pairs) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (eq <= 0) return null;
            String k = pair.substring(0, eq).toLowerCase(Locale.ROOT);
            String v = percentDecode(pair.substring(eq + 1));
            if (v == null) return null;
            if ("h".equals(k)) {
                if (host != null) return null;
                host = v.trim();
            } else if ("p".equals(k)) {
                if (port != null) return null;
                int p = parseStrictPort(v.trim());
                if (p < 0) return null;
                port = p;
            }
        }
        if (host == null || host.indexOf('.') < 0 || EdenRoomConfig.hostError(host) != null) return null;
        return new Endpoint(host, port != null ? port.intValue() : DEFAULT_PORT, false);
    }

    private static Endpoint parseHostPort(String s, boolean requireDot) {
        int colon = s.indexOf(':');
        if (colon <= 0 || colon == s.length() - 1) return null;
        if (s.indexOf(':', colon + 1) >= 0 || s.contains("://") || s.indexOf('/') >= 0) return null;
        String hostPart = s.substring(0, colon);
        String portPart = s.substring(colon + 1);
        if (requireDot && hostPart.indexOf('.') < 0) return null;
        if (EdenRoomConfig.hostError(hostPart) != null) return null;
        int port = parseStrictPort(portPart);
        if (port < 0) return null;
        return new Endpoint(hostPart, port, false);
    }

    private static int parseStrictPort(String s) {
        if (s == null || s.isEmpty() || s.length() > 5) return -1;
        int v = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1;
            v = v * 10 + (c - '0');
        }
        return (v >= 1 && v <= 65535) ? v : -1;
    }

    private static Integer parseUsableIpv4(String s) {
        if (s == null) return null;
        String[] parts = s.trim().split("\\.", -1);
        if (parts.length != 4) return null;
        int ip = 0;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return null;
            int o = 0;
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c < '0' || c > '9') return null;
                o = o * 10 + (c - '0');
            }
            if (o > 255) return null;
            ip = (ip << 8) | o;
        }
        return isUsableIpv4(ip) ? ip : null;
    }

    private static boolean isUsableIpv4(int ip) {
        int first = (ip >>> 24) & 0xFF;
        return first != 0 && first != 127 && first < 224;
    }

    private static String formatIpv4(int ip) {
        return ((ip >>> 24) & 0xFF) + "."
                + ((ip >>> 16) & 0xFF) + "."
                + ((ip >>> 8) & 0xFF) + "."
                + (ip & 0xFF);
    }

    private static String b32(long v, int n) {
        char[] out = new char[n];
        for (int i = n - 1; i >= 0; i--, v >>>= 5) {
            out[i] = B32.charAt((int) (v & 31L));
        }
        return new String(out);
    }

    private static String stripSpacesAndDashes(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '-') sb.append(c);
        }
        return sb.toString();
    }

    private static String trimTrailingPunct(String s) {
        int end = s.length();
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == '.' || c == ',' || c == ')' || c == ';' || c == '!' || c == '?' || c == ']' || c == '>' || c == '"' || c == '\'') {
                end--;
            } else {
                break;
            }
        }
        return s.substring(0, end);
    }

    private static boolean containsControlOrSpace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= ' ' || c == 0x7F) return true;
        }
        return false;
    }

    private static boolean hasPrefixIgnoreCase(String s, String prefix) {
        return s.length() >= prefix.length() && s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static String percentDecode(String s) {
        if (s.indexOf('%') < 0) return s;
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 >= s.length()) return null;
                int hi = hexDigit(s.charAt(i + 1));
                int lo = hexDigit(s.charAt(i + 2));
                if (hi < 0 || lo < 0) return null;
                out.write((hi << 4) | lo);
                i += 2;
            } else if (c < 0x80) {
                out.write(c);
            } else {
                byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                out.write(b, 0, b.length);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }
}
