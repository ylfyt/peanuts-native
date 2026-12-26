package dev.peanuts.eden;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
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
 * In-app service owning the single Eden Room ENet connection, optional local host server, chat/member state,
 * and local {@code AF_UNIX} relay for {@code :game}.
 * Join mode stays zero-notification; Host mode shows a low-priority ongoing notification until the room closes.
 */
public final class EdenRoomService extends Service {
    private static final String TAG = "peanuts-eden";
    private static final String HOST_CHANNEL = "eden_host";
    private static final int HOST_NOTE_ID = 4201;

    static final String ACTION_CONNECT = "dev.peanuts.eden.CONNECT";
    static final String ACTION_HOST = "dev.peanuts.eden.HOST";
    static final String ACTION_REPOST_NOTE = "dev.peanuts.eden.REPOST_NOTE";
    static final String ACTION_DISCONNECT = "dev.peanuts.eden.DISCONNECT";
    static final String EXTRA_HOST = "host";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_NICK = "nick";
    static final String EXTRA_PASS = "pass";
    static final String EXTRA_PUBLIC = "is_public";
    static final String EXTRA_ROOM_NAME = "room_name";
    static final String EXTRA_SLOTS = "slots";

    // Messenger IPC between :game (GameActivity) and this service (main process)
    public static final int MSG_REGISTER = 1;
    public static final int MSG_STATUS = 2;
    public static final int MSG_WATCH = 3;
    public static final int MSG_SET_GAME = 4;
    public static final int MSG_SEND_CHAT = 5;
    public static final int MSG_DISCONNECT = 6;
    public static final int MSG_RECONNECT = 7;

    public interface Listener {
        void onLobbyState(EdenLobbyState state);
    }

    private static final CopyOnWriteArraySet<Listener> LISTENERS = new CopyOnWriteArraySet<>();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static volatile EdenLobbyState currentState = EdenLobbyState.off();
    private static volatile String currentRaw = "";
    private static volatile boolean hosting;

    private final List<Messenger> gameClients = new ArrayList<>();
    private final List<Messenger> watchedClients = new ArrayList<>();
    private boolean inited;
    private volatile boolean destroyed;
    private boolean pendingConnect;
    private boolean fgActive;
    private String lastNoteKey = "";
    private volatile int opGen;
    private String activeHost = "";
    private int activePort;
    private int activeSlots;
    private String activeNick = "";
    private String activePass = "";
    private boolean activePublic;
    private String lastLiveIpc;
    private boolean recentWritten;
    private String recentRoomName = "";

    private boolean canReconnectTarget() {
        return !hosting && !activeHost.isEmpty();
    }

    private void clearActiveTarget() {
        activeHost = "";
        activePort = 0;
        activeNick = "";
        activePass = "";
        activePublic = false;
    }

    private static String cleanField(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

    private static String headerSnapshot(EdenLobbyState s) {
        return "H\t" + s.state + "\t" + s.slots + "\t" + cleanField(s.roomName) + "\t" + cleanField(s.error)
                + "\t" + s.version + "\t" + cleanField(s.address) + "\t" + cleanField(s.nick)
                + "\t" + cleanField(s.fakeIp) + "\t" + s.rttMs + "\n";
    }

    private final Messenger serviceMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            Bundle b = msg.getData();
            switch (msg.what) {
                case MSG_REGISTER:
                    if (msg.replyTo != null && !gameClients.contains(msg.replyTo)) gameClients.add(msg.replyTo);
                    if (inited && b != null) {
                        EdenLobbyNative.setGame(b.getString("game_name", ""), b.getLong("title_id", 0L), b.getString("game_version", ""));
                    }
                    pushToClient(msg.replyTo, currentState, currentRaw, hosting, canReconnectTarget(), watchedClients.contains(msg.replyTo));
                    break;
                case MSG_WATCH:
                    if (msg.replyTo == null) break;
                    if (msg.arg1 != 0) {
                        if (!watchedClients.contains(msg.replyTo)) watchedClients.add(msg.replyTo);
                        pushToClient(msg.replyTo, currentState, currentRaw, hosting, canReconnectTarget(), true);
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
                    stopAll(false);
                    break;
                case MSG_RECONNECT:
                    if (pendingConnect || currentState.isSessionOpen() || !canReconnectTarget()) {
                        if (!currentState.isSessionOpen() && msg.replyTo != null) {
                            pushToClient(msg.replyTo, currentState, currentRaw, hosting, canReconnectTarget(),
                                    watchedClients.contains(msg.replyTo));
                        }
                        break;
                    }
                    if (EdenRoomService.connect(EdenRoomService.this, activeHost, activePort, activeNick, activePass, activePublic)) {
                        pendingConnect = true;
                    } else {
                        currentState = new EdenLobbyState(EdenLobbyState.FAILED, 0, "",
                                "Could not reconnect. Return to Library to rejoin.",
                                currentState.version + 1, activeHost + ":" + activePort, activeNick, "", -1,
                                Collections.emptyList(), Collections.emptyList());
                        currentRaw = headerSnapshot(currentState);
                        dispatchState(currentState, currentRaw, false);
                    }
                    break;
                default:
                    break;
            }
        }
    });

    public static EdenLobbyState current() {
        return currentState;
    }

    public static boolean isHosting() {
        return hosting;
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

    public static boolean host(Context c, String roomName, int port, int slots, String nick, String pass) {
        Intent i = new Intent(c, EdenRoomService.class)
                .setAction(ACTION_HOST)
                .putExtra(EXTRA_ROOM_NAME, roomName)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_SLOTS, slots)
                .putExtra(EXTRA_NICK, nick)
                .putExtra(EXTRA_PASS, pass);
        try {
            // startService() from foreground activity avoids ForegroundServiceDidNotStartInTimeException on fast stop
            c.startService(i);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot start EdenRoomService host: " + e);
            return false;
        }
    }

    public static void disconnect(Context c) {
        Intent i = new Intent(c, EdenRoomService.class).setAction(ACTION_DISCONNECT);
        try {
            c.startService(i);
        } catch (RuntimeException e) {
            IO.execute(() -> {
                EdenLobbyNative.hostStop();
                EdenLobbyNative.disconnect();
            });
        }
    }

    public static boolean kick(String nick) {
        return hosting && nick != null && !nick.isEmpty() && EdenLobbyNative.hostKick(nick) == 0;
    }

    public static boolean ban(String nick) {
        return hosting && nick != null && !nick.isEmpty() && EdenLobbyNative.hostBan(nick) == 0;
    }

    public static boolean unban(String ipv4) {
        return hosting && ipv4 != null && !ipv4.isEmpty() && EdenLobbyNative.hostUnban(ipv4) == 0;
    }

    public static void clearBans() {
        if (hosting) EdenLobbyNative.hostClearBans();
    }

    public static String[] banList() {
        if (!hosting) return new String[0];
        String[] list = EdenLobbyNative.hostBanList();
        return list != null ? list : new String[0];
    }

    static void repostHostNote(Context c) {
        if (!hosting) return;
        try {
            c.startService(new Intent(c, EdenRoomService.class).setAction(ACTION_REPOST_NOTE));
        } catch (RuntimeException ignored) {}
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

    private void ensureHostChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.createNotificationChannel(new NotificationChannel(HOST_CHANNEL, "Eden Room Hosting", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private Notification buildHostNote(String roomName, int count, int slots) {
        Intent open = new Intent(this, EdenLobbyActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent close = new Intent(this, EdenRoomService.class).setAction(ACTION_DISCONNECT);
        PendingIntent closePi = PendingIntent.getService(this, 1, close,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = roomName != null && !roomName.isEmpty() ? roomName : "Hosting Eden Room";
        String text = slots > 0 ? "Hosting · " + count + "/" + slots + " players" : "Hosting Eden Room";
        return new Notification.Builder(this, HOST_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPi)
                .addAction(new Notification.Action.Builder(null, "Close room", closePi).build())
                .build();
    }

    private void startHostForeground(String roomName, int count, int slots) {
        ensureHostChannel();
        Notification n = buildHostNote(roomName, count, slots);
        lastNoteKey = (roomName != null ? roomName : "") + "\n" + count + "/" + slots;
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(HOST_NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(HOST_NOTE_ID, n);
            }
            fgActive = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "host startForeground failed: " + e);
        }
    }

    private void updateHostNoteIfChanged(String roomName, int count, int slots) {
        if (!fgActive) return;
        String key = (roomName != null ? roomName : "") + "\n" + count + "/" + slots;
        if (key.equals(lastNoteKey)) return;
        lastNoteKey = key;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        try {
            nm.notify(HOST_NOTE_ID, buildHostNote(roomName, count, slots));
        } catch (RuntimeException e) {
            Log.w(TAG, "host notify failed: " + e);
        }
    }

    private void stopHostForeground() {
        lastNoteKey = "";
        if (!fgActive) return;
        fgActive = false;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (RuntimeException ignored) {}
    }

    private void failHost(String errorMsg) {
        opGen++;
        hosting = false;
        pendingConnect = false;
        clearActiveTarget();
        lastLiveIpc = null;
        EdenRoom.setLiveIpc(this, null);
        currentRaw = "";
        currentState = new EdenLobbyState(EdenLobbyState.FAILED, 0, "",
                errorMsg != null && !errorMsg.isEmpty() ? errorMsg : "Could not start room server.",
                currentState.version + 1, "", "", "", -1, Collections.emptyList(), Collections.emptyList());
        dispatchState(currentState, currentRaw, false);
        stopHostForeground();
        if (inited) {
            IO.execute(() -> {
                EdenLobbyNative.hostStop();
                EdenLobbyNative.disconnect();
            });
        }
        stopSelf();
    }

    private void stopAll(boolean clearTarget) {
        opGen++;
        pendingConnect = false;
        boolean wasHosting = hosting;
        hosting = false;
        if (clearTarget) clearActiveTarget();
        recentWritten = false;
        recentRoomName = "";
        lastLiveIpc = null;
        EdenRoom.setLiveIpc(this, null);
        currentRaw = "";
        currentState = EdenLobbyState.off();
        dispatchState(currentState, currentRaw, false);
        stopHostForeground();
        if (inited) {
            IO.execute(() -> {
                if (wasHosting) EdenLobbyNative.hostStop();
                EdenLobbyNative.disconnect();
            });
        }
        stopSelf();
    }

    private void refreshState() {
        if (destroyed || pendingConnect || !currentState.isSessionOpen()) return;
        EdenLobbyState prev = currentState;
        String raw = inited ? EdenLobbyNative.snapshot() : "";
        EdenLobbyState next = inited ? EdenLobbyState.parse(raw) : EdenLobbyState.off();
        currentRaw = raw;
        currentState = next;
        if (!hosting && next.state == EdenLobbyState.CONNECTED && !activeHost.isEmpty()) {
            String rn = next.roomName != null ? next.roomName.trim() : "";
            if (!recentWritten || (!rn.isEmpty() && !rn.equals(recentRoomName))) {
                recentWritten = true;
                recentRoomName = rn;
                EdenRoom.recordRecent(this, activeHost, activePort, rn, activePass, activePublic);
            }
        }
        if (next.isSessionOpen()) {
            String ipc = EdenRoom.ipcSocketName(this);
            if (!ipc.equals(lastLiveIpc)) {
                lastLiveIpc = ipc;
                EdenRoom.setLiveIpc(this, ipc);
            }
            if (next.version == prev.version && next.state == prev.state && (hosting || next.rttMs == prev.rttMs)) return;
            if (hosting && next.state == EdenLobbyState.CONNECTED) {
                updateHostNoteIfChanged(next.roomName, next.members.size(), next.slots);
            }
        } else {
            boolean wasHosting = hosting;
            hosting = false;
            lastLiveIpc = null;
            EdenRoom.setLiveIpc(this, null);
            stopHostForeground();
            if (wasHosting && inited) IO.execute(EdenLobbyNative::hostStop);
            if (next.state == EdenLobbyState.OFF || next.state == EdenLobbyState.FAILED) {
                stopSelf();
            }
        }
        dispatchState(next, raw, hosting);
    }

    private void dispatchState(EdenLobbyState s, String raw, boolean isHost) {
        boolean canReconnect = canReconnectTarget();
        for (Listener l : LISTENERS) l.onLobbyState(s);
        for (int i = gameClients.size() - 1; i >= 0; i--) {
            Messenger c = gameClients.get(i);
            if (!pushToClient(c, s, raw, isHost, canReconnect, watchedClients.contains(c))) {
                gameClients.remove(i);
                watchedClients.remove(c);
            }
        }
    }

    private static boolean pushToClient(Messenger client, EdenLobbyState s, String raw, boolean isHost, boolean canReconnect, boolean includeSnapshot) {
        if (client == null) return false;
        Message m = Message.obtain(null, MSG_STATUS, s.state, s.slots);
        Bundle b = new Bundle();
        b.putString("room", s.roomHudText(isHost));
        b.putBoolean("hosting", isHost);
        b.putBoolean("can_reconnect", canReconnect);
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
            stopAll(true);
            return START_NOT_STICKY;
        }
        if (ACTION_REPOST_NOTE.equals(action)) {
            if (hosting && fgActive) {
                lastNoteKey = "";
                updateHostNoteIfChanged(currentState.roomName, currentState.members.size(),
                        currentState.slots > 0 ? currentState.slots : activeSlots);
            } else if (!currentState.isSessionOpen()) {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_HOST.equals(action)) {
            String roomName = i.getStringExtra(EXTRA_ROOM_NAME);
            int port = i.getIntExtra(EXTRA_PORT, EdenRoomConfig.DEFAULT_PORT);
            int slots = i.getIntExtra(EXTRA_SLOTS, EdenHostConfig.DEFAULT_SLOTS);
            String nick = i.getStringExtra(EXTRA_NICK);
            String pass = i.getStringExtra(EXTRA_PASS);
            activeSlots = slots;
            startHostForeground(roomName, 0, slots);
            ensureNative();
            final int gen = ++opGen;
            pendingConnect = true;
            hosting = true;
            clearActiveTarget();
            activePort = port;
            activePass = pass != null ? pass : "";
            recentWritten = false;
            recentRoomName = "";
            String ipc = EdenRoom.ipcSocketName(this);
            currentRaw = "";
            currentState = new EdenLobbyState(EdenLobbyState.CONNECTING, slots, roomName != null ? roomName : "", "",
                    currentState.version + 1, "127.0.0.1:" + port, nick, "", -1, Collections.emptyList(), Collections.emptyList());
            lastLiveIpc = ipc;
            EdenRoom.setLiveIpc(this, ipc);
            dispatchState(currentState, currentRaw, true);
            IO.execute(() -> {
                String err = EdenLobbyNative.hostStart(roomName, port, slots, pass != null ? pass : "");
                if (err != null) {
                    UI.post(() -> {
                        if (destroyed || gen != opGen) return;
                        failHost(err);
                    });
                    return;
                }
                if (destroyed || gen != opGen) {
                    EdenLobbyNative.hostStop();
                    return;
                }
                int r = EdenLobbyNative.connect("127.0.0.1", port, nick, pass, ipc);
                if (r != 0) EdenLobbyNative.hostStop();
                UI.post(() -> {
                    if (destroyed || gen != opGen) return;
                    if (r != 0) failHost("Could not join local host room.");
                    else {
                        pendingConnect = false;
                        refreshState();
                    }
                });
            });
            return START_NOT_STICKY;
        }
        if (ACTION_CONNECT.equals(action)) {
            boolean wasHosting = hosting;
            hosting = false;
            stopHostForeground();
            ensureNative();
            final int gen = ++opGen;
            pendingConnect = true;
            String host = i.getStringExtra(EXTRA_HOST);
            int port = i.getIntExtra(EXTRA_PORT, EdenRoomConfig.DEFAULT_PORT);
            String nick = i.getStringExtra(EXTRA_NICK);
            String pass = i.getStringExtra(EXTRA_PASS);
            activeHost = host != null ? host : "";
            activePort = port;
            activeNick = nick != null ? nick : "";
            activePass = pass != null ? pass : "";
            activePublic = i.getBooleanExtra(EXTRA_PUBLIC, false);
            recentWritten = false;
            recentRoomName = "";
            String ipc = EdenRoom.ipcSocketName(this);
            currentState = new EdenLobbyState(EdenLobbyState.CONNECTING, 0, "", "", currentState.version + 1,
                    activeHost + ":" + port, activeNick, "", -1, Collections.emptyList(), Collections.emptyList());
            currentRaw = headerSnapshot(currentState);
            lastLiveIpc = ipc;
            EdenRoom.setLiveIpc(this, ipc);
            dispatchState(currentState, currentRaw, false);
            IO.execute(() -> {
                if (wasHosting) EdenLobbyNative.hostStop();
                int r = EdenLobbyNative.connect(host, port, nick, pass, ipc);
                UI.post(() -> {
                    if (destroyed || gen != opGen) return;
                    pendingConnect = false;
                    if (r != 0) stopAll(true);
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
        opGen++;
        pendingConnect = false;
        boolean wasHosting = hosting;
        hosting = false;
        clearActiveTarget();
        lastLiveIpc = null;
        EdenRoom.setLiveIpc(this, null);
        currentRaw = "";
        currentState = EdenLobbyState.off();
        dispatchState(currentState, currentRaw, false);
        // Sync hostStop() (locked by g_host_mu) flushes CE_ID_CLOSE_ROOM before kill; disconnect() stays on IO.
        if (inited) {
            if (wasHosting) EdenLobbyNative.hostStop();
            IO.execute(EdenLobbyNative::disconnect);
        }
        stopHostForeground();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        destroyed = true;
        hosting = false;
        lastLiveIpc = null;
        EdenRoom.setLiveIpc(this, null);
        stopHostForeground();
        if (inited && currentState.isSessionOpen()) {
            currentState = EdenLobbyState.off();
            IO.execute(() -> {
                EdenLobbyNative.hostStop();
                EdenLobbyNative.disconnect();
            });
        }
        super.onDestroy();
    }
}
