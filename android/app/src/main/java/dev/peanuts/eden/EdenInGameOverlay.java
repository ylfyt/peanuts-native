package dev.peanuts.eden;

import android.app.Activity;
import android.content.ComponentName;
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

import dev.peanuts.build.ShaderCapture;
import dev.peanuts.overlay.Hud;
import dev.peanuts.play.PlayMode;

/**
 * Lightweight {@code :game} link to {@link EdenRoomService}: pushes {@code SetGameInfo} on bind (cleared automatically on unbind/crash)
 * and feeds live room state into Peanuts' built-in Overlay ({@link Hud#room(String, int)}) with zero extra Android views over the game.
 */
public final class EdenInGameOverlay {
    private final Activity activity;
    private final String gameName;
    private final long titleId;
    private boolean bound;

    private final Messenger clientMessenger = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            if (msg.what == EdenRoomService.MSG_STATUS) {
                Bundle b = msg.getData();
                String text = b != null ? b.getString("room", "offline") : "offline";
                updateHud(msg.arg1, text);
            }
        }
    });

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            Messenger svc = new Messenger(binder);
            Message reg = Message.obtain(null, EdenRoomService.MSG_REGISTER);
            reg.replyTo = clientMessenger;
            Bundle b = new Bundle();
            b.putString("game_name", gameName);
            b.putLong("title_id", titleId);
            reg.setData(b);
            try {
                svc.send(reg);
            } catch (RemoteException e) {
                updateHud(EdenLobbyState.OFF, "offline");
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            updateHud(EdenLobbyState.OFF, "offline");
        }
    };

    private EdenInGameOverlay(Activity a, String gameName, long titleId) {
        this.activity = a;
        this.gameName = gameName != null ? gameName : "";
        this.titleId = titleId;
    }

    public static EdenInGameOverlay attach(Activity a, String titleIdHex, String gameName) {
        if (ShaderCapture.active(a)) return null;
        if (!PlayMode.inEdenMode() && !EdenRoom.isActiveForStart(a, titleIdHex, SystemClock.elapsedRealtime())) return null;

        long tid = 0L;
        try { if (titleIdHex != null) tid = Long.parseUnsignedLong(titleIdHex, 16); } catch (NumberFormatException ignored) {}

        EdenInGameOverlay o = new EdenInGameOverlay(a, gameName, tid);
        o.updateHud(EdenLobbyState.CONNECTING, "connecting");
        o.bind();
        return o;
    }

    private void updateHud(int state, String text) {
        int level = state == EdenLobbyState.CONNECTED ? 0
                : (state == EdenLobbyState.CONNECTING || state == EdenLobbyState.RECONNECTING) ? 1 : 2;
        Hud.room(text, level);
    }

    private void bind() {
        try {
            bound = activity.bindService(new Intent(activity, EdenRoomService.class), conn, 0);
            if (!bound) updateHud(EdenLobbyState.OFF, "offline");
        } catch (RuntimeException e) {
            updateHud(EdenLobbyState.OFF, "offline");
        }
    }

    public void detach() {
        Hud.room(null, 0);
        if (!bound) return;
        bound = false;
        try { activity.unbindService(conn); } catch (RuntimeException ignored) {}
    }
}
