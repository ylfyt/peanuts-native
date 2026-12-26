package dev.peanuts.eden;

import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;

import dev.peanuts.ingame.Look;
import dev.peanuts.ui.Sheet;

/**
 * In-game SidePanel tab for an active Eden Room: live players list (with game version, without IP),
 * chat feed, Send message dialog ({@link Sheet}), and Disconnect confirmation.
 */
public final class EdenRoomTab extends LinearLayout implements EdenRoomService.Listener {
    private static final int CHAT_SHOW_MAX = 30;
    private static final int PING_GOOD = 0xFF81C784;

    private final Consumer<View> style;
    private EdenInGameOverlay overlay;
    private boolean visible;
    private boolean watching;
    private boolean styled;
    private EdenLobbyState last;
    private boolean lastCanReconnect;
    private boolean lastIsHost;

    private final TextView roomTitle, roomSub;
    private final LinearLayout actionsRow, playersBox, chatBox;
    private final Button sendBtn, disconnectBtn, reconnectBtn;

    public static void fill(Context c, LinearLayout box, Consumer<View> style) {
        box.addView(new EdenRoomTab(c, style), new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private EdenRoomTab(Context c, Consumer<View> style) {
        super(c);
        this.style = style;
        setOrientation(VERTICAL);

        LinearLayout header = card(c);
        roomTitle = txt(c, "Eden Room", 15, Look.TEXT, true);
        header.addView(roomTitle);
        roomSub = txt(c, "", 12, Look.QUIET, false);
        roomSub.setPadding(0, Look.dp(c, 2), 0, 0);
        header.addView(roomSub);
        addView(header, wrapGap(c, 8));

        actionsRow = new LinearLayout(c);
        actionsRow.setOrientation(HORIZONTAL);
        sendBtn = new Button(c);
        sendBtn.setText("Send message");
        sendBtn.setOnClickListener(v -> openChatDialog());
        LayoutParams b1 = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = Look.dp(c, 6);
        actionsRow.addView(sendBtn, b1);

        disconnectBtn = new Button(c);
        disconnectBtn.setText("Disconnect");
        disconnectBtn.setOnClickListener(v -> confirmDisconnect());
        actionsRow.addView(disconnectBtn, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addView(actionsRow, wrapGap(c, 12));

        reconnectBtn = new Button(c);
        reconnectBtn.setText("Reconnect");
        reconnectBtn.setOnClickListener(v -> {
            if (overlay == null) return;
            reconnectBtn.setEnabled(false);
            if (!overlay.reconnect()) reconnectBtn.setEnabled(true);
        });
        addView(reconnectBtn, wrapGap(c, 12));

        addView(sectionHead(c, "PLAYERS"), wrapGap(c, 6));
        playersBox = new LinearLayout(c);
        playersBox.setOrientation(VERTICAL);
        addView(playersBox, wrapGap(c, 10));

        addView(sectionHead(c, "CHAT"), wrapGap(c, 6));
        chatBox = card(c);
        addView(chatBox, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        overlay = EdenInGameOverlay.current();
        render(overlay != null ? overlay.state() : EdenLobbyState.off());
        styled = true;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        overlay = EdenInGameOverlay.current();
        updateWatch();
    }

    @Override protected void onDetachedFromWindow() {
        setWatching(false);
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        updateWatch();
    }

    private void updateWatch() {
        setWatching(isAttachedToWindow() && visible && overlay != null);
    }

    private void setWatching(boolean on) {
        if (on == watching) return;
        watching = on;
        if (overlay == null) return;
        if (on) overlay.addListener(this);
        else overlay.removeListener(this);
    }

    @Override public void onLobbyState(EdenLobbyState state) {
        post(() -> {
            if (!isAttachedToWindow()) return;
            EdenLobbyState s = state != null ? state : EdenLobbyState.off();
            boolean isHost = overlay != null && overlay.isHosting();
            boolean canReconnect = overlay != null && overlay.canReconnect();
            boolean sameContent = last != null && s.version == last.version && s.state == last.state
                    && isHost == lastIsHost && canReconnect == lastCanReconnect;
            if (sameContent) {
                if (s.rttMs != last.rttMs) {
                    renderSubtitle(s, isHost, canReconnect);
                }
                if (!s.isSessionOpen() && canReconnect) reconnectBtn.setEnabled(true);
                last = s;
                return;
            }
            render(s);
            if (styled) {
                style.accept(playersBox);
                style.accept(chatBox);
            }
        });
    }

    private static int pingColor(int rttMs) {
        switch (EdenLobbyState.pingTier(rttMs)) {
            case 0: return PING_GOOD;
            case 1: return Look.YELLOW;
            default: return Look.BAD;
        }
    }

    private void renderSubtitle(EdenLobbyState s, boolean isHost, boolean canReconnect) {
        if (s.state == EdenLobbyState.CONNECTED) {
            roomSub.setTextColor(Look.QUIET);
            if (isHost) {
                String count = s.slots > 0 ? s.members.size() + "/" + s.slots : String.valueOf(s.members.size());
                roomSub.setText("Hosting \u00b7 " + count);
            } else if (s.rttMs > 0) {
                String rttPart = s.rttMs + " ms";
                String full = "Connected \u00b7 " + rttPart;
                SpannableString span = new SpannableString(full);
                span.setSpan(new ForegroundColorSpan(pingColor(s.rttMs)),
                        full.length() - rttPart.length(), full.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                roomSub.setText(span);
            } else {
                roomSub.setText("Connected");
            }
        } else if (s.state == EdenLobbyState.CONNECTING) {
            roomSub.setText("Connecting\u2026");
            roomSub.setTextColor(Look.YELLOW);
        } else if (s.state == EdenLobbyState.RECONNECTING) {
            roomSub.setText(!s.error.isEmpty() ? s.error : "Reconnecting\u2026");
            roomSub.setTextColor(Look.YELLOW);
        } else if (!s.error.isEmpty()) {
            roomSub.setText(s.error);
            roomSub.setTextColor(Look.BAD);
        } else if (canReconnect) {
            roomSub.setText("Disconnected from room. Tap Reconnect to rejoin.");
            roomSub.setTextColor(Look.QUIET);
        } else {
            roomSub.setText("Not in a room. Return to Library to rejoin or switch to Local.");
            roomSub.setTextColor(Look.BAD);
        }
    }

    private void render(EdenLobbyState s) {
        if (s == null) s = EdenLobbyState.off();
        boolean isHost = overlay != null && overlay.isHosting();
        boolean canReconnect = overlay != null && overlay.canReconnect();
        last = s;
        lastIsHost = isHost;
        lastCanReconnect = canReconnect;

        String title = !s.roomName.isEmpty() ? s.roomName : !s.address.isEmpty() ? s.address : "Room";
        if (s.state == EdenLobbyState.CONNECTED) {
            String count = s.slots > 0 ? s.members.size() + "/" + s.slots : String.valueOf(s.members.size());
            roomTitle.setText(isHost ? title : title + " (" + count + ")");
        } else if (s.state == EdenLobbyState.CONNECTING || s.state == EdenLobbyState.RECONNECTING) {
            roomTitle.setText(title);
        } else {
            roomTitle.setText("Disconnected");
        }
        renderSubtitle(s, isHost, canReconnect);

        boolean open = s.isSessionOpen();
        actionsRow.setVisibility(open ? VISIBLE : GONE);
        sendBtn.setEnabled(s.state == EdenLobbyState.CONNECTED);
        boolean showReconnect = !open && canReconnect;
        reconnectBtn.setVisibility(showReconnect ? VISIBLE : GONE);
        if (showReconnect) reconnectBtn.setEnabled(true);

        playersBox.removeAllViews();
        if (s.members.isEmpty()) {
            playersBox.addView(txt(getContext(), open ? "No players visible yet." : "Offline.", 12, Look.QUIET, false));
        } else {
            for (EdenLobbyState.Member m : s.members) {
                LinearLayout row = card(getContext());
                boolean self = !s.nick.isEmpty() && m.nick.equals(s.nick);
                TextView name = txt(getContext(), self ? m.nick + " (you)" : m.nick, 14, Look.TEXT, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(name);
                TextView game = txt(getContext(), m.gameDisplay(), 12, Look.QUIET, false);
                game.setSingleLine(true);
                game.setEllipsize(TextUtils.TruncateAt.END);
                game.setPadding(0, Look.dp(getContext(), 2), 0, 0);
                row.addView(game);
                playersBox.addView(row, wrapGap(getContext(), 6));
            }
        }

        chatBox.removeAllViews();
        List<EdenLobbyState.ChatItem> chat = s.chat;
        if (chat.isEmpty()) {
            chatBox.addView(txt(getContext(), "No messages yet.", 12, Look.QUIET, false));
        } else {
            int start = Math.max(0, chat.size() - CHAT_SHOW_MAX);
            for (int i = chat.size() - 1; i >= start; i--) {
                EdenLobbyState.ChatItem c = chat.get(i);
                String body = c.system ? c.text : c.sender + ": " + c.text;
                TextView line = txt(getContext(), c.timePrefix() + body, 12,
                        c.system ? Look.QUIET : Look.TEXT, false);
                if (i < chat.size() - 1) line.setPadding(0, Look.dp(getContext(), 4), 0, 0);
                chatBox.addView(line);
            }
        }
    }

    private void openChatDialog() {
        if (last == null || last.state != EdenLobbyState.CONNECTED) return;
        Context c = getContext();
        EditText in = new EditText(c);
        in.setHint("Type message");
        in.setSingleLine(true);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        in.setImeOptions(EditorInfo.IME_ACTION_SEND);
        FrameLayout pad = new FrameLayout(c);
        pad.setPadding(0, Look.dp(c, 4), 0, 0);
        pad.addView(in);
        android.app.AlertDialog d = new Sheet(c)
                .setTitle("Room chat")
                .setView(pad)
                .setPositiveButton("Send", (x, w) -> submitChat(in.getText().toString()))
                .setNegativeButton("Cancel", null)
                .create();
        in.setOnEditorActionListener((v, act, ev) -> {
            if (act != EditorInfo.IME_ACTION_SEND) return false;
            submitChat(in.getText().toString());
            d.dismiss();
            return true;
        });
        Window w = d.getWindow();
        if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.setOnShowListener(x -> {
            in.requestFocus();
            InputMethodManager im = c.getSystemService(InputMethodManager.class);
            if (im != null) in.post(() -> im.showSoftInput(in, 0));
        });
        d.show();
    }

    private void submitChat(String raw) {
        String msg = raw == null ? "" : raw.trim();
        if (!msg.isEmpty() && overlay != null) overlay.sendChat(msg);
    }

    private void confirmDisconnect() {
        boolean isHost = overlay != null && overlay.isHosting();
        new Sheet(getContext())
                .setTitle(isHost ? "Close room?" : "Disconnect from room?")
                .setMessage(isHost ? "All connected players will be disconnected."
                        : "Your multiplayer connection in this game will end.")
                .setPositiveButton(isHost ? "Close room" : "Disconnect", (d, w) -> {
                    if (overlay != null) overlay.disconnect();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(VERTICAL);
        l.setBackground(Look.round(Look.ROW, Look.dp(c, 10)));
        int p = Look.dp(c, 10);
        l.setPadding(p, p, p, p);
        return l;
    }

    private static TextView sectionHead(Context c, String title) {
        TextView t = txt(c, title, 12, Look.TAN, true);
        t.setLetterSpacing(0.06f);
        return t;
    }

    private static TextView txt(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private static LayoutParams wrapGap(Context c, int bottomDp) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Look.dp(c, bottomDp);
        return lp;
    }
}
