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

    // Messenger IPC between :game (GameActivity) and this service (main process)
    public static final int MSG_REGISTER = 1;
    public static final int MSG_STATUS = 2;

    public interface Listener {
        void onLobbyState(EdenLobbyState state);
    }

    private static final CopyOnWriteArraySet<Listener> LISTENERS = new CopyOnWriteArraySet<>();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static volatile EdenLobbyState currentState = EdenLobbyState.off();

    private final List<Messenger> gameClients = new ArrayList<>();
    private boolean inited;
    private boolean destroyed;
    private boolean pendingConnect;
    private int opGen;

    private final Messenger serviceMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            if (msg.what == MSG_REGISTER) {
                if (msg.replyTo != null && !gameClients.contains(msg.replyTo)) {
                    gameClients.add(msg.replyTo);
                }
                Bundle b = msg.getData();
                String gname = b != null ? b.getString("game_name", "") : "";
                long tid = b != null ? b.getLong("title_id", 0L) : 0L;
                if (inited) EdenLobbyNative.setGame(gname, tid);
                pushToClient(msg.replyTo, currentState);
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

    public static void connect(Context c, String host, int port, String nick, String pass) {
        Intent i = new Intent(c, EdenRoomService.class)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_NICK, nick)
                .putExtra(EXTRA_PASS, pass);
        try {
            c.startService(i);
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot start EdenRoomService: " + e);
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
        EdenRoom.setLiveIpc(this, null);
        currentState = EdenLobbyState.off();
        dispatchState(currentState);
        if (inited) IO.execute(EdenLobbyNative::disconnect);
        stopSelf();
    }

    private void refreshState() {
        if (destroyed || pendingConnect) return;
        EdenLobbyState next = inited ? EdenLobbyState.parse(EdenLobbyNative.snapshot()) : EdenLobbyState.off();
        currentState = next;
        if (next.isSessionOpen()) {
            EdenRoom.setLiveIpc(this, EdenRoom.ipcSocketName(this));
        } else {
            EdenRoom.setLiveIpc(this, null);
            if (next.state == EdenLobbyState.OFF || next.state == EdenLobbyState.FAILED) {
                stopSelf();
            }
        }
        dispatchState(next);
    }

    private void dispatchState(EdenLobbyState s) {
        for (Listener l : LISTENERS) l.onLobbyState(s);
        for (int i = gameClients.size() - 1; i >= 0; i--) {
            if (!pushToClient(gameClients.get(i), s)) gameClients.remove(i);
        }
    }

    private static boolean pushToClient(Messenger client, EdenLobbyState s) {
        if (client == null) return false;
        Message m = Message.obtain(null, MSG_STATUS, s.state, s.slots);
        Bundle b = new Bundle();
        b.putString("room", s.roomHudText());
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
            String ipc = EdenRoom.ipcSocketName(this);
            currentState = new EdenLobbyState(EdenLobbyState.CONNECTING, 0, "", "", currentState.version + 1,
                    host + ":" + port, nick, "", Collections.emptyList(), Collections.emptyList());
            EdenRoom.setLiveIpc(this, ipc);
            dispatchState(currentState);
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
        if (inited) EdenLobbyNative.setGame("", 0L);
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
