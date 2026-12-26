package dev.peanuts.eden;

import java.util.Locale;

/**
 * Pure-Java Crockford Base32 room code encoder/decoder, strict clipboard paste extractor
 * (single values and multi-line Share text), and shared Direct Connect resolver (JVM-testable).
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

    /**
     * Strict clipboard parser: matches a single 7/10-char room code, {@code ip:port}/{@code domain:port},
     * or dotted host/IP, or scans multi-line Share text for labeled {@code Room Code:} and {@code IP:}
     * (or legacy {@code IP:Port:}) lines, preferring Room Code when both are valid.
     * Single-label words and oversized inputs (> {@link #MAX_INPUT_CHARS}) return null.
     */
    public static Endpoint parsePaste(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_INPUT_CHARS) return null;
        String trimmed = trimTrailingPunct(raw.trim());
        Endpoint single = parseDottedEndpoint(trimmed);
        if (single == null && !trimmed.isEmpty() && !containsControlOrSpace(trimmed)) single = decode(trimmed);
        if (single != null) return single;

        Endpoint codeEp = null;
        Endpoint ipEp = null;
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (codeEp == null) {
                String val = valueAfterLabel(t, "room code");
                if (val != null) {
                    Endpoint ep = decode(trimTrailingPunct(val));
                    if (ep != null) codeEp = ep;
                    continue;
                }
            }
            if (ipEp == null) {
                // Check "ip:port" before "ip" so legacy "IP:Port: 192.168.1.5:24872" does not split at the first colon.
                String val = valueAfterLabel(t, "ip:port");
                if (val == null) val = valueAfterLabel(t, "ip");
                if (val != null) {
                    Endpoint ep = parseDottedEndpoint(trimTrailingPunct(val));
                    if (ep != null) ipEp = ep;
                }
            }
        }
        return codeEp != null ? codeEp : ipEp;
    }

    private static Endpoint parseDottedEndpoint(String t) {
        if (t.isEmpty() || containsControlOrSpace(t)) return null;
        Endpoint hp = parseHostPort(t, true);
        if (hp != null) return hp;
        if (t.indexOf('.') >= 0 && EdenRoomConfig.hostError(t) == null) {
            return new Endpoint(t, DEFAULT_PORT, false);
        }
        return null;
    }

    private static String valueAfterLabel(String trimmedLine, String label) {
        int n = label.length();
        if (trimmedLine.length() <= n || !trimmedLine.regionMatches(true, 0, label, 0, n)) return null;
        int i = n;
        while (i < trimmedLine.length() && (trimmedLine.charAt(i) == ' ' || trimmedLine.charAt(i) == '\t')) i++;
        if (i >= trimmedLine.length() || trimmedLine.charAt(i) != ':') return null;
        return trimmedLine.substring(i + 1).trim();
    }

    /**
     * Shared resolver for Direct Connect preview, Ping, and Connect.
     * Splits {@code host:port} only when called (never mid-keystroke), never re-decodes a host
     * split from {@code host:port}, and overrides an embedded/code port only when {@code portEditedByUser} is true.
     */
    public static Resolved resolveDirectConnect(String rawHost, String rawPort, boolean portEditedByUser) {
        if (rawHost == null) return Resolved.err("Enter a host IP, domain, or room code.", false);
        if (rawHost.length() > MAX_INPUT_CHARS) return Resolved.err("Host input is too long.", false);
        String h = rawHost.trim();
        if (h.isEmpty()) return Resolved.err("Enter a host IP, domain, or room code.", false);

        Endpoint base;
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

        if (portEditedByUser) {
            String pErr = EdenRoomConfig.portError(rawPort);
            if (pErr != null) return Resolved.err(pErr, true);
            return Resolved.ok(new Endpoint(base.host, EdenRoomConfig.parsePort(rawPort), base.fromCode));
        }
        return Resolved.ok(base);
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
}
