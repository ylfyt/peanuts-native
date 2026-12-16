package dev.peanuts.eden;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Bundle;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import dev.nxnative.android.R;
import dev.peanuts.ui.PUi;
import dev.peanuts.ui.Sheet;
import dev.peanuts.ui.Toasts;

/**
 * Full-screen Eden Room Connect & Live Lobby (Players + Chat).
 * Pressing Back returns to the Library while keeping {@link EdenRoomService} connected in the background.
 */
public final class EdenLobbyActivity extends Activity implements EdenRoomService.Listener {
    private LinearLayout root;
    private LinearLayout headerRow;
    private TextView headerStatusChip;
    private Button disconnectBtn;

    // Connect form views (shown when OFF / FAILED)
    private ScrollView connectScroll;
    private LinearLayout connectCard;
    private TextView connectErrorBox;
    private EditText hostIn, portIn, userIn, passIn;
    private Button connectBtn;

    // Live lobby views (shown when CONNECTING / CONNECTED / RECONNECTING)
    private LinearLayout lobbyRoot;
    private LinearLayout portraitTabs;
    private PUi.Segmented portraitSeg;
    private LinearLayout playersCard;
    private LinearLayout playersList;
    private TextView playersTitle;
    private LinearLayout chatCard;
    private ScrollView chatScroll;
    private LinearLayout chatList;
    private EditText chatIn;
    private Button sendBtn;

    private boolean wideLayout;
    private int portraitTab; // 0 = Chat, 1 = Players
    private long lastRenderedVersion = -1;
    private int lastState = -1;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(PUi.col(this, R.color.bn_bg));

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        frame.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        frame.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            int side = PUi.dp(this, getResources().getConfiguration().screenWidthDp < 360 ? 14 : 20);
            root.setPadding(side + i.left, i.top + PUi.dp(this, 8), side + i.right, i.bottom + PUi.dp(this, 12));
            return in;
        });

        buildHeader();
        buildConnectForm();
        buildLobbyView();
        setContentView(frame);
        frame.requestApplyInsets();
    }

    @Override protected void onStart() {
        super.onStart();
        EdenRoomService.addListener(this);
    }

    @Override protected void onStop() {
        EdenRoomService.removeListener(this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (isFinishing()) EdenRoomService.clearFailure();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyLobbyOrientation();
    }

    private void buildHeader() {
        LinearLayout trailing = PUi.row(this);
        headerStatusChip = PUi.chip(this, "");
        headerStatusChip.setVisibility(View.GONE);
        trailing.addView(headerStatusChip);

        disconnectBtn = PUi.button(this, "Disconnect", PUi.Kind.DANGER, v -> EdenRoomService.disconnect(this));
        LinearLayout.LayoutParams dlp = PUi.wrap();
        dlp.leftMargin = PUi.dp(this, 8);
        disconnectBtn.setVisibility(View.GONE);
        trailing.addView(disconnectBtn, dlp);

        headerRow = PUi.header(this, PUi.back(this, v -> finish()), "Eden Room", trailing);
        root.addView(headerRow, PUi.fill());
    }

    private EditText makeField(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(PUi.col(this, R.color.bn_text_2));
        e.setTextColor(PUi.col(this, R.color.bn_text));
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setBackground(PUi.round(PUi.col(this, R.color.bn_tint), PUi.dp(this, 12), PUi.col(this, R.color.bn_card_stroke), PUi.dp(this, 1)));
        int hp = PUi.dp(this, 12), vp = PUi.dp(this, 10);
        e.setPadding(hp, vp, hp, vp);
        return e;
    }

    private void buildConnectForm() {
        connectScroll = new ScrollView(this);
        connectScroll.setFillViewport(true);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        connectScroll.addView(wrap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        connectCard = PUi.card(this);
        LinearLayout card = connectCard;
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = PUi.dp(this, 10);
        wrap.addView(card, clp);

        PUi.add(card, PUi.body(this, "Connect to an Eden multiplayer room (PC or Android). Stays connected in the background when you return to the Library or launch a game."), 0);

        connectErrorBox = PUi.text(this, "", 13, R.color.bn_danger, 600);
        connectErrorBox.setBackground(PUi.round(PUi.col(this, R.color.bn_danger_tint), PUi.dp(this, 12), 0, 0));
        connectErrorBox.setPadding(PUi.dp(this, 12), PUi.dp(this, 10), PUi.dp(this, 12), PUi.dp(this, 10));
        connectErrorBox.setVisibility(View.GONE);
        PUi.add(card, connectErrorBox, 12);

        EdenRoomConfig saved = EdenRoom.read(this);

        PUi.add(card, Sheet.heading(this, "Host IP or domain"), 14);
        hostIn = makeField("e.g. 192.168.1.50, 100.x.x.x, or room.example.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        hostIn.setText(saved.host);
        PUi.add(card, hostIn, 6);

        PUi.add(card, Sheet.heading(this, "Port"), 12);
        portIn = makeField(String.valueOf(EdenRoomConfig.DEFAULT_PORT), InputType.TYPE_CLASS_NUMBER);
        portIn.setText(String.valueOf(saved.port));
        PUi.add(card, portIn, 6);

        PUi.add(card, Sheet.heading(this, "Username"), 12);
        userIn = makeField("4-20 chars (blank = auto)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        userIn.setText(saved.username);
        PUi.add(card, userIn, 6);

        PUi.add(card, Sheet.heading(this, "Password (optional)"), 12);
        passIn = makeField("Leave blank if room has no password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        passIn.setText(saved.password);
        PUi.add(card, passIn, 6);

        connectBtn = PUi.button(this, "Connect", PUi.Kind.PRIMARY, v -> submitConnect());
        PUi.add(card, connectBtn, 16);

        root.addView(connectScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void buildLobbyView() {
        lobbyRoot = new LinearLayout(this);
        lobbyRoot.setOrientation(LinearLayout.VERTICAL);
        lobbyRoot.setVisibility(View.GONE);

        portraitTabs = new LinearLayout(this);
        portraitTabs.setOrientation(LinearLayout.VERTICAL);
        portraitSeg = Sheet.tabs(this, new String[]{"Chat", "Players (0)"}, 0, idx -> {
            portraitTab = idx;
            updateTabVisibility();
        });
        portraitTabs.addView(portraitSeg, PUi.fill());
        LinearLayout.LayoutParams tlp = PUi.fill();
        tlp.topMargin = PUi.dp(this, 8);
        tlp.bottomMargin = PUi.dp(this, 8);
        lobbyRoot.addView(portraitTabs, tlp);

        LinearLayout split = new LinearLayout(this);
        split.setOrientation(LinearLayout.HORIZONTAL);
        lobbyRoot.addView(split, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Players panel
        playersCard = PUi.card(this);
        int cp = PUi.dp(this, 14);
        playersCard.setPadding(cp, cp, cp, cp);
        playersTitle = PUi.heading(this, "Players");
        PUi.add(playersCard, playersTitle, 0);
        View div = PUi.divider(this);
        LinearLayout.LayoutParams divLp = (LinearLayout.LayoutParams) div.getLayoutParams();
        divLp.topMargin = PUi.dp(this, 8);
        divLp.bottomMargin = PUi.dp(this, 6);
        playersCard.addView(div, divLp);
        ScrollView pScroll = new ScrollView(this);
        pScroll.setFillViewport(true);
        playersList = new LinearLayout(this);
        playersList.setOrientation(LinearLayout.VERTICAL);
        pScroll.addView(playersList, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        playersCard.addView(pScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Chat panel
        chatCard = PUi.card(this);
        chatCard.setPadding(cp, cp, cp, cp);
        chatScroll = new ScrollView(this);
        chatScroll.setFillViewport(true);
        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatScroll.addView(chatList, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        chatCard.addView(chatScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout sendRow = PUi.row(this);
        LinearLayout.LayoutParams srlp = PUi.fill();
        srlp.topMargin = PUi.dp(this, 8);
        chatIn = makeField("Message the room…", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        chatIn.setImeOptions(EditorInfo.IME_ACTION_SEND);
        chatIn.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendChat(); return true; }
            return false;
        });
        sendBtn = PUi.button(this, "Send", PUi.Kind.PRIMARY, v -> sendChat());
        LinearLayout.LayoutParams blp = PUi.wrap();
        blp.leftMargin = PUi.dp(this, 8);
        sendRow.addView(chatIn, PUi.weight());
        sendRow.addView(sendBtn, blp);
        chatCard.addView(sendRow, srlp);

        split.addView(playersCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.36f));
        split.addView(chatCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.64f));

        root.addView(lobbyRoot, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        applyLobbyOrientation();
    }

    private void applyLobbyOrientation() {
        Configuration cfg = getResources().getConfiguration();
        wideLayout = cfg.screenWidthDp >= 600;
        if (connectCard != null) {
            LinearLayout.LayoutParams fcl = (LinearLayout.LayoutParams) connectCard.getLayoutParams();
            fcl.width = wideLayout ? PUi.dp(this, 540) : ViewGroup.LayoutParams.MATCH_PARENT;
            connectCard.setLayoutParams(fcl);
        }
        if (wideLayout) {
            portraitTabs.setVisibility(View.GONE);
            playersCard.setVisibility(View.VISIBLE);
            chatCard.setVisibility(View.VISIBLE);
            LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) playersCard.getLayoutParams();
            plp.width = 0; plp.weight = 0.36f; plp.rightMargin = PUi.dp(this, 10);
            playersCard.setLayoutParams(plp);
            LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) chatCard.getLayoutParams();
            clp.width = 0; clp.weight = 0.64f;
            chatCard.setLayoutParams(clp);
        } else {
            portraitTabs.setVisibility(View.VISIBLE);
            LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) playersCard.getLayoutParams();
            plp.width = 0; plp.weight = 1f; plp.rightMargin = 0;
            playersCard.setLayoutParams(plp);
            LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) chatCard.getLayoutParams();
            clp.width = 0; clp.weight = 1f;
            chatCard.setLayoutParams(clp);
            updateTabVisibility();
        }
    }

    private void updateTabVisibility() {
        if (wideLayout) return;
        chatCard.setVisibility(portraitTab == 0 ? View.VISIBLE : View.GONE);
        playersCard.setVisibility(portraitTab == 1 ? View.VISIBLE : View.GONE);
    }

    private void submitConnect() {
        String h = hostIn.getText().toString();
        String pRaw = portIn.getText().toString();
        String u = userIn.getText().toString();
        String pw = passIn.getText().toString();

        String hErr = EdenRoomConfig.hostError(h);
        if (hErr != null) { hostIn.setError(hErr); hostIn.requestFocus(); return; }
        String pErr = EdenRoomConfig.portError(pRaw);
        if (pErr != null) { portIn.setError(pErr); portIn.requestFocus(); return; }
        String uErr = EdenRoomConfig.usernameError(u);
        if (uErr != null) { userIn.setError(uErr); userIn.requestFocus(); return; }
        String pwErr = EdenRoomConfig.passwordError(pw);
        if (pwErr != null) { passIn.setError(pwErr); passIn.requestFocus(); return; }

        EdenRoomConfig form = new EdenRoomConfig(false, h, EdenRoomConfig.parsePort(pRaw), u, pw);
        EdenRoom.save(this, form);
        EdenRoomService.connect(this, form.host, form.port, form.username, form.password);
    }

    private void sendChat() {
        String msg = chatIn.getText().toString().trim();
        if (msg.isEmpty()) return;
        if (!EdenRoomService.sendChat(msg)) {
            Toasts.makeText(this, "Not connected to room.", Toast.LENGTH_SHORT).show();
            return;
        }
        chatIn.setText("");
    }

    @Override public void onLobbyState(EdenLobbyState s) {
        if (isFinishing() || isDestroyed()) return;
        boolean sessionOpen = s.isSessionOpen();

        connectScroll.setVisibility(sessionOpen ? View.GONE : View.VISIBLE);
        lobbyRoot.setVisibility(sessionOpen ? View.VISIBLE : View.GONE);
        disconnectBtn.setVisibility(sessionOpen ? View.VISIBLE : View.GONE);

        if (!sessionOpen) {
            setHeaderTitle("Eden Room");
            headerStatusChip.setVisibility(View.GONE);
            if (!s.error.isEmpty()) {
                connectErrorBox.setText(s.error);
                connectErrorBox.setVisibility(View.VISIBLE);
            } else {
                connectErrorBox.setVisibility(View.GONE);
            }
            connectBtn.setEnabled(true);
            return;
        }

        String roomTitle = !s.roomName.isEmpty() ? s.roomName : (!s.address.isEmpty() ? s.address : "Eden Room");
        setHeaderTitle(roomTitle);
        headerStatusChip.setVisibility(View.VISIBLE);
        if (s.state == EdenLobbyState.CONNECTED) {
            headerStatusChip.setText(s.slots > 0 ? s.members.size() + "/" + s.slots + " online" : s.members.size() + " online");
            headerStatusChip.setTextColor(PUi.col(this, R.color.bn_leaf));
        } else if (s.state == EdenLobbyState.RECONNECTING) {
            headerStatusChip.setText("Reconnecting…");
            headerStatusChip.setTextColor(PUi.col(this, R.color.bn_accent));
        } else {
            headerStatusChip.setText("Connecting…");
            headerStatusChip.setTextColor(PUi.col(this, R.color.bn_accent));
        }

        boolean joined = s.state == EdenLobbyState.CONNECTED;
        chatIn.setEnabled(joined);
        sendBtn.setEnabled(joined);
        chatIn.setHint(joined ? "Message the room…" : "Waiting for connection…");

        if (s.version == lastRenderedVersion && s.state == lastState) return;
        lastRenderedVersion = s.version;
        lastState = s.state;

        renderMembers(s);
        renderChat(s);
    }

    private void setHeaderTitle(String title) {
        View c = headerRow.getChildCount() > 1 ? headerRow.getChildAt(1) : null;
        if (c instanceof TextView) ((TextView) c).setText(title);
    }

    private void renderMembers(EdenLobbyState s) {
        playersTitle.setText("Players (" + s.members.size() + (s.slots > 0 ? "/" + s.slots : "") + ")");
        if (portraitSeg != null && portraitSeg.getChildCount() > 1 && portraitSeg.getChildAt(1) instanceof TextView) {
            ((TextView) portraitSeg.getChildAt(1)).setText("Players (" + s.members.size() + ")");
        }
        playersList.removeAllViews();
        if (s.members.isEmpty()) {
            PUi.add(playersList, PUi.small(this, s.state == EdenLobbyState.CONNECTING ? "Joining room…" : "No players visible yet."), 8);
            return;
        }
        for (EdenLobbyState.Member m : s.members) {
            LinearLayout row = PUi.inner(this, R.color.bn_tint);
            row.setPadding(PUi.dp(this, 10), PUi.dp(this, 8), PUi.dp(this, 10), PUi.dp(this, 8));
            TextView name = PUi.text(this, m.nick, 14, R.color.bn_text, 700);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, PUi.fill());
            String gameText = !m.gameName.isEmpty() ? "Playing " + m.gameDisplay() : "In lobby";
            TextView game = PUi.small(this, gameText);
            game.setSingleLine(true);
            game.setEllipsize(TextUtils.TruncateAt.END);
            PUi.add(row, game, 2);
            PUi.add(playersList, row, 6);
        }
    }

    private void renderChat(EdenLobbyState s) {
        boolean atBottom = chatScroll.getChildCount() == 0
                || chatScroll.getScrollY() + chatScroll.getHeight() >= chatScroll.getChildAt(0).getHeight() - PUi.dp(this, 48);
        chatList.removeAllViews();
        if (s.chat.isEmpty()) {
            PUi.add(chatList, PUi.small(this, "No messages yet."), 6);
            return;
        }
        for (EdenLobbyState.ChatItem c : s.chat) {
            TextView tv = new TextView(this);
            tv.setTextSize(14);
            tv.setLineSpacing(0, 1.15f);
            String tp = c.timePrefix();
            if (c.system) {
                tv.setText(tp + c.text);
                tv.setTextColor(PUi.col(this, R.color.bn_text_2));
                tv.setTypeface(PUi.face(500));
            } else {
                SpannableStringBuilder sb = new SpannableStringBuilder();
                if (!tp.isEmpty()) sb.append(tp);
                int start = sb.length();
                sb.append(c.sender).append(": ");
                sb.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(PUi.col(this, R.color.bn_accent)), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.append(c.text);
                tv.setText(sb);
                tv.setTextColor(PUi.col(this, R.color.bn_text));
            }
            PUi.add(chatList, tv, 6);
        }
        if (atBottom) chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }
}
