package dev.peanuts.eden;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * In-app service owning the single Eden Room ENet connection, chat/member state, and local {@code AF_UNIX} relay for {@code :game}.
 * Starts on Connect, stays alive while bound to {@code GameActivity} during gameplay, and disconnects/stops automatically when the app is closed.
 */
public final class EdenRoomService extends Service {
    private static final String TAG = "peanuts-eden";

    static final String ACTION_CONNECT = "dev.peanuts.eden.CONNECT";
    static final String ACTION_DISCONNECT = "dev.peanuts.eden.DISCONNECT";
    static final String EXTRA_HOST = "host";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_NICK = "nick";
    static final String EXTRA_PASS = "pass";
    static final String EXTRA_PUBLIC = "is_public";

    // Messenger IPC between :game (GameActivity) and this service (main process)
    public static final int MSG_REGISTER = 1;
    public static final int MSG_STATUS = 2;
    public static final int MSG_WATCH = 3;
    public static final int MSG_SET_GAME = 4;
    public static final int MSG_SEND_CHAT = 5;
    public static final int MSG_DISCONNECT = 6;

    public interface Listener {
        void onLobbyState(EdenLobbyState state);
    }

    private static final CopyOnWriteArraySet<Listener> LISTENERS = new CopyOnWriteArraySet<>();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static volatile EdenLobbyState currentState = EdenLobbyState.off();
    private static volatile String currentRaw = "";

    private final List<Messenger> gameClients = new ArrayList<>();
    private final List<Messenger> watchedClients = new ArrayList<>();
    private boolean inited;
    private boolean destroyed;
    private boolean pendingConnect;
    private int opGen;
    private String activeHost = "";
    private int activePort;
    private String activePass = "";
    private boolean activePublic;
    private boolean recentWritten;
    private String recentRoomName = "";

    private final Messenger serviceMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            Bundle b = msg.getData();
            switch (msg.what) {
                case MSG_REGISTER:
                    if (msg.replyTo != null && !gameClients.contains(msg.replyTo)) gameClients.add(msg.replyTo);
                    if (inited && b != null) {
                        EdenLobbyNative.setGame(b.getString("game_name", ""), b.getLong("title_id", 0L), b.getString("game_version", ""));
                    }
                    pushToClient(msg.replyTo, currentState, currentRaw, watchedClients.contains(msg.replyTo));
                    break;
                case MSG_WATCH:
                    if (msg.replyTo == null) break;
                    if (msg.arg1 != 0) {
                        if (!watchedClients.contains(msg.replyTo)) watchedClients.add(msg.replyTo);
                        pushToClient(msg.replyTo, currentState, currentRaw, true);
                    } else {
                        watchedClients.remove(msg.replyTo);
                    }
                    break;
                case MSG_SET_GAME:
                    if (inited && b != null) {
                        EdenLobbyNative.setGame(b.getString("game_name", ""), b.getLong("title_id", 0L), b.getString("game_version", ""));
                    }
                    break;
                case MSG_SEND_CHAT:
                    if (inited && b != null) {
                        String text = b.getString("text", "");
                        if (!text.isEmpty()) sendChat(text);
                    }
                    break;
                case MSG_DISCONNECT:
                    stopAll();
                    break;
                default:
                    break;
            }
        }
    });

    public static EdenLobbyState current() {
        return currentState;
    }

    public static void addListener(Listener l) {
        if (l != null) {
            LISTENERS.add(l);
            l.onLobbyState(currentState);
        }
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    public static boolean connect(Context c, String host, int port, String nick, String pass, boolean isPublic) {
        Intent i = new Intent(c, EdenRoomService.class)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_NICK, nick)
                .putExtra(EXTRA_PASS, pass)
                .putExtra(EXTRA_PUBLIC, isPublic);
        try {
            c.startService(i);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot start EdenRoomService: " + e);
            return false;
        }
    }

    public static void disconnect(Context c) {
        Intent i = new Intent(c, EdenRoomService.class).setAction(ACTION_DISCONNECT);
        try {
            c.startService(i);
        } catch (RuntimeException e) {
            IO.execute(EdenLobbyNative::disconnect);
        }
    }

    static void clearFailure() {
        if (currentState.state == EdenLobbyState.FAILED) {
            currentState = EdenLobbyState.off();
            for (Listener l : LISTENERS) l.onLobbyState(currentState);
        }
    }

    public static boolean sendChat(String text) {
        return EdenLobbyNative.sendChat(text) == 0;
    }

    private void ensureNative() {
        if (inited) return;
        EdenLobbyNative.init(ver -> UI.post(this::refreshState));
        inited = true;
    }

    private void stopAll() {
        opGen++;
        pendingConnect = false;
        activeHost = "";
        activePort = 0;
        activePass = "";
        activePublic = false;
        recentWritten = false;
        recentRoomName = "";
        EdenRoom.setLiveIpc(this, null);
        currentRaw = "";
        currentState = EdenLobbyState.off();
        dispatchState(currentState, currentRaw);
        if (inited) IO.execute(EdenLobbyNative::disconnect);
        stopSelf();
    }

    private void refreshState() {
        if (destroyed || pendingConnect) return;
        String raw = inited ? EdenLobbyNative.snapshot() : "";
        EdenLobbyState next = inited ? EdenLobbyState.parse(raw) : EdenLobbyState.off();
        currentRaw = raw;
        currentState = next;
        if (next.state == EdenLobbyState.CONNECTED && !activeHost.isEmpty()) {
            String rn = next.roomName != null ? next.roomName.trim() : "";
            if (!recentWritten || (!rn.isEmpty() && !rn.equals(recentRoomName))) {
                recentWritten = true;
                recentRoomName = rn;
                EdenRoom.recordRecent(this, activeHost, activePort, rn, activePass, activePublic);
            }
        }
        if (next.isSessionOpen()) {
            EdenRoom.setLiveIpc(this, EdenRoom.ipcSocketName(this));
        } else {
            EdenRoom.setLiveIpc(this, null);
            if (next.state == EdenLobbyState.OFF || next.state == EdenLobbyState.FAILED) {
                stopSelf();
            }
        }
        dispatchState(next, raw);
    }

    private void dispatchState(EdenLobbyState s, String raw) {
        for (Listener l : LISTENERS) l.onLobbyState(s);
        for (int i = gameClients.size() - 1; i >= 0; i--) {
            Messenger c = gameClients.get(i);
            if (!pushToClient(c, s, raw, watchedClients.contains(c))) {
                gameClients.remove(i);
                watchedClients.remove(c);
            }
        }
    }

    private static boolean pushToClient(Messenger client, EdenLobbyState s, String raw, boolean includeSnapshot) {
        if (client == null) return false;
        Message m = Message.obtain(null, MSG_STATUS, s.state, s.slots);
        Bundle b = new Bundle();
        b.putString("room", s.roomHudText());
        if (includeSnapshot) b.putString("snapshot", raw != null ? raw : "");
        m.setData(b);
        try {
            client.send(m);
            return true;
        } catch (RemoteException e) {
            return false;
        }
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String action = i != null ? i.getAction() : null;
        if (ACTION_DISCONNECT.equals(action)) {
            stopAll();
            return START_NOT_STICKY;
        }
        if (ACTION_CONNECT.equals(action)) {
            ensureNative();
            final int gen = ++opGen;
            pendingConnect = true;
            String host = i.getStringExtra(EXTRA_HOST);
            int port = i.getIntExtra(EXTRA_PORT, EdenRoomConfig.DEFAULT_PORT);
            String nick = i.getStringExtra(EXTRA_NICK);
            String pass = i.getStringExtra(EXTRA_PASS);
            activeHost = host != null ? host : "";
            activePort = port;
            activePass = pass != null ? pass : "";
            activePublic = i.getBooleanExtra(EXTRA_PUBLIC, false);
            recentWritten = false;
            recentRoomName = "";
            String ipc = EdenRoom.ipcSocketName(this);
            currentRaw = "";
            currentState = new EdenLobbyState(EdenLobbyState.CONNECTING, 0, "", "", currentState.version + 1,
                    host + ":" + port, nick, "", Collections.emptyList(), Collections.emptyList());
            EdenRoom.setLiveIpc(this, ipc);
            dispatchState(currentState, currentRaw);
            IO.execute(() -> {
                int r = EdenLobbyNative.connect(host, port, nick, pass, ipc);
                UI.post(() -> {
                    if (destroyed || gen != opGen) return;
                    pendingConnect = false;
                    if (r != 0) stopAll();
                    else refreshState();
                });
            });
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent i) {
        return serviceMessenger.getBinder();
    }

    @Override public boolean onUnbind(Intent i) {
        gameClients.clear();
        watchedClients.clear();
        if (inited) EdenLobbyNative.setGame("", 0L, "");
        return true;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        stopAll();
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        destroyed = true;
        EdenRoom.setLiveIpc(this, null);
        if (inited && currentState.isSessionOpen()) {
            currentState = EdenLobbyState.off();
            IO.execute(EdenLobbyNative::disconnect);
        }
        super.onDestroy();
    }
}
