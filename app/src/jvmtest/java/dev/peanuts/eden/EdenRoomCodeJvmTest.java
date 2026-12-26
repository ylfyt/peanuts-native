package dev.peanuts.eden;

/** Pure-JVM self-check for {@link EdenRoomCode}. */
public final class EdenRoomCodeJvmTest {
    private static void check(boolean cond, String what) {
        if (!cond) throw new AssertionError("failed: " + what);
    }

    public static void main(String[] args) {
        // 7-char default port round-trips across LAN, VPN/Tailscale, and public IPv4
        String[] ips = {"192.168.1.50", "10.0.0.1", "172.16.5.9", "100.64.12.34", "203.0.113.7", "223.255.255.254"};
        for (String ip : ips) {
            String c7 = EdenRoomCode.encode(ip, EdenRoomCode.DEFAULT_PORT);
            check(c7 != null && c7.length() == 7, "7-char length for " + ip + ": " + c7);
            check(c7.charAt(0) >= '0' && c7.charAt(0) <= '3', "7-char leading char 0-3: " + c7);
            EdenRoomCode.Endpoint d7 = EdenRoomCode.decode(c7);
            check(d7 != null && ip.equals(d7.host) && d7.port == EdenRoomCode.DEFAULT_PORT && d7.fromCode, "7-char decode " + ip);
            String fmt7 = EdenRoomCode.format(c7);
            check(fmt7.length() == 8 && fmt7.charAt(4) == '-', "7-char format: " + fmt7);
            EdenRoomCode.Endpoint df = EdenRoomCode.decode(fmt7.toLowerCase());
            check(df != null && ip.equals(df.host) && df.port == EdenRoomCode.DEFAULT_PORT, "lowercase hyphenated decode");

            String c10 = EdenRoomCode.encode(ip, 25000);
            check(c10 != null && c10.length() == 10, "10-char length for " + ip + ": " + c10);
            check(c10.charAt(0) >= '0' && c10.charAt(0) <= '7', "10-char leading char 0-7: " + c10);
            EdenRoomCode.Endpoint d10 = EdenRoomCode.decode(c10);
            check(d10 != null && ip.equals(d10.host) && d10.port == 25000 && d10.fromCode, "10-char decode " + ip);
            String fmt10 = EdenRoomCode.format(c10);
            check(fmt10.length() == 11 && fmt10.charAt(5) == '-', "10-char format: " + fmt10);
            EdenRoomCode.Endpoint df10 = EdenRoomCode.decode(" " + fmt10.toLowerCase() + " ");
            check(df10 != null && ip.equals(df10.host) && df10.port == 25000, "10-char spaced lowercase decode");
        }

        // Reject unusable IPv4s, invalid ports, wrong lengths, symbols, and leading I/L/O
        check(EdenRoomCode.encode("0.0.0.0", 24872) == null, "encode 0.0.0.0");
        check(EdenRoomCode.encode("127.0.0.1", 24872) == null, "encode loopback");
        check(EdenRoomCode.encode("224.0.0.1", 24872) == null, "encode multicast");
        check(EdenRoomCode.encode("255.255.255.255", 24872) == null, "encode broadcast");
        check(EdenRoomCode.encode("192.168.1.50", 0) == null, "encode port 0");
        check(EdenRoomCode.encode("192.168.1.50", 65536) == null, "encode port 65536");
        check(EdenRoomCode.decode("laptop1") == null, "leading L rejected (laptop1)");
        check(EdenRoomCode.decode("livingroom") == null, "leading L rejected (livingroom)");
        check(EdenRoomCode.decode("office1") == null, "leading O rejected");
        check(EdenRoomCode.decode("island1") == null, "leading I rejected");
        check(EdenRoomCode.decode("123456") == null, "6-char rejected");
        check(EdenRoomCode.decode("12345678") == null, "8-char rejected");
        check(EdenRoomCode.decode("123456789") == null, "9-char rejected");
        check(EdenRoomCode.decode("12345678901") == null, "11-char rejected");
        check(EdenRoomCode.decode("302G_01") == null, "symbol rejected");
        check(EdenRoomCode.decode("ZZZZZZZ") == null, "top bits overflow 7-char");
        check(EdenRoomCode.decode("ZZZZZZZZZZ") == null, "top bits overflow 10-char");

        // Crockford O/I/L normalization works inside non-leading positions
        String c = EdenRoomCode.encode("192.168.1.1", 24872);
        EdenRoomCode.Endpoint norm = EdenRoomCode.decode(c.replace('0', 'O').replace('1', 'i'));
        check(norm != null && "192.168.1.1".equals(norm.host), "non-leading O/I normalization");

        // Multi-line Share message paste parsing (WhatsApp format, reversed order, padding, legacy IP:Port:, fallbacks)
        String fmtC = EdenRoomCode.format(c);
        EdenRoomCode.Endpoint pShare = EdenRoomCode.parsePaste(
                "Join Mario Room on Peanuts Eden\nRoom Code: " + fmtC + "\nIP: 192.168.1.99:25000");
        check(pShare != null && pShare.fromCode && "192.168.1.1".equals(pShare.host) && pShare.port == 24872,
                "share message prefers Room Code");

        EdenRoomCode.Endpoint pReversed = EdenRoomCode.parsePaste(
                "IP: 192.168.1.99:25000\nRoom Code: " + fmtC);
        check(pReversed != null && pReversed.fromCode && "192.168.1.1".equals(pReversed.host) && pReversed.port == 24872,
                "reversed order still prefers Room Code");

        EdenRoomCode.Endpoint pPadded = EdenRoomCode.parsePaste(
                "Join Room\nIP   : 192.168.1.5:24872");
        check(pPadded != null && !pPadded.fromCode && "192.168.1.5".equals(pPadded.host) && pPadded.port == 24872,
                "padded spaces before colon in IP line");

        EdenRoomCode.Endpoint pLegacyLabel = EdenRoomCode.parsePaste(
                "Join Room\nIP:Port: 192.168.1.5:25555");
        check(pLegacyLabel != null && !pLegacyLabel.fromCode && "192.168.1.5".equals(pLegacyLabel.host) && pLegacyLabel.port == 25555,
                "legacy IP:Port: label parses");

        EdenRoomCode.Endpoint pFallback = EdenRoomCode.parsePaste(
                "Room Code: laptop1\nIP: 100.64.1.2:25000");
        check(pFallback != null && !pFallback.fromCode && "100.64.1.2".equals(pFallback.host) && pFallback.port == 25000,
                "invalid Room Code falls back to valid IP");

        check(EdenRoomCode.parsePaste("IP: laptop1") == null, "single-label IP line rejected");
        check(EdenRoomCode.parsePaste("peanuts-eden://join/" + c) == null, "invite link rejected by parsePaste");
        check(!EdenRoomCode.resolveDirectConnect("peanuts-eden://join/" + c, "24872", false).isOk(),
                "invite link rejected by resolveDirectConnect");

        EdenRoomCode.Endpoint pCode = EdenRoomCode.parsePaste("  " + fmtC + "  ");
        check(pCode != null && pCode.fromCode && "192.168.1.1".equals(pCode.host), "paste formatted code");
        EdenRoomCode.Endpoint pHp = EdenRoomCode.parsePaste("100.64.1.2:25555,");
        check(pHp != null && !pHp.fromCode && "100.64.1.2".equals(pHp.host) && pHp.port == 25555, "paste ip:port with trailing comma");
        EdenRoomCode.Endpoint pDom = EdenRoomCode.parsePaste("play.example.com");
        check(pDom != null && !pDom.fromCode && "play.example.com".equals(pDom.host) && pDom.port == 24872, "paste dotted domain");

        // Reject random words, single-label hosts, and >1 KB hostile inputs
        check(EdenRoomCode.parsePaste("hello") == null, "reject plain word");
        check(EdenRoomCode.parsePaste("laptop1") == null, "reject laptop1 paste");
        check(EdenRoomCode.parsePaste("livingroom") == null, "reject livingroom paste");
        check(EdenRoomCode.parsePaste("https://example.com") == null, "reject https paste");
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < EdenRoomCode.MAX_INPUT_CHARS + 50; i++) huge.append('a');
        check(EdenRoomCode.parsePaste(huge.toString()) == null, "reject >1 KB paste");

        // Shared resolver precedence: stale saved port vs manual edit, and no re-decode of host:port
        String code10 = EdenRoomCode.encode("100.64.1.2", 26000);
        EdenRoomCode.Resolved rStale = EdenRoomCode.resolveDirectConnect(code10, "25000", false);
        check(rStale.isOk() && "100.64.1.2".equals(rStale.endpoint.host) && rStale.endpoint.port == 26000, "portEdited=false ignores stale custom port");

        EdenRoomCode.Resolved rManual = EdenRoomCode.resolveDirectConnect(code10, "27777", true);
        check(rManual.isOk() && "100.64.1.2".equals(rManual.endpoint.host) && rManual.endpoint.port == 27777, "portEdited=true overrides 10-char code port");

        EdenRoomCode.Resolved rManualBad = EdenRoomCode.resolveDirectConnect(code10, "99999", true);
        check(!rManualBad.isOk() && rManualBad.portError, "portEdited=true reports invalid port");

        EdenRoomCode.Resolved rHpStale = EdenRoomCode.resolveDirectConnect("192.168.1.50:26000", "25000", false);
        check(rHpStale.isOk() && "192.168.1.50".equals(rHpStale.endpoint.host) && rHpStale.endpoint.port == 26000, "host:port ignores stale port");

        EdenRoomCode.Resolved rNoRedecode = EdenRoomCode.resolveDirectConnect("1234567:25000", "24872", false);
        check(!rNoRedecode.isOk(), "1234567:25000 must not re-decode as room code");

        EdenRoomCode.Resolved rBadHostPort = EdenRoomCode.resolveDirectConnect("192.168.1.50:99999", "24872", false);
        check(!rBadHostPort.isOk() && !rBadHostPort.portError, "bad :port in host field blames host field");

        EdenRoomCode.Resolved rSingle = EdenRoomCode.resolveDirectConnect("laptop1", "24872", false);
        check(!rSingle.isOk(), "resolver rejects laptop1");

        EdenRoomCode.Resolved rLocal = EdenRoomCode.resolveDirectConnect("localhost", "25000", false);
        check(rLocal.isOk() && "localhost".equals(rLocal.endpoint.host) && rLocal.endpoint.port == 25000, "resolver allows localhost");

        System.out.println("ok");
    }
}
