package dev.peanuts.eden;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Immutable snapshot of live Eden Room lobby state parsed from {@code EdenLobbyNative.snapshot()} (pure Java, JVM-testable).
 */
public final class EdenLobbyState {
    public static final int OFF = 0;
    public static final int CONNECTING = 1;
    public static final int CONNECTED = 2;
    public static final int RECONNECTING = 3;
    public static final int FAILED = 4;

    public static final class Member {
        public final String nick;
        public final String fakeIp;
        public final String gameName;
        public final String gameIdHex;
        public final String gameVersion;

        public Member(String nick, String fakeIp, String gameName, String gameIdHex, String gameVersion) {
            this.nick = nick;
            this.fakeIp = fakeIp;
            this.gameName = gameName;
            this.gameIdHex = gameIdHex;
            this.gameVersion = gameVersion == null ? "" : gameVersion;
        }

        public String gameDisplay() {
            if (gameName.isEmpty()) return "In lobby";
            return gameVersion.isEmpty() ? gameName : gameName + " (" + gameVersion + ")";
        }
    }

    public static final class ChatItem {
        public final long id;
        public final boolean system;
        public final String sender;
        public final String text;
        public final long timestampSec;

        public ChatItem(long id, boolean system, String sender, String text, long timestampSec) {
            this.id = id;
            this.system = system;
            this.sender = sender;
            this.text = text;
            this.timestampSec = timestampSec;
        }

        public String timePrefix() {
            return timePrefix(TimeZone.getDefault());
        }

        public String timePrefix(TimeZone tz) {
            if (timestampSec <= 0) return "";
            Calendar cal = Calendar.getInstance(tz != null ? tz : TimeZone.getDefault());
            cal.setTimeInMillis(timestampSec * 1000L);
            return String.format(Locale.ROOT, "[%02d:%02d] ", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
        }
    }

    public final int state;
    public final int slots;
    public final String roomName;
    public final String error;
    public final long version;
    public final String address;
    public final String nick;
    public final String fakeIp;
    public final int rttMs;
    public final List<Member> members;
    public final List<ChatItem> chat;

    public EdenLobbyState(int state, int slots, String roomName, String error, long version,
                          String address, String nick, String fakeIp, int rttMs,
                          List<Member> members, List<ChatItem> chat) {
        this.state = state;
        this.slots = slots;
        this.roomName = roomName == null ? "" : roomName;
        this.error = error == null ? "" : error;
        this.version = version;
        this.address = address == null ? "" : address;
        this.nick = nick == null ? "" : nick;
        this.fakeIp = fakeIp == null ? "" : fakeIp;
        this.rttMs = normalizeRtt(rttMs);
        this.members = Collections.unmodifiableList(members);
        this.chat = Collections.unmodifiableList(chat);
    }

    public static EdenLobbyState off() {
        return new EdenLobbyState(OFF, 0, "", "", 0, "", "", "", -1, Collections.emptyList(), Collections.emptyList());
    }

    /** Returns {@code -1} (none), {@code 0} (<=50 ms green), {@code 1} (51-150 ms amber), or {@code 2} (>150 ms red). */
    public static int pingTier(int rttMs) {
        if (rttMs <= 0) return -1;
        if (rttMs <= 50) return 0;
        if (rttMs <= 150) return 1;
        return 2;
    }

    private static int normalizeRtt(int v) {
        return v > 0 ? v : -1;
    }

    public boolean isSessionOpen() {
        return state == CONNECTING || state == CONNECTED || state == RECONNECTING;
    }

    public String badgeLabel() {
        switch (state) {
            case CONNECTING:
                return "\u2026";
            case CONNECTED:
                return slots > 0 ? members.size() + "/" + slots : String.valueOf(members.size());
            case RECONNECTING:
                return "!";
            default:
                return "";
        }
    }

    public String roomHudText(boolean hosting) {
        switch (state) {
            case CONNECTED: {
                String base = slots > 0 ? members.size() + "/" + slots : String.valueOf(members.size());
                return (!hosting && rttMs > 0) ? base + " \u00b7 " + rttMs + "ms" : base;
            }
            case CONNECTING:
            case RECONNECTING:
                return "reconnecting";
            default:
                return "offline";
        }
    }

    public static EdenLobbyState parse(String raw) {
        if (raw == null || raw.isEmpty()) return off();
        int state = OFF, slots = 0, rttMs = -1;
        String roomName = "", error = "", address = "", nick = "", fakeIp = "";
        long version = 0;
        List<Member> members = new ArrayList<>();
        List<ChatItem> chat = new ArrayList<>();

        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\t", -1);
            if (p.length == 0) continue;
            switch (p[0]) {
                case "H":
                    if (p.length >= 6) {
                        state = parseInt(p[1], OFF);
                        slots = parseInt(p[2], 0);
                        roomName = p[3];
                        error = p[4];
                        version = parseLong(p[5], 0);
                        if (p.length >= 9) {
                            address = p[6];
                            nick = p[7];
                            fakeIp = p[8];
                        }
                        if (p.length >= 10) {
                            rttMs = normalizeRtt(parseInt(p[9], -1));
                        }
                    }
                    break;
                case "M":
                    if (p.length >= 5) members.add(new Member(p[1], p[2], p[3], p[4], p.length >= 6 ? p[5] : ""));
                    break;
                case "C":
                    if (p.length >= 5) chat.add(new ChatItem(parseLong(p[1], 0), "1".equals(p[2]), p[3], p[4], p.length >= 6 ? parseLong(p[5], 0) : 0));
                    break;
                default:
                    break;
            }
        }
        return new EdenLobbyState(state, slots, roomName, error, version, address, nick, fakeIp, rttMs, members, chat);
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return fallback; }
    }

    private static long parseLong(String s, long fallback) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return fallback; }
    }
}
