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
}
