package dev.peanuts.eden;

/**
 * JNI bindings for the persistent Eden Room lobby client ({@code libnxeden.so}).
 */
final class EdenLobbyNative {
    static {
        System.loadLibrary("nxeden");
    }

    interface Listener {
        void onLobbyChanged(long version);
    }

    private EdenLobbyNative() {}

    static native void init(Listener listener);
    static native int connect(String host, int port, String nick, String pass, String ipcSocket);
    static native void disconnect();
    static native void setGame(String gameName, long titleId, String gameVersion);
    static native int sendChat(String text);
    static native String snapshot();
    static native void setPingGen(long gen);
    static native int ping(String host, int port, int timeoutMs, long gen);
    static native String hostStart(String roomName, int port, int slots, String pass);
    static native void hostStop();
    static native int hostKick(String nick);
    static native int hostBan(String nick);
    static native int hostUnban(String ipv4);
    static native void hostClearBans();
    static native String[] hostBanList();
}
