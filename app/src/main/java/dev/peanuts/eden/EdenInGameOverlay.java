package dev.peanuts.eden;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;

import java.util.Collections;
import java.util.concurrent.CopyOnWriteArraySet;

import dev.peanuts.build.ShaderCapture;
import dev.peanuts.overlay.Hud;
import dev.peanuts.play.PlayMode;

/**
 * Lightweight {@code :game} link to {@link EdenRoomService}: pushes {@code SetGameInfo} (including version) on bind,
 * feeds live room state into Peanuts' built-in Overlay ({@link Hud#room(String, int)}), and streams full snapshots only
 * while {@link EdenRoomTab} is watching.
 */
public final class EdenInGameOverlay {
    private static volatile EdenInGameOverlay active;
    private static long lastTitleId;
    private static String lastGameVersion = "";

    private final Activity activity;
    private final String gameName;
    private final long titleId;
    private String gameVersion = "";
    private boolean bound;
    private Messenger service;
    private volatile EdenLobbyState lobbyState = EdenLobbyState.off();
    private volatile boolean hosting;
    private volatile boolean canReconnect;
    private final CopyOnWriteArraySet<EdenRoomService.Listener> listeners = new CopyOnWriteArraySet<>();

    private final Messenger clientMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            if (msg.what == EdenRoomService.MSG_STATUS) {
                Bundle b = msg.getData();
                String text = b != null ? b.getString("room", "offline") : "offline";
                hosting = b != null && b.getBoolean("hosting", false);
                canReconnect = b != null && b.getBoolean("can_reconnect", false);
                updateHud(msg.arg1, text);
                if (b != null && b.containsKey("snapshot")) {
                    lobbyState = EdenLobbyState.parse(b.getString("snapshot"));
                    for (EdenRoomService.Listener l : listeners) l.onLobbyState(lobbyState);
                } else if (msg.arg1 == EdenLobbyState.OFF) {
                    hosting = false;
                    lobbyState = EdenLobbyState.off();
                    for (EdenRoomService.Listener l : listeners) l.onLobbyState(lobbyState);
                } else if (msg.arg1 == EdenLobbyState.FAILED) {
                    hosting = false;
                    lobbyState = new EdenLobbyState(EdenLobbyState.FAILED, 0, "", "", 0, "", "", "", -1,
                            Collections.emptyList(), Collections.emptyList());
                    for (EdenRoomService.Listener l : listeners) l.onLobbyState(lobbyState);
                }
            }
        }
    });

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = new Messenger(binder);
            Bundle b = gameBundle();
            if (!sendToService(EdenRoomService.MSG_REGISTER, 0, b)) {
                updateHud(EdenLobbyState.OFF, "offline");
                return;
            }
            if (!listeners.isEmpty()) sendToService(EdenRoomService.MSG_WATCH, 1, null);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            hosting = false;
            canReconnect = false;
            lobbyState = EdenLobbyState.off();
            updateHud(EdenLobbyState.OFF, "offline");
            for (EdenRoomService.Listener l : listeners) l.onLobbyState(lobbyState);
        }
    };

    private EdenInGameOverlay(Activity a, String gameName, long titleId) {
        this.activity = a;
        this.gameName = gameName != null ? gameName : "";
        this.titleId = titleId;
        if (titleId != 0L && titleId == lastTitleId) this.gameVersion = lastGameVersion;
    }

    public static EdenInGameOverlay current() {
        return active;
    }

    public static EdenInGameOverlay attach(Activity a, String titleIdHex, String gameName) {
        if (ShaderCapture.active(a)) return null;
        if (!PlayMode.inEdenMode() && !EdenRoom.isActiveForStart(a, titleIdHex, SystemClock.elapsedRealtime())) return null;

        long tid = 0L;
        try { if (titleIdHex != null) tid = Long.parseUnsignedLong(titleIdHex, 16); } catch (NumberFormatException ignored) {}

        EdenInGameOverlay o = new EdenInGameOverlay(a, gameName, tid);
        active = o;
        o.updateHud(EdenLobbyState.CONNECTING, "connecting");
        o.bind();
        return o;
    }

    public EdenLobbyState state() {
        return lobbyState;
    }

    public boolean isHosting() {
        return hosting;
    }

    public boolean canReconnect() {
        return canReconnect;
    }

    public boolean reconnect() {
        if (service == null || !canReconnect) return false;
        return sendToService(EdenRoomService.MSG_RECONNECT, 0, null);
    }

    public void addListener(EdenRoomService.Listener l) {
        if (l == null) return;
        boolean first = listeners.isEmpty();
        listeners.add(l);
        if (first) sendToService(EdenRoomService.MSG_WATCH, 1, null);
        l.onLobbyState(lobbyState);
    }

    public void removeListener(EdenRoomService.Listener l) {
        if (l == null) return;
        listeners.remove(l);
        if (listeners.isEmpty()) sendToService(EdenRoomService.MSG_WATCH, 0, null);
    }

    public void setGameVersion(String version) {
        String v = version == null ? "" : version.trim();
        lastTitleId = titleId;
        lastGameVersion = v;
        if (v.equals(gameVersion)) return;
        gameVersion = v;
        if (service != null) sendToService(EdenRoomService.MSG_SET_GAME, 0, gameBundle());
    }

    public boolean sendChat(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        Bundle b = new Bundle();
        b.putString("text", text);
        return sendToService(EdenRoomService.MSG_SEND_CHAT, 0, b);
    }

    public void disconnect() {
        boolean wasHosting = hosting;
        if (!sendToService(EdenRoomService.MSG_DISCONNECT, 0, null)) {
            EdenRoomService.disconnect(activity);
            canReconnect = false;
        } else if (wasHosting) {
            canReconnect = false;
        }
        hosting = false;
        lobbyState = EdenLobbyState.off();
        updateHud(EdenLobbyState.OFF, "offline");
        for (EdenRoomService.Listener l : listeners) l.onLobbyState(lobbyState);
    }

    private Bundle gameBundle() {
        Bundle b = new Bundle();
        b.putString("game_name", gameName);
        b.putLong("title_id", titleId);
        b.putString("game_version", gameVersion);
        return b;
    }

    private boolean sendToService(int what, int arg1, Bundle data) {
        Messenger svc = service;
        if (svc == null) return false;
        Message m = Message.obtain(null, what, arg1, 0);
        m.replyTo = clientMessenger;
        if (data != null) m.setData(data);
        try {
            svc.send(m);
            return true;
        } catch (RemoteException e) {
            return false;
        }
    }

    private void updateHud(int state, String text) {
        int level = state == EdenLobbyState.CONNECTED ? 0
                : (state == EdenLobbyState.CONNECTING || state == EdenLobbyState.RECONNECTING) ? 1 : 2;
        Hud.room(text, level);
    }

    private void bind() {
        try {
            // BIND_AUTO_CREATE keeps EdenRoomService bound across stopSelf() on FAILED/MSG_DISCONNECT so in-game Reconnect works.
            bound = activity.bindService(new Intent(activity, EdenRoomService.class), conn, Context.BIND_AUTO_CREATE);
            if (!bound) updateHud(EdenLobbyState.OFF, "offline");
        } catch (RuntimeException e) {
            updateHud(EdenLobbyState.OFF, "offline");
        }
    }

    public void detach() {
        if (active == this) active = null;
        listeners.clear();
        service = null;
        Hud.room(null, 0);
        if (!bound) return;
        bound = false;
        try { activity.unbindService(conn); } catch (RuntimeException ignored) {}
    }
}
