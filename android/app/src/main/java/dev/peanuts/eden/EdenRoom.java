package dev.peanuts.eden;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import dev.nxnative.android.R;
import dev.peanuts.local.ArmedStart;
import dev.peanuts.local.PlayerId;
import dev.peanuts.ui.HomeBar;
import dev.peanuts.ui.Sheet;
import dev.peanuts.ui.Toasts;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.List;

/**
 * Global Eden Room multiplayer settings (Join-only v1), accessed from the Library header bar.
 * Reads/writes {@code files/eden/room.txt} atomically so both the launcher process and {@code :game} always see the same config.
 */
public final class EdenRoom {
    private EdenRoom() {}

    private static final String TAG = "peanuts-eden";
    private static final String FILE_REL = "eden/room.txt";
    private static final String UID_REL = "eden/uid.txt";
    private static final String ARMED_LOCAL_REL = "local/armed";

    private static File configFile(Context c) {
        return new File(c.getFilesDir(), FILE_REL);
    }

    public static EdenRoomConfig read(Context c) {
        File f = configFile(c);
        if (!f.isFile()) return EdenRoomConfig.empty();
        try {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return EdenRoomConfig.parse(text);
        } catch (IOException e) {
            Log.w(TAG, "read failed: " + e);
            return EdenRoomConfig.empty();
        }
    }

    private static boolean write(Context c, EdenRoomConfig cfg) {
        File f = configFile(c), tmp = new File(f.getPath() + ".tmp");
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            Files.write(tmp.toPath(), cfg.serialize().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) throw new IOException("cannot write " + f);
            return true;
        } catch (IOException e) {
            Log.w(TAG, "write failed: " + e);
            tmp.delete();
            return false;
        }
    }

    public static boolean active(Context c) {
        return read(c).active();
    }

    /**
     * Whether Eden Room should handle this start in {@code :game}: true when global Eden Room is enabled and no fresh
     * Peanuts Local armed start exists for {@code titleId}. Does not consume {@code files/local/armed}.
     */
    public static boolean isActiveForStart(Context c, String titleId, long elapsedNow) {
        if (hasFreshLocalArmed(c, titleId, elapsedNow)) return false;
        return active(c);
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
        EdenRoomConfig cfg = read(c);
        if (!cfg.active()) return java.util.Collections.emptyList();
        return cfg.envLines(deviceUid(c, userUid));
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
        File tmp = new File(f.getPath() + ".tmp");
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            Files.write(tmp.toPath(), id.getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (IOException e) {
            Log.w(TAG, "uid write failed: " + e);
            tmp.delete();
        }
        return id;
    }

    /** Creates the HomeBar button for MainActivity and keeps its active badge in sync. */
    public static HomeBar.Item headerButton(Activity a) {
        HomeBar.Item item = HomeBar.item(a, R.drawable.ic_multiplayer, "Eden Room",
                "Join an Eden multiplayer room", null, null);
        Runnable sync = () -> updateItem(a, item);
        item.setOnClickListener(v -> dialog(a, sync));
        sync.run();
        return item;
    }

    private static void updateItem(Context c, HomeBar.Item item) {
        EdenRoomConfig cfg = read(c);
        if (cfg.active()) {
            item.word.setText("Eden");
            item.word.setVisibility(View.VISIBLE);
            item.setContentDescription("Eden Room: " + cfg.summary());
        } else {
            item.word.setText("");
            item.word.setVisibility(View.GONE);
            item.setContentDescription("Join an Eden multiplayer room");
        }
    }

    public static void dialog(Activity a, Runnable onChanged) {
        EdenRoomConfig cur = read(a);
        Sheet.Body body = new Sheet.Body(a);
        body.text(cur.active()
                ? "Active: joining " + cur.summary() + ". Any game with local wireless uses this room on Launch. Starting via Peanuts Local still uses Peanuts Local."
                : "Join an Eden multiplayer room (PC or Android). Applies globally on Launch without touching Peanuts Local.");

        body.group(Sheet.heading(a, "Host IP or domain"));
        EditText host = new EditText(a);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        host.setSingleLine(true);
        host.setHint("e.g. 192.168.1.50, 100.x.x.x, or room.example.com");
        host.setText(cur.host);
        body.under(host);

        body.group(Sheet.heading(a, "Port"));
        EditText port = new EditText(a);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setSingleLine(true);
        port.setHint(String.valueOf(EdenRoomConfig.DEFAULT_PORT));
        port.setText(String.valueOf(cur.port));
        body.under(port);

        body.group(Sheet.heading(a, "Username"));
        EditText user = new EditText(a);
        user.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        user.setSingleLine(true);
        user.setHint("4-20 chars (blank = auto)");
        user.setText(cur.username);
        body.under(user);

        body.group(Sheet.heading(a, "Password (optional)"));
        EditText pass = new EditText(a);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pass.setSingleLine(true);
        pass.setHint("Leave blank if room has no password");
        pass.setText(cur.password);
        body.under(pass);

        Sheet sheet = new Sheet(a)
                .setTitle("Eden Room")
                .setView(body)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null);
        if (cur.active()) {
            sheet.setNeutralButton("Turn off", (di, w) -> {
                EdenRoomConfig off = new EdenRoomConfig(false, cur.host, cur.port, cur.username, cur.password);
                if (write(a, off)) {
                    Toasts.makeText(a, "Eden Room turned off.", Toast.LENGTH_SHORT).show();
                    if (onChanged != null) onChanged.run();
                } else {
                    Toasts.makeText(a, "Could not save Eden Room settings.", Toast.LENGTH_LONG).show();
                }
            });
        }

        AlertDialog d = sheet.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String h = host.getText().toString();
            String pRaw = port.getText().toString();
            String u = user.getText().toString();
            String pw = pass.getText().toString();

            String hErr = EdenRoomConfig.hostError(h);
            if (hErr != null) { host.setError(hErr); host.requestFocus(); return; }
            String pErr = EdenRoomConfig.portError(pRaw);
            if (pErr != null) { port.setError(pErr); port.requestFocus(); return; }
            String uErr = EdenRoomConfig.usernameError(u);
            if (uErr != null) { user.setError(uErr); user.requestFocus(); return; }
            String pwErr = EdenRoomConfig.passwordError(pw);
            if (pwErr != null) { pass.setError(pwErr); pass.requestFocus(); return; }

            EdenRoomConfig next = new EdenRoomConfig(true, h, EdenRoomConfig.parsePort(pRaw), u, pw);
            if (!write(a, next)) {
                Toasts.makeText(a, "Could not save Eden Room settings.", Toast.LENGTH_LONG).show();
                return;
            }
            Toasts.makeText(a, "Eden Room set: " + next.summary(), Toast.LENGTH_SHORT).show();
            d.dismiss();
            if (onChanged != null) onChanged.run();
        });
    }
}
