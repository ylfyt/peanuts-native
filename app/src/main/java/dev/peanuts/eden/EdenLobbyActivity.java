package dev.peanuts.eden;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import dev.peanuts.app.R;
import dev.peanuts.ui.PUi;
import dev.peanuts.ui.Sheet;
import dev.peanuts.ui.Toasts;

/**
 * Full-screen Eden Room Connect, Recent Rooms, on-demand Public Room Browser, and Live Lobby (Players + Chat).
 * Pressing Back returns to the Library while keeping {@link EdenRoomService} connected in the background.
 */
public final class EdenLobbyActivity extends Activity implements EdenRoomService.Listener {
    private static final AtomicLong PING_GEN = new AtomicLong();
    private static final int PING_TIMEOUT_MS = 2500;

    private final ExecutorService httpExec = Executors.newSingleThreadExecutor();
    private final ExecutorService pingExec = Executors.newFixedThreadPool(2);

    private LinearLayout root;
    private LinearLayout headerRow;
    private TextView headerStatusChip;
    private ImageView disconnectBtn;
    private ImageView publicUrlBtn;
    private Button publicRefreshBtn;

    // Connect form & Recent rooms views (shown when not in lobby and not browsing public rooms)
    private ScrollView connectScroll;
    private LinearLayout connectCard;
    private TextView connectErrorBox;
    private EditText hostIn, portIn, userIn, passIn;
    private Button connectBtn, browseBtn, directPingBtn;
    private TextView directPingText;
    private boolean directPinging;
    private LinearLayout recentCard;
    private LinearLayout recentList;

    // Public room browser views (off by default; opened via "Browse public rooms")
    private LinearLayout publicRoot;
    private TextView publicConnectErrorBox;
    private EditText publicSearchIn;
    private ImageView publicSearchClearBtn;
    private TextView publicOpenChip, publicNotFullChip, publicCountText;
    private LinearLayout publicStatusBox;
    private ListView publicListView;
    private PublicRoomAdapter publicAdapter;
    private boolean browsingPublic;
    private boolean publicOpenOnly;
    private boolean publicNotFullOnly;
    private boolean publicLoading;
    private boolean publicLoaded;
    private boolean returnToPublicOnLeave;
    private String publicError;
    private int publicFetchGen;
    private List<EdenPublicRoom> publicRooms = Collections.emptyList();
    private List<EdenPublicRoom> filteredPublicRooms = Collections.emptyList();

    // Unified Public room confirm modal (with inline Connect loading + error)
    private AlertDialog publicConfirmDialog;
    private EditText publicModalUserIn, publicModalPassIn;
    private TextView publicModalErrorBox, publicModalLoadingText, publicModalPingText;
    private View publicModalLoadingRow;
    private Button publicModalConnectBtn, publicModalRePingBtn;
    private boolean publicModalConnecting, publicModalPinging;

    // Connecting popup for Direct Connect and 1-tap Recent rooms (and backgrounded resume fallback)
    private AlertDialog connectingDialog;
    private TextView connectingMsg;
    private String connectingLabel = "";

    // Live lobby views (shown only when CONNECTED or RECONNECTING)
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
    private boolean lastInLobby;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(PUi.col(this, R.color.pn_bg));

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
        buildPublicView();
        buildLobbyView();
        setContentView(frame);
        frame.requestApplyInsets();
    }

    @Override protected void onStart() {
        super.onStart();
        refreshRecents();
        EdenRoomService.addListener(this);
    }

    @Override protected void onStop() {
        cancelDirectPing(false);
        dismissPublicConfirmDialog();
        dismissConnectingDialog();
        EdenRoomService.removeListener(this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        cancelDirectPing(false);
        dismissPublicConfirmDialog();
        dismissConnectingDialog();
        publicFetchGen++;
        httpExec.shutdownNow();
        pingExec.shutdownNow();
        if (isFinishing()) EdenRoomService.clearFailure();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (browsingPublic && !isInLobby(EdenRoomService.current())) {
            setPublicBrowse(false);
            return;
        }
        super.onBackPressed();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyLobbyOrientation();
    }

    private static boolean isInLobby(EdenLobbyState s) {
        return s != null && (s.state == EdenLobbyState.CONNECTED || s.state == EdenLobbyState.RECONNECTING);
    }

    private void buildHeader() {
        LinearLayout trailing = PUi.row(this);
        headerStatusChip = PUi.chip(this, "");
        headerStatusChip.setVisibility(View.GONE);
        trailing.addView(headerStatusChip);

        disconnectBtn = PUi.iconButton(this, R.drawable.ic_close, "Disconnect", PUi.Kind.DANGER,
                v -> EdenRoomService.disconnect(this));
        disconnectBtn.setImageDrawable(PUi.icon(this, R.drawable.ic_close, R.color.pn_danger));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(PUi.dp(this, 44), PUi.dp(this, 44));
        dlp.leftMargin = PUi.dp(this, 8);
        disconnectBtn.setVisibility(View.GONE);
        trailing.addView(disconnectBtn, dlp);

        publicUrlBtn = PUi.iconButton(this, R.drawable.ic_settings, "Lobby URL", PUi.Kind.TONAL, v -> openUrlSheet());
        publicUrlBtn.setVisibility(View.GONE);
        trailing.addView(publicUrlBtn);

        publicRefreshBtn = PUi.button(this, "Refresh", PUi.Kind.TONAL, v -> fetchPublicRooms());
        LinearLayout.LayoutParams rlp = PUi.wrap();
        rlp.leftMargin = PUi.dp(this, 8);
        publicRefreshBtn.setVisibility(View.GONE);
        trailing.addView(publicRefreshBtn, rlp);

        headerRow = PUi.header(this, PUi.back(this, v -> {
            if (browsingPublic && !isInLobby(EdenRoomService.current())) {
                setPublicBrowse(false);
            } else {
                finish();
            }
        }), "Eden Room", trailing);
        root.addView(headerRow, PUi.fill());
    }

    private EditText makeField(String hint, int inputType) {
        EditText e = new EditText(this);
        styleFieldView(e, hint, inputType);
        e.setBackground(PUi.round(PUi.col(this, R.color.pn_tint), PUi.dp(this, 12), PUi.col(this, R.color.pn_card_stroke), PUi.dp(this, 1)));
        int hp = PUi.dp(this, 12), vp = PUi.dp(this, 9);
        e.setPadding(hp, vp, hp, vp);
        return e;
    }

    private void styleFieldView(EditText e, String hint, int inputType) {
        e.setHint(hint);
        e.setHintTextColor(PUi.col(this, R.color.pn_text_2));
        e.setTextColor(PUi.col(this, R.color.pn_text));
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setInputType(inputType);
    }

    private TextView makeErrorBanner() {
        TextView tv = PUi.text(this, "", 13, R.color.pn_danger, 600);
        tv.setBackground(PUi.round(PUi.col(this, R.color.pn_danger_tint), PUi.dp(this, 12), 0, 0));
        tv.setPadding(PUi.dp(this, 12), PUi.dp(this, 10), PUi.dp(this, 12), PUi.dp(this, 10));
        tv.setVisibility(View.GONE);
        return tv;
    }

    private ImageView makeLockIcon() {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(PUi.icon(this, R.drawable.ic_lock, R.color.pn_text_2));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("Password required");
        iv.setLayoutParams(new LinearLayout.LayoutParams(PUi.dp(this, 16), PUi.dp(this, 16)));
        return iv;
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

        connectErrorBox = makeErrorBanner();
        PUi.add(card, connectErrorBox, 10);

        EdenRoomConfig saved = EdenRoom.read(this);

        // Host (2) : Port (1) compact row
        LinearLayout hostPortRow = new LinearLayout(this);
        hostPortRow.setOrientation(LinearLayout.HORIZONTAL);
        hostPortRow.setGravity(Gravity.TOP);

        LinearLayout hostCol = new LinearLayout(this);
        hostCol.setOrientation(LinearLayout.VERTICAL);
        PUi.add(hostCol, Sheet.heading(this, "Host IP or domain"), 0);
        hostIn = makeField("IP or domain",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        hostIn.setText(saved.host);
        PUi.add(hostCol, hostIn, 4);
        LinearLayout.LayoutParams hColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f);
        hColLp.rightMargin = PUi.dp(this, 8);
        hostPortRow.addView(hostCol, hColLp);

        LinearLayout portCol = new LinearLayout(this);
        portCol.setOrientation(LinearLayout.VERTICAL);
        PUi.add(portCol, Sheet.heading(this, "Port"), 0);
        portIn = makeField(String.valueOf(EdenRoomConfig.DEFAULT_PORT), InputType.TYPE_CLASS_NUMBER);
        portIn.setText(String.valueOf(saved.port));
        PUi.add(portCol, portIn, 4);
        hostPortRow.addView(portCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        PUi.add(card, hostPortRow, 12);

        TextWatcher pingClearWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                cancelDirectPing(true);
            }
        };
        hostIn.addTextChangedListener(pingClearWatcher);
        portIn.addTextChangedListener(pingClearWatcher);

        PUi.add(card, Sheet.heading(this, "Username"), 10);
        userIn = makeField("4-20 chars (blank = auto)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        userIn.setText(saved.username);
        PUi.add(card, userIn, 4);

        PUi.add(card, Sheet.heading(this, "Password (optional)"), 10);
        passIn = makeField("Leave blank if room has no password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        passIn.setText(saved.password);
        PUi.add(card, passIn, 4);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        connectBtn = PUi.button(this, "Connect", PUi.Kind.PRIMARY, v -> submitConnect());
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f);
        cblp.rightMargin = PUi.dp(this, 8);
        actionRow.addView(connectBtn, cblp);
        directPingBtn = PUi.button(this, "Ping", PUi.Kind.TONAL, v -> startDirectPing());
        actionRow.addView(directPingBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        PUi.add(card, actionRow, 14);

        directPingText = PUi.small(this, "");
        directPingText.setVisibility(View.GONE);
        PUi.add(card, directPingText, 6);

        browseBtn = PUi.button(this, "Browse public rooms", PUi.Kind.TONAL, v -> openPublicBrowse());
        PUi.add(card, browseBtn, 8);

        recentCard = PUi.card(this);
        PUi.add(recentCard, PUi.heading(this, "Recent rooms"), 0);
        recentList = new LinearLayout(this);
        recentList.setOrientation(LinearLayout.VERTICAL);
        PUi.add(recentCard, recentList, 10);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = PUi.dp(this, 12);
        rlp.bottomMargin = PUi.dp(this, 12);
        recentCard.setVisibility(View.GONE);
        wrap.addView(recentCard, rlp);

        root.addView(connectScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void buildPublicView() {
        publicRoot = new LinearLayout(this);
        publicRoot.setOrientation(LinearLayout.VERTICAL);
        publicRoot.setVisibility(View.GONE);

        publicConnectErrorBox = makeErrorBanner();
        LinearLayout.LayoutParams celp = PUi.fill();
        celp.topMargin = PUi.dp(this, 8);
        publicRoot.addView(publicConnectErrorBox, celp);

        LinearLayout searchBox = PUi.row(this);
        searchBox.setBackground(PUi.round(PUi.col(this, R.color.pn_tint), PUi.dp(this, 12), PUi.col(this, R.color.pn_card_stroke), PUi.dp(this, 1)));
        publicSearchIn = new EditText(this);
        styleFieldView(publicSearchIn, "Search room, game, or player…",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        publicSearchIn.setBackground(null);
        publicSearchIn.setPadding(PUi.dp(this, 12), PUi.dp(this, 9), PUi.dp(this, 4), PUi.dp(this, 9));
        publicSearchIn.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBox.addView(publicSearchIn, PUi.weight());

        publicSearchClearBtn = PUi.iconButton(this, R.drawable.ic_close, "Clear search", PUi.Kind.QUIET,
                v -> publicSearchIn.setText(""));
        publicSearchClearBtn.setImageDrawable(PUi.icon(this, R.drawable.ic_close, R.color.pn_text_2));
        publicSearchClearBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
        clp.rightMargin = PUi.dp(this, 4);
        searchBox.addView(publicSearchClearBtn, clp);

        publicSearchIn.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                publicSearchClearBtn.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                renderPublicRooms();
            }
        });
        LinearLayout.LayoutParams slp = PUi.fill();
        slp.topMargin = PUi.dp(this, 8);
        publicRoot.addView(searchBox, slp);

        LinearLayout filters = PUi.row(this);
        LinearLayout.LayoutParams flp = PUi.fill();
        flp.topMargin = PUi.dp(this, 8);
        flp.bottomMargin = PUi.dp(this, 8);

        publicOpenChip = PUi.chip(this, "Open");
        publicOpenChip.setClickable(true);
        publicOpenChip.setFocusable(true);
        publicOpenChip.setOnClickListener(v -> {
            publicOpenOnly = !publicOpenOnly;
            styleFilterChips();
            renderPublicRooms();
        });
        filters.addView(publicOpenChip);

        publicNotFullChip = PUi.chip(this, "Not full");
        publicNotFullChip.setClickable(true);
        publicNotFullChip.setFocusable(true);
        LinearLayout.LayoutParams nflp = PUi.wrap();
        nflp.leftMargin = PUi.dp(this, 8);
        publicNotFullChip.setOnClickListener(v -> {
            publicNotFullOnly = !publicNotFullOnly;
            styleFilterChips();
            renderPublicRooms();
        });
        filters.addView(publicNotFullChip, nflp);

        publicCountText = PUi.small(this, "");
        publicCountText.setGravity(Gravity.END);
        filters.addView(publicCountText, PUi.weight());
        publicRoot.addView(filters, flp);
        styleFilterChips();

        FrameLayout body = new FrameLayout(this);
        publicStatusBox = new LinearLayout(this);
        publicStatusBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(publicStatusBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        publicListView = new ListView(this);
        publicListView.setDivider(null);
        publicListView.setDividerHeight(PUi.dp(this, 8));
        publicListView.setSelector(android.R.color.transparent);
        publicListView.setClipToPadding(false);
        publicListView.setPadding(0, 0, 0, PUi.dp(this, 8));
        publicAdapter = new PublicRoomAdapter();
        publicListView.setAdapter(publicAdapter);
        publicListView.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < filteredPublicRooms.size()) {
                onPublicRoomClicked(filteredPublicRooms.get(pos));
            }
        });
        publicListView.setVisibility(View.GONE);
        body.addView(publicListView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        publicRoot.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        root.addView(publicRoot, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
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
        int formW = wideLayout ? PUi.dp(this, 540) : ViewGroup.LayoutParams.MATCH_PARENT;
        if (connectCard != null) {
            LinearLayout.LayoutParams fcl = (LinearLayout.LayoutParams) connectCard.getLayoutParams();
            fcl.width = formW;
            connectCard.setLayoutParams(fcl);
        }
        if (recentCard != null) {
            LinearLayout.LayoutParams rcl = (LinearLayout.LayoutParams) recentCard.getLayoutParams();
            rcl.width = formW;
            recentCard.setLayoutParams(rcl);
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

        cancelDirectPing(false);
        EdenRoomConfig form = new EdenRoomConfig(h, EdenRoomConfig.parsePort(pRaw), u, pw);
        returnToPublicOnLeave = false;
        connectingLabel = form.host + ":" + form.port;
        EdenRoom.save(this, form);
        EdenRoomService.connect(this, form.host, form.port, form.username, form.password, false);
    }

    private void connectFromRecent(EdenRecentRooms.Entry e) {
        EdenRoomService.clearFailure();
        String u = userIn.getText().toString();
        String uErr = EdenRoomConfig.usernameError(u);
        if (uErr != null) {
            userIn.setError(uErr);
            userIn.requestFocus();
            return;
        }
        String pwErr = EdenRoomConfig.passwordError(e.password);
        if (pwErr != null) {
            Toasts.makeText(this, pwErr, Toast.LENGTH_SHORT).show();
            return;
        }
        cancelDirectPing(false);
        returnToPublicOnLeave = false;
        connectingLabel = e.displayName();
        EdenRoomService.connect(this, e.host, e.port, u.trim(), e.password, e.isPublic);
    }

    private void fillFormFromRecent(EdenRecentRooms.Entry e) {
        EdenRoomService.clearFailure();
        cancelDirectPing(true);
        hostIn.setText(e.host);
        hostIn.setError(null);
        portIn.setText(String.valueOf(e.port));
        portIn.setError(null);
        passIn.setText(e.password);
        passIn.setError(null);
        connectScroll.smoothScrollTo(0, 0);
        hostIn.requestFocus();
        hostIn.setSelection(hostIn.getText().length());
    }

    private void openPublicBrowse() {
        cancelDirectPing(false);
        EdenRoomService.clearFailure();
        setPublicBrowse(true);
        if ((!publicLoaded || publicError != null) && !publicLoading) {
            fetchPublicRooms();
        }
    }

    private void setPublicBrowse(boolean show) {
        if (!show) {
            EdenRoomService.clearFailure();
            returnToPublicOnLeave = false;
        }
        browsingPublic = show;
        applyDisconnectedModeUi(EdenRoomService.current());
    }

    private void showConnectingDialog(EdenLobbyState s) {
        if (isFinishing() || isDestroyed()) return;
        String target = !connectingLabel.isEmpty() ? connectingLabel : (s.address != null && !s.address.isEmpty() ? s.address : "room");
        String msgText = "Connecting to " + target + "…";
        if (connectingDialog != null && connectingDialog.isShowing()) {
            if (connectingMsg != null) connectingMsg.setText(msgText);
            return;
        }
        Sheet.Body body = new Sheet.Body(this);
        LinearLayout row = PUi.row(this);
        ProgressBar pb = new ProgressBar(this);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(PUi.dp(this, 24), PUi.dp(this, 24));
        pblp.rightMargin = PUi.dp(this, 12);
        row.addView(pb, pblp);
        connectingMsg = PUi.body(this, msgText);
        row.addView(connectingMsg, PUi.weight());
        body.add(row, 0);

        AlertDialog d = new Sheet(this)
                .setTitle("Joining room")
                .setView(body)
                .setCancelable(true)
                .setOnCancelListener(x -> EdenRoomService.disconnect(this))
                .setNegativeButton("Cancel", (x, w) -> EdenRoomService.disconnect(this))
                .create();
        d.setCanceledOnTouchOutside(false);
        d.show();
        connectingDialog = d;
    }

    private void dismissConnectingDialog() {
        if (connectingDialog != null) {
            if (connectingDialog.isShowing()) connectingDialog.dismiss();
            connectingDialog = null;
        }
        connectingMsg = null;
    }

    private void fetchPublicRooms() {
        EdenRoomService.clearFailure();
        final int gen = ++publicFetchGen;
        final String url = EdenRoom.readLobbyUrl(this);
        publicLoading = true;
        publicError = null;
        if (publicRefreshBtn != null) publicRefreshBtn.setEnabled(false);
        renderPublicRooms();
        httpExec.execute(() -> {
            List<EdenPublicRoom> loaded = null;
            String err = null;
            try {
                loaded = EdenPublicLobbyFetch.fetch(url);
            } catch (Exception e) {
                err = e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage() : "Could not load public rooms.";
            }
            final List<EdenPublicRoom> res = loaded;
            final String fErr = err;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || gen != publicFetchGen) return;
                publicLoading = false;
                if (publicRefreshBtn != null) publicRefreshBtn.setEnabled(true);
                if (fErr != null) {
                    publicError = fErr;
                } else {
                    publicError = null;
                    publicLoaded = true;
                    publicRooms = res != null ? res : Collections.emptyList();
                }
                renderPublicRooms();
            });
        });
    }

    private void styleFilterChips() {
        styleFilterChip(publicOpenChip, publicOpenOnly);
        styleFilterChip(publicNotFullChip, publicNotFullOnly);
    }

    private void styleFilterChip(TextView chip, boolean active) {
        int bg = PUi.col(this, active ? R.color.pn_primary : R.color.pn_tint);
        int fg = PUi.col(this, active ? R.color.pn_on_primary : R.color.pn_text_2);
        chip.setBackground(PUi.round(bg, PUi.dp(this, 999), 0, 0));
        chip.setTextColor(fg);
    }

    private void renderPublicRooms() {
        publicStatusBox.removeAllViews();
        if (publicLoading) {
            publicCountText.setText("");
            filteredPublicRooms = Collections.emptyList();
            publicAdapter.notifyDataSetChanged();
            publicListView.setVisibility(View.GONE);
            publicStatusBox.setVisibility(View.VISIBLE);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER_HORIZONTAL);
            box.setPadding(PUi.dp(this, 16), PUi.dp(this, 32), PUi.dp(this, 16), PUi.dp(this, 16));
            ProgressBar pb = new ProgressBar(this);
            box.addView(pb, PUi.wrap());
            PUi.add(box, PUi.body(this, "Loading public rooms..."), 12, PUi.wrap());
            PUi.add(box, PUi.small(this, EdenRoom.readLobbyUrl(this)), 4, PUi.wrap());
            publicStatusBox.addView(box, PUi.fill());
            return;
        }
        if (publicError != null) {
            publicCountText.setText("");
            filteredPublicRooms = Collections.emptyList();
            publicAdapter.notifyDataSetChanged();
            publicListView.setVisibility(View.GONE);
            publicStatusBox.setVisibility(View.VISIBLE);
            LinearLayout errCard = PUi.card(this);
            TextView msg = PUi.text(this, publicError, 14, R.color.pn_danger, 600);
            msg.setBackground(PUi.round(PUi.col(this, R.color.pn_danger_tint), PUi.dp(this, 12), 0, 0));
            msg.setPadding(PUi.dp(this, 12), PUi.dp(this, 10), PUi.dp(this, 12), PUi.dp(this, 10));
            errCard.addView(msg, PUi.fill());
            LinearLayout btns = PUi.pair(this,
                    PUi.button(this, "Retry", PUi.Kind.PRIMARY, v -> fetchPublicRooms()),
                    PUi.button(this, "Change URL", PUi.Kind.TONAL, v -> openUrlSheet()));
            PUi.add(errCard, btns, 12);
            PUi.add(publicStatusBox, errCard, 6);
            return;
        }

        filteredPublicRooms = EdenPublicRoom.filter(
                publicRooms, publicSearchIn.getText().toString(), publicOpenOnly, publicNotFullOnly);
        publicCountText.setText(filteredPublicRooms.size() + " / " + publicRooms.size());
        if (filteredPublicRooms.isEmpty()) {
            publicAdapter.notifyDataSetChanged();
            publicListView.setVisibility(View.GONE);
            publicStatusBox.setVisibility(View.VISIBLE);
            String emptyMsg = publicRooms.isEmpty() ? "No public rooms online right now." : "No rooms match your filter.";
            PUi.add(publicStatusBox, PUi.body(this, emptyMsg), 12);
            return;
        }

        publicStatusBox.setVisibility(View.GONE);
        publicListView.setVisibility(View.VISIBLE);
        publicAdapter.notifyDataSetChanged();
    }

    private static final class PublicRowHolder {
        final TextView name, count, sub;
        final ImageView lock;

        PublicRowHolder(TextView name, ImageView lock, TextView count, TextView sub) {
            this.name = name;
            this.lock = lock;
            this.count = count;
            this.sub = sub;
        }
    }

    private final class PublicRoomAdapter extends BaseAdapter {
        @Override public int getCount() { return filteredPublicRooms.size(); }
        @Override public Object getItem(int position) { return filteredPublicRooms.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            PublicRowHolder h;
            if (convertView == null) {
                LinearLayout card = PUi.card(EdenLobbyActivity.this);
                int cp = PUi.dp(EdenLobbyActivity.this, 14);
                card.setPadding(cp, PUi.dp(EdenLobbyActivity.this, 12), cp, PUi.dp(EdenLobbyActivity.this, 12));

                LinearLayout top = PUi.row(EdenLobbyActivity.this);
                TextView name = PUi.text(EdenLobbyActivity.this, "", 15, R.color.pn_text, 700);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(name, PUi.weight());

                ImageView lock = makeLockIcon();
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        PUi.dp(EdenLobbyActivity.this, 16), PUi.dp(EdenLobbyActivity.this, 16));
                llp.leftMargin = PUi.dp(EdenLobbyActivity.this, 6);
                top.addView(lock, llp);

                TextView count = PUi.chip(EdenLobbyActivity.this, "");
                LinearLayout.LayoutParams clp = PUi.wrap();
                clp.leftMargin = PUi.dp(EdenLobbyActivity.this, 6);
                top.addView(count, clp);

                card.addView(top, PUi.fill());

                TextView sub = PUi.small(EdenLobbyActivity.this, "");
                sub.setSingleLine(true);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                PUi.add(card, sub, 4);

                h = new PublicRowHolder(name, lock, count, sub);
                card.setTag(h);
                convertView = card;
            } else {
                h = (PublicRowHolder) convertView.getTag();
            }

            EdenPublicRoom r = filteredPublicRooms.get(position);
            h.name.setText(r.name);
            h.lock.setVisibility(r.hasPassword ? View.VISIBLE : View.GONE);
            h.count.setText(r.countLabel());
            h.count.setTextColor(PUi.col(EdenLobbyActivity.this, r.isFull() ? R.color.pn_danger : R.color.pn_leaf));
            h.sub.setText(PUi.joined(r.subtitleDisplay(), r.address + ":" + r.port));
            return convertView;
        }
    }

    private void onPublicRoomClicked(EdenPublicRoom r) {
        if (isFinishing() || isDestroyed()) return;
        dismissPublicConfirmDialog();
        EdenRoomService.clearFailure();
        applyDisconnectedModeUi(EdenRoomService.current());

        Sheet.Body body = new Sheet.Body(this);
        body.text(PUi.joined(r.subtitleDisplay(), r.countLabel(), r.address + ":" + r.port));

        LinearLayout pingRow = PUi.row(this);
        publicModalPingText = PUi.small(this, "Ping: checking…");
        pingRow.addView(publicModalPingText, PUi.weight());
        publicModalRePingBtn = PUi.button(this, "Re-ping", PUi.Kind.TONAL, v -> startPublicModalPing(r));
        publicModalRePingBtn.setTextSize(13);
        publicModalRePingBtn.setMinHeight(PUi.dp(this, 36));
        publicModalRePingBtn.setMinimumHeight(PUi.dp(this, 36));
        int rhp = PUi.dp(this, 12);
        publicModalRePingBtn.setPadding(rhp, 0, rhp, 0);
        publicModalRePingBtn.setEnabled(false);
        LinearLayout.LayoutParams rplp = PUi.wrap();
        rplp.leftMargin = PUi.dp(this, 10);
        pingRow.addView(publicModalRePingBtn, rplp);
        body.add(pingRow, Sheet.LABEL);

        publicModalErrorBox = makeErrorBanner();
        body.add(publicModalErrorBox, Sheet.LABEL);

        body.add(Sheet.heading(this, "Username"), Sheet.GROUP);
        publicModalUserIn = makeField("4-20 chars (blank = auto)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        publicModalUserIn.setText(userIn.getText().toString().trim());
        body.under(publicModalUserIn);

        if (r.hasPassword) {
            body.add(Sheet.heading(this, "Password"), Sheet.GROUP);
            publicModalPassIn = makeField("Room password",
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            publicModalPassIn.setImeOptions(EditorInfo.IME_ACTION_DONE);
            body.under(publicModalPassIn);
        } else {
            publicModalPassIn = null;
        }

        LinearLayout loadRow = PUi.row(this);
        ProgressBar pb = new ProgressBar(this);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(PUi.dp(this, 20), PUi.dp(this, 20));
        pblp.rightMargin = PUi.dp(this, 10);
        loadRow.addView(pb, pblp);
        publicModalLoadingText = PUi.small(this, "Connecting…");
        loadRow.addView(publicModalLoadingText, PUi.weight());
        loadRow.setVisibility(View.GONE);
        publicModalLoadingRow = loadRow;
        body.add(loadRow, Sheet.GROUP);

        AlertDialog d = new Sheet(this)
                .setTitle(r.name)
                .setView(body)
                .setPositiveButton("Connect", null)
                .setNegativeButton("Cancel", null)
                .setCancelable(true)
                .create();
        d.setCanceledOnTouchOutside(false);

        Runnable cancelAction = () -> {
            boolean wasConnecting = publicModalConnecting;
            boolean wasFailed = EdenRoomService.current().state == EdenLobbyState.FAILED;
            dismissPublicConfirmDialog();
            if (wasConnecting) {
                returnToPublicOnLeave = false;
                EdenRoomService.disconnect(this);
            } else if (wasFailed) {
                EdenRoomService.clearFailure();
            }
        };
        d.setOnCancelListener(x -> cancelAction.run());

        Runnable submit = () -> {
            if (publicModalConnecting) return;
            String u = publicModalUserIn.getText().toString();
            String uErr = EdenRoomConfig.usernameError(u);
            if (uErr != null) {
                publicModalUserIn.setError(uErr);
                publicModalUserIn.requestFocus();
                return;
            }
            String pw = publicModalPassIn != null ? publicModalPassIn.getText().toString() : "";
            if (publicModalPassIn != null) {
                String pwErr = EdenRoomConfig.passwordError(pw);
                if (pwErr != null) {
                    publicModalPassIn.setError(pwErr);
                    publicModalPassIn.requestFocus();
                    return;
                }
            }
            String cleanUser = u.trim();
            if (!cleanUser.equals(userIn.getText().toString().trim())) {
                userIn.setText(cleanUser);
            }
            EdenRoomConfig prev = EdenRoom.read(this);
            if (!cleanUser.equals(prev.username)) {
                EdenRoom.save(this, new EdenRoomConfig(prev.host, prev.port, cleanUser, prev.password));
            }
            cancelPublicPing(true);
            returnToPublicOnLeave = true;
            connectingLabel = r.name;
            setPublicModalBusy(true, "Connecting to " + r.name + "…");
            if (!EdenRoomService.connect(this, r.address, r.port, cleanUser, pw, true)) {
                returnToPublicOnLeave = false;
                connectingLabel = "";
                setPublicModalBusy(false, null);
                if (publicModalErrorBox != null) {
                    publicModalErrorBox.setText("Could not start room service.");
                    publicModalErrorBox.setVisibility(View.VISIBLE);
                }
            }
        };

        Window w = d.getWindow();
        if (publicModalPassIn != null) {
            publicModalPassIn.setOnEditorActionListener((v, act, ev) -> {
                if (act != EditorInfo.IME_ACTION_DONE && act != EditorInfo.IME_ACTION_GO && act != EditorInfo.IME_ACTION_SEND) {
                    return false;
                }
                submit.run();
                return true;
            });
            if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        } else {
            body.setFocusableInTouchMode(true);
            if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }

        d.setOnShowListener(x -> {
            publicModalConnectBtn = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (publicModalConnectBtn != null) publicModalConnectBtn.setOnClickListener(v -> submit.run());
            Button neg = d.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (neg != null) neg.setOnClickListener(v -> cancelAction.run());
            InputMethodManager im = getSystemService(InputMethodManager.class);
            if (publicModalPassIn != null) {
                publicModalPassIn.requestFocus();
                if (im != null) publicModalPassIn.post(() -> im.showSoftInput(publicModalPassIn, 0));
            } else {
                body.requestFocus();
                if (publicModalUserIn != null) publicModalUserIn.clearFocus();
                if (im != null && publicSearchIn != null) {
                    im.hideSoftInputFromWindow(publicSearchIn.getWindowToken(), 0);
                }
            }
        });
        publicConfirmDialog = d;
        publicModalConnecting = false;
        d.show();
        startPublicModalPing(r);
    }

    private interface PingCallback {
        void onDone(int rttMs);
    }

    private void launchPing(String host, int port, PingCallback cb) {
        if (isFinishing() || isDestroyed() || pingExec.isShutdown()) return;
        long gen = PING_GEN.incrementAndGet();
        EdenLobbyNative.setPingGen(gen);
        pingExec.execute(() -> {
            final int res = EdenLobbyNative.ping(host, port, PING_TIMEOUT_MS, gen);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (PING_GEN.get() != gen) return;
                cb.onDone(res);
            });
        });
    }

    private void applyPingText(TextView tv, int rttMs) {
        if (rttMs < 0) {
            tv.setText("Ping: unreachable");
            tv.setTextColor(PUi.col(this, R.color.pn_danger));
            return;
        }
        tv.setText("Ping: " + rttMs + " ms");
        int color = rttMs <= 50 ? R.color.pn_leaf : (rttMs <= 150 ? R.color.pn_accent : R.color.pn_danger);
        tv.setTextColor(PUi.col(this, color));
    }

    private void startDirectPing() {
        String h = hostIn.getText().toString();
        String pRaw = portIn.getText().toString();
        String hErr = EdenRoomConfig.hostError(h);
        if (hErr != null) { hostIn.setError(hErr); hostIn.requestFocus(); return; }
        String pErr = EdenRoomConfig.portError(pRaw);
        if (pErr != null) { portIn.setError(pErr); portIn.requestFocus(); return; }
        int port = EdenRoomConfig.parsePort(pRaw);
        String host = h.trim();
        directPinging = true;
        directPingBtn.setEnabled(false);
        directPingText.setText("Ping: checking…");
        directPingText.setTextColor(PUi.col(this, R.color.pn_text_2));
        directPingText.setVisibility(View.VISIBLE);
        launchPing(host, port, rtt -> {
            directPinging = false;
            directPingBtn.setEnabled(true);
            applyPingText(directPingText, rtt);
            directPingText.setVisibility(View.VISIBLE);
        });
    }

    private void cancelDirectPing(boolean hideAll) {
        boolean was = directPinging;
        if (was) {
            EdenLobbyNative.setPingGen(PING_GEN.incrementAndGet());
            directPinging = false;
        }
        if (directPingBtn != null) directPingBtn.setEnabled(true);
        if (directPingText != null && (hideAll || was)) {
            directPingText.setVisibility(View.GONE);
        }
    }

    private void startPublicModalPing(EdenPublicRoom r) {
        if (publicConfirmDialog == null || !publicConfirmDialog.isShowing() || publicModalConnecting) return;
        publicModalPinging = true;
        if (publicModalRePingBtn != null) publicModalRePingBtn.setEnabled(false);
        if (publicModalPingText != null) {
            publicModalPingText.setText("Ping: checking…");
            publicModalPingText.setTextColor(PUi.col(this, R.color.pn_text_2));
        }
        launchPing(r.address, r.port, rtt -> {
            if (publicConfirmDialog == null || !publicConfirmDialog.isShowing()) return;
            publicModalPinging = false;
            if (publicModalRePingBtn != null) publicModalRePingBtn.setEnabled(!publicModalConnecting);
            if (publicModalPingText != null) applyPingText(publicModalPingText, rtt);
        });
    }

    private void cancelPublicPing(boolean clearChecking) {
        boolean was = publicModalPinging;
        if (was) {
            EdenLobbyNative.setPingGen(PING_GEN.incrementAndGet());
            publicModalPinging = false;
        }
        if (publicModalRePingBtn != null) publicModalRePingBtn.setEnabled(!publicModalConnecting);
        if (clearChecking && was && publicModalPingText != null) {
            publicModalPingText.setText("Ping: —");
            publicModalPingText.setTextColor(PUi.col(this, R.color.pn_text_2));
        }
    }

    private void setPublicModalBusy(boolean busy, String statusMsg) {
        publicModalConnecting = busy;
        if (publicModalUserIn != null) publicModalUserIn.setEnabled(!busy);
        if (publicModalPassIn != null) publicModalPassIn.setEnabled(!busy);
        if (publicModalRePingBtn != null) publicModalRePingBtn.setEnabled(!busy && !publicModalPinging);
        if (publicModalConnectBtn != null) {
            publicModalConnectBtn.setEnabled(!busy);
            publicModalConnectBtn.setText(busy ? "Connecting…" : "Connect");
        }
        if (publicModalLoadingRow != null) {
            publicModalLoadingRow.setVisibility(busy ? View.VISIBLE : View.GONE);
        }
        if (publicModalLoadingText != null && statusMsg != null) {
            publicModalLoadingText.setText(statusMsg);
        }
        if (busy && publicModalErrorBox != null) {
            publicModalErrorBox.setVisibility(View.GONE);
        }
    }

    private void dismissPublicConfirmDialog() {
        cancelPublicPing(false);
        if (publicConfirmDialog != null) {
            publicConfirmDialog.setOnCancelListener(null);
            if (publicConfirmDialog.isShowing()) publicConfirmDialog.dismiss();
            publicConfirmDialog = null;
        }
        publicModalUserIn = null;
        publicModalPassIn = null;
        publicModalErrorBox = null;
        publicModalLoadingText = null;
        publicModalLoadingRow = null;
        publicModalPingText = null;
        publicModalRePingBtn = null;
        publicModalConnectBtn = null;
        publicModalConnecting = false;
    }

    private void openUrlSheet() {
        Sheet.Body body = new Sheet.Body(this);
        EditText in = makeField(EdenPublicRoom.DEFAULT_API_URL,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        in.setText(EdenRoom.readLobbyUrl(this));
        in.setSelection(in.getText().length());
        body.add(in, 0);
        body.note("Default: " + EdenPublicRoom.DEFAULT_API_URL + " (HTTPS only)");

        AlertDialog d = new Sheet(this)
                .setTitle("Lobby API URL")
                .setView(body)
                .setPositiveButton("Save", null)
                .setNeutralButton("Reset default", (x, w) -> {
                    EdenRoom.saveLobbyUrl(this, EdenPublicRoom.DEFAULT_API_URL);
                    publicLoaded = false;
                    publicRooms = Collections.emptyList();
                    fetchPublicRooms();
                })
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnShowListener(x -> {
            Button pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (pos != null) {
                pos.setOnClickListener(v -> {
                    String raw = in.getText().toString();
                    String err = EdenPublicRoom.urlError(raw);
                    if (err != null) { in.setError(err); in.requestFocus(); return; }
                    EdenRoom.saveLobbyUrl(this, raw);
                    d.dismiss();
                    publicLoaded = false;
                    publicRooms = Collections.emptyList();
                    fetchPublicRooms();
                });
            }
            in.requestFocus();
        });
        d.show();
    }

    private void refreshRecents() {
        if (recentCard == null || recentList == null) return;
        List<EdenRecentRooms.Entry> entries = EdenRoom.readRecents(this);
        recentList.removeAllViews();
        if (entries.isEmpty()) {
            recentCard.setVisibility(View.GONE);
            return;
        }
        recentCard.setVisibility(View.VISIBLE);
        for (EdenRecentRooms.Entry e : entries) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(PUi.round(PUi.col(this, R.color.pn_tint), PUi.dp(this, 14), 0, 0));
            row.setPadding(PUi.dp(this, 12), PUi.dp(this, 8), PUi.dp(this, 6), PUi.dp(this, 8));

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setClickable(true);
            info.setFocusable(true);
            info.setOnClickListener(v -> connectFromRecent(e));

            TextView title = PUi.text(this, e.displayName(), 14, R.color.pn_text, 700);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(title, PUi.fill());

            TextView sub = PUi.small(this, e.addressLabel());
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            PUi.add(info, sub, 2);

            row.addView(info, PUi.weight());

            if (e.isPublic) {
                TextView pub = PUi.chip(this, "Public");
                pub.setBackground(PUi.round(PUi.col(this, R.color.pn_card), PUi.dp(this, 999), PUi.col(this, R.color.pn_card_stroke), PUi.dp(this, 1)));
                pub.setTextColor(PUi.col(this, R.color.pn_accent));
                pub.setPadding(PUi.dp(this, 8), PUi.dp(this, 3), PUi.dp(this, 8), PUi.dp(this, 3));
                LinearLayout.LayoutParams plp = PUi.wrap();
                plp.leftMargin = PUi.dp(this, 6);
                row.addView(pub, plp);
            }

            if (!e.password.isEmpty()) {
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(PUi.dp(this, 16), PUi.dp(this, 16));
                llp.leftMargin = PUi.dp(this, 6);
                row.addView(makeLockIcon(), llp);
            }

            ImageView fill = PUi.iconButton(this, R.drawable.ic_edit, "Fill " + e.displayName(), PUi.Kind.QUIET,
                    v -> fillFormFromRecent(e));
            fill.setImageDrawable(PUi.icon(this, R.drawable.ic_edit, R.color.pn_text_2));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
            flp.leftMargin = PUi.dp(this, 4);
            row.addView(fill, flp);

            ImageView del = PUi.iconButton(this, R.drawable.ic_close, "Remove " + e.displayName(), PUi.Kind.QUIET, v -> {
                EdenRoom.removeRecent(this, e.host, e.port);
                refreshRecents();
            });
            del.setImageDrawable(PUi.icon(this, R.drawable.ic_close, R.color.pn_text_2));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
            dlp.leftMargin = PUi.dp(this, 2);
            row.addView(del, dlp);

            PUi.add(recentList, row, 6);
        }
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

    private void applyDisconnectedModeUi(EdenLobbyState s) {
        connectScroll.setVisibility(browsingPublic ? View.GONE : View.VISIBLE);
        publicRoot.setVisibility(browsingPublic ? View.VISIBLE : View.GONE);
        lobbyRoot.setVisibility(View.GONE);
        disconnectBtn.setVisibility(View.GONE);
        headerStatusChip.setVisibility(View.GONE);
        publicUrlBtn.setVisibility(browsingPublic ? View.VISIBLE : View.GONE);
        publicRefreshBtn.setVisibility(browsingPublic ? View.VISIBLE : View.GONE);
        setHeaderTitle(browsingPublic ? "Public rooms" : "Eden Room");

        String err = s != null ? s.error : "";
        boolean modalOpen = publicConfirmDialog != null && publicConfirmDialog.isShowing();
        if (browsingPublic) {
            connectErrorBox.setVisibility(View.GONE);
            if (!modalOpen && !err.isEmpty()) {
                publicConnectErrorBox.setText(err);
                publicConnectErrorBox.setVisibility(View.VISIBLE);
            } else {
                publicConnectErrorBox.setVisibility(View.GONE);
            }
        } else {
            publicConnectErrorBox.setVisibility(View.GONE);
            if (!err.isEmpty()) {
                connectErrorBox.setText(err);
                connectErrorBox.setVisibility(View.VISIBLE);
            } else {
                connectErrorBox.setVisibility(View.GONE);
            }
            connectBtn.setEnabled(true);
        }
    }

    @Override public void onLobbyState(EdenLobbyState s) {
        if (isFinishing() || isDestroyed()) return;
        boolean inLobby = isInLobby(s);
        boolean leftLobby = lastInLobby && !inLobby;
        lastInLobby = inLobby;

        if (!inLobby) {
            lastRenderedVersion = -1;
            lastState = -1;
            if (leftLobby) {
                browsingPublic = returnToPublicOnLeave && s.state == EdenLobbyState.OFF;
                returnToPublicOnLeave = false;
                refreshRecents();
                if (browsingPublic && !publicLoaded && !publicLoading) {
                    fetchPublicRooms();
                }
            }
            applyDisconnectedModeUi(s);
            boolean modalOpen = publicConfirmDialog != null && publicConfirmDialog.isShowing();
            if (s.state == EdenLobbyState.CONNECTING) {
                if (modalOpen) {
                    dismissConnectingDialog();
                    String target = !connectingLabel.isEmpty() ? connectingLabel
                            : (s.address != null && !s.address.isEmpty() ? s.address : "room");
                    setPublicModalBusy(true, "Connecting to " + target + "…");
                } else {
                    showConnectingDialog(s);
                }
            } else {
                dismissConnectingDialog();
                connectingLabel = "";
                if (modalOpen) {
                    setPublicModalBusy(false, null);
                    if (s.state == EdenLobbyState.FAILED && publicModalErrorBox != null) {
                        String err = s.error != null && !s.error.isEmpty() ? s.error : "Could not join room.";
                        publicModalErrorBox.setText(err);
                        publicModalErrorBox.setVisibility(View.VISIBLE);
                    }
                }
            }
            return;
        }

        dismissPublicConfirmDialog();
        dismissConnectingDialog();
        connectingLabel = "";
        browsingPublic = false;
        connectErrorBox.setVisibility(View.GONE);
        publicConnectErrorBox.setVisibility(View.GONE);
        connectScroll.setVisibility(View.GONE);
        publicRoot.setVisibility(View.GONE);
        publicUrlBtn.setVisibility(View.GONE);
        publicRefreshBtn.setVisibility(View.GONE);
        lobbyRoot.setVisibility(View.VISIBLE);
        disconnectBtn.setVisibility(View.VISIBLE);

        String roomTitle = !s.roomName.isEmpty() ? s.roomName : (!s.address.isEmpty() ? s.address : "Eden Room");
        setHeaderTitle(roomTitle);
        headerStatusChip.setVisibility(View.VISIBLE);
        if (s.state == EdenLobbyState.CONNECTED) {
            headerStatusChip.setText(s.slots > 0 ? s.members.size() + "/" + s.slots + " online" : s.members.size() + " online");
            headerStatusChip.setTextColor(PUi.col(this, R.color.pn_leaf));
        } else {
            headerStatusChip.setText("Reconnecting…");
            headerStatusChip.setTextColor(PUi.col(this, R.color.pn_accent));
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
            PUi.add(playersList, PUi.small(this, "No players visible yet."), 8);
            return;
        }
        for (EdenLobbyState.Member m : s.members) {
            LinearLayout row = PUi.inner(this, R.color.pn_tint);
            row.setPadding(PUi.dp(this, 10), PUi.dp(this, 8), PUi.dp(this, 10), PUi.dp(this, 8));
            TextView name = PUi.text(this, m.nick, 14, R.color.pn_text, 700);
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
                tv.setTextColor(PUi.col(this, R.color.pn_text_2));
                tv.setTypeface(PUi.face(500));
            } else {
                SpannableStringBuilder sb = new SpannableStringBuilder();
                if (!tp.isEmpty()) sb.append(tp);
                int start = sb.length();
                sb.append(c.sender).append(": ");
                sb.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(PUi.col(this, R.color.pn_accent)), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.append(c.text);
                tv.setText(sb);
                tv.setTextColor(PUi.col(this, R.color.pn_text));
            }
            PUi.add(chatList, tv, 6);
        }
        if (atBottom) chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }
}
