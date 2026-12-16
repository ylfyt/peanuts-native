package dev.peanuts.eden;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.util.Log;
import android.view.View;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.nxnative.android.R;
import dev.peanuts.local.ArmedStart;
import dev.peanuts.local.PlayerId;
import dev.peanuts.ui.HomeBar;

/**
 * Eden Room persistence & launcher integration:
 * <ul>
 *   <li>{@code files/eden/room.txt}: stores the user's last Connect form inputs (Host, Port, Username, Password).</li>
 *   <li>{@code files/eden/ipc}: atomic runtime marker written while {@link EdenRoomService} is active so {@code :game}
 *       only attaches over {@code AF_UNIX} when a live room session exists (never leaving stale files active after process death).</li>
 *   <li>{@code files/eden/uid.txt}: persistent per-device {@code DM_UID} when launching under the first user profile.</li>
 * </ul>
 */
public final class EdenRoom {
    private EdenRoom() {}

    private static final String TAG = "peanuts-eden";
    private static final String FILE_REL = "eden/room.txt";
    private static final String RECENTS_REL = "eden/recents.txt";
    private static final String LOBBY_URL_REL = "eden/lobby_url.txt";
    private static final String UID_REL = "eden/uid.txt";
    private static final String LIVE_IPC_REL = "eden/ipc";
    private static final String ARMED_LOCAL_REL = "local/armed";

    public static String ipcSocketName(Context c) {
        return "peanuts-eden-" + c.getPackageName();
    }

    public static EdenRoomConfig read(Context c) {
        File f = new File(c.getFilesDir(), FILE_REL);
        if (!f.isFile()) return EdenRoomConfig.empty();
        try {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return EdenRoomConfig.parse(text);
        } catch (IOException e) {
            Log.w(TAG, "read failed: " + e);
            return EdenRoomConfig.empty();
        }
    }

    static boolean save(Context c, EdenRoomConfig cfg) {
        return writeAtomic(new File(c.getFilesDir(), FILE_REL), cfg.serialize());
    }

    public static List<EdenRecentRooms.Entry> readRecents(Context c) {
        File f = new File(c.getFilesDir(), RECENTS_REL);
        if (!f.isFile()) return Collections.emptyList();
        try {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return EdenRecentRooms.parse(text);
        } catch (IOException e) {
            Log.w(TAG, "recents read failed: " + e);
            return Collections.emptyList();
        }
    }

    static void recordRecent(Context c, String host, int port, String roomName, String password, boolean isPublic) {
        List<EdenRecentRooms.Entry> updated = EdenRecentRooms.record(
                readRecents(c), host, port, roomName, password, System.currentTimeMillis(), isPublic);
        writeAtomic(new File(c.getFilesDir(), RECENTS_REL), EdenRecentRooms.serialize(updated));
    }

    static List<EdenRecentRooms.Entry> removeRecent(Context c, String host, int port) {
        List<EdenRecentRooms.Entry> updated = EdenRecentRooms.remove(readRecents(c), host, port);
        writeAtomic(new File(c.getFilesDir(), RECENTS_REL), EdenRecentRooms.serialize(updated));
        return updated;
    }

    public static String readLobbyUrl(Context c) {
        File f = new File(c.getFilesDir(), LOBBY_URL_REL);
        if (!f.isFile()) return EdenPublicRoom.DEFAULT_API_URL;
        try {
            String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
            return EdenPublicRoom.urlError(raw) == null
                    ? EdenPublicRoom.normalizeApiUrl(raw)
                    : EdenPublicRoom.DEFAULT_API_URL;
        } catch (IOException e) {
            return EdenPublicRoom.DEFAULT_API_URL;
        }
    }

    static String saveLobbyUrl(Context c, String rawUrl) {
        String norm = EdenPublicRoom.normalizeApiUrl(rawUrl);
        writeAtomic(new File(c.getFilesDir(), LOBBY_URL_REL), norm + "\n");
        return norm;
    }

    static void setLiveIpc(Context c, String socketName) {
        File f = new File(c.getFilesDir(), LIVE_IPC_REL);
        if (socketName == null || socketName.isEmpty()) {
            f.delete();
            return;
        }
        writeAtomic(f, Process.myPid() + "\n" + socketName + "\n");
    }

    /** Returns the verified live abstract socket name from {@code :game} without touching the AF_UNIX data socket, or null. */
    public static String activeIpc(Context c) {
        File f = new File(c.getFilesDir(), LIVE_IPC_REL);
        if (!f.isFile()) return null;
        String text;
        try {
            text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        String[] lines = text.split("\n");
        if (lines.length < 2) { f.delete(); return null; }
        String pid = lines[0].trim();
        String sock = lines[1].trim();
        if (pid.isEmpty() || sock.isEmpty() || !pid.matches("[0-9]+")) { f.delete(); return null; }
        if (new File("/proc/" + pid).isDirectory()) return sock;
        f.delete();
        return null;
    }

    private static boolean writeAtomic(File f, String content) {
        File tmp = new File(f.getPath() + ".tmp");
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            Files.write(tmp.toPath(), content.getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) throw new IOException("cannot write " + f);
            return true;
        } catch (IOException e) {
            Log.w(TAG, "write failed: " + e);
            tmp.delete();
            return false;
        }
    }

    /**
     * Whether Eden Room should handle this start in {@code :game}: true when an active {@link EdenRoomService} session
     * is reachable and no fresh Peanuts Local armed start exists for {@code titleId}. Does not consume {@code files/local/armed}.
     */
    public static boolean isActiveForStart(Context c, String titleId, long elapsedNow) {
        if (hasFreshLocalArmed(c, titleId, elapsedNow)) return false;
        return activeIpc(c) != null;
    }

    private static boolean hasFreshLocalArmed(Context c, String titleId, long elapsedNow) {
        File f = new File(c.getFilesDir(), ARMED_LOCAL_REL);
        if (!f.isFile()) return false;
        try {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return ArmedStart.take(text, titleId, elapsedNow) != null;
        } catch (IOException e) {
            return false;
        }
    }

    public static List<String> env(Context c, String userUid) {
        String sock = activeIpc(c);
        if (sock == null) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        out.add("DM_EDEN_ROOM=ipc:" + sock);
        out.add("DM_UID=" + deviceUid(c, userUid));
        return Collections.unmodifiableList(out);
    }

    private static String deviceUid(Context c, String userUid) {
        if (PlayerId.valid(userUid)) return userUid;
        File f = new File(c.getFilesDir(), UID_REL);
        if (f.isFile()) {
            try {
                String saved = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
                if (PlayerId.valid(saved)) return saved;
            } catch (IOException e) {
                Log.w(TAG, "uid read failed: " + e);
            }
        }
        String pref = c.getSharedPreferences("peanuts", Context.MODE_PRIVATE).getString(PlayerId.PREF, null);
        String id = PlayerId.forUser(null, pref, new SecureRandom());
        writeAtomic(f, id);
        return id;
    }

    /** Creates the HomeBar button for MainActivity and keeps its live lobby badge synced while attached. */
    public static HomeBar.Item headerButton(Activity a) {
        HomeBar.Item item = HomeBar.item(a, R.drawable.ic_multiplayer, "Eden Room",
                "Join an Eden multiplayer room", null, v -> a.startActivity(new Intent(a, EdenLobbyActivity.class)));
        EdenRoomService.Listener listener = s -> item.post(() -> updateItem(item, s));
        item.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { EdenRoomService.addListener(listener); }
            @Override public void onViewDetachedFromWindow(View v) { EdenRoomService.removeListener(listener); }
        });
        updateItem(item, EdenRoomService.current());
        return item;
    }

    private static void updateItem(HomeBar.Item item, EdenLobbyState s) {
        String badge = s != null ? s.badgeLabel() : "";
        if (!badge.isEmpty()) {
            item.word.setText(badge);
            item.word.setVisibility(View.VISIBLE);
            item.setContentDescription("Eden Room: " + badge);
        } else {
            item.word.setText("");
            item.word.setVisibility(View.GONE);
            item.setContentDescription("Join an Eden multiplayer room");
        }
    }
}
