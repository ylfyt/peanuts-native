package dev.peanuts.eden;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Layout;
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
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import dev.peanuts.app.R;
import dev.peanuts.ui.Icons;
import dev.peanuts.ui.PUi;
import dev.peanuts.ui.Sheet;
import dev.peanuts.ui.ThemeParts;
import dev.peanuts.ui.Toasts;

/**
 * Full-screen Eden Room Hub, Direct Connect modal, Recent Rooms, on-demand Public Room Browser, and Live Lobby (Players + Chat).
 * Pressing Back returns to the Library while keeping {@link EdenRoomService} connected in the background.
 */
public final class EdenLobbyActivity extends Activity implements EdenRoomService.Listener {
    private static final AtomicLong PING_GEN = new AtomicLong();
    private static final int PING_TIMEOUT_MS = 2500;
    private static final int REQ_NOTIFY = 4202;
    private static final String PREF_DIRECT_IP_MODE = "eden_direct_ip_mode";
    private static final String PREF_PUBLIC_OPEN = "eden_public_open_only";
    private static final String PREF_PUBLIC_NOT_FULL = "eden_public_not_full_only";
    private static final String PREF_PUBLIC_MY_GAMES = "eden_public_my_games_only";
    private static final String PREF_PUBLIC_SORT = "eden_public_sort";

    private final ExecutorService httpExec = Executors.newSingleThreadExecutor();
    private final ExecutorService pingExec = Executors.newFixedThreadPool(2);

    private FrameLayout frame;
    private LinearLayout root;
    private LinearLayout headerRow;
    private LinearLayout headerUserPill;
    private TextView headerUserText;
    private TextView headerStatusChip;
    private ImageView shareBtn;
    private ImageView disconnectBtn;
    private ImageView publicUrlBtn;
    private ImageView publicRefreshBtn;
    private String pendingJoinLink;
    private AlertDialog shareDialog;

    private String savedUsername = "";
    private AlertDialog usernameDialog;

    // Hub dashboard & Recent rooms views (shown when not in lobby and not browsing public rooms)
    private ScrollView hubScroll;
    private TextView hubErrorBox;
    private LinearLayout hubTilesContainer;
    private LinearLayout hubBrowseTile, hubDirectTile, hubHostTile;
    private TextView hubDirectSubtitle;
    private LinearLayout pinnedCard;
    private LinearLayout pinnedList;
    private TextView pinnedReorderBtn;
    private boolean reorderingPins;
    private LinearLayout recentCard;
    private LinearLayout recentList;

    // Direct Connect modal (Room code OTP mode vs IP/Domain mode, Paste, Preview, Ping, Connect)
    private AlertDialog directConnectDialog;
    private EditText directCodeIn, directHostIn, directPortIn, directPassIn;
    private View directHostPortRow;
    private TextView directModeHeading, directPreviewText, directErrorBox, directLoadingText, directPingText;
    private View directLoadingRow;
    private Button directPasteBtn, directModeBtn, directConnectBtn, directPingBtn;
    private boolean directIpMode, directConnecting, directPinging;
    private boolean directPortEditedByUser, directSuppressPortWatch;

    // Host Room modal (with inline starting state and bind error)
    private AlertDialog hostDialog;
    private AlertDialog modDialog;
    private final Runnable refreshBannedTask = () -> {
        if (!isFinishing() && !isDestroyed()) refreshBannedButton(EdenRoomService.isHosting());
    };
    private EditText hostNameIn, hostPortIn, hostSlotsIn, hostPassIn;
    private TextView hostErrorBox, hostLoadingText;
    private View hostLoadingRow;
    private Button hostStartBtn;
    private boolean hostStarting;

    // Public room browser views (off by default; opened via "Browse public rooms")
    private LinearLayout publicRoot;
    private TextView publicConnectErrorBox;
    private EditText publicSearchIn;
    private ImageView publicSearchClearBtn;
    private TextView publicOpenChip, publicNotFullChip, publicMyGamesChip, publicSortText, publicCountText, publicScanNote;
    private LinearLayout publicSortChip;
    private LinearLayout publicStatusBox;
    private ListView publicListView;
    private PublicRoomAdapter publicAdapter;
    private boolean browsingPublic;
    private boolean publicOpenOnly = true;
    private boolean publicNotFullOnly;
    private boolean publicMyGamesOnly;
    private EdenPublicRoom.Sort publicSort = EdenPublicRoom.Sort.MOST_PLAYERS;
    private volatile Set<Long> persistedTitleIds = Collections.emptySet();
    private final Runnable scanListener = () -> runOnUiThread(() -> {
        if (!isFinishing() && !isDestroyed() && browsingPublic) renderPublicRooms();
    });
    private boolean publicLoading;
    private boolean publicLoaded;
    private boolean returnToPublicOnLeave;
    private String publicError;
    private int publicFetchGen;
    private List<EdenPublicRoom> publicRooms = Collections.emptyList();
    private List<EdenPublicRoom> filteredPublicRooms = Collections.emptyList();

    // Unified Public room confirm modal (with inline Connect loading + error)
    private AlertDialog publicSortDialog;
    private AlertDialog publicConfirmDialog;
    private EditText publicModalUserIn, publicModalPassIn;
    private TextView publicModalErrorBox, publicModalLoadingText;
    private View publicModalLoadingRow;
    private Button publicModalConnectBtn, publicModalPingBtn;
    private int publicModalPingDefaultColor;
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
    private Button bannedBtn;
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

        savedUsername = EdenRoom.read(this).username;
        loadPublicFilterPrefs();

        frame = new FrameLayout(this);
        frame.setBackgroundColor(PUi.col(this, R.color.pn_bg));

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        frame.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        frame.setOnApplyWindowInsetsListener((v, in) -> {
            Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            int side = PUi.dp(this, getResources().getConfiguration().screenWidthDp < 360 ? 14 : 20);
            root.setPadding(side + i.left, i.top + PUi.dp(this, 8), side + i.right, i.bottom + PUi.dp(this, 12));
            int avail = Math.max(0, getResources().getDisplayMetrics().widthPixels - i.left - i.right - 2 * side);
            int extra = Math.max(0, (avail - PUi.dp(this, 760)) / 2);
            if (hubScroll != null) hubScroll.setPadding(extra, 0, extra, 0);
            if (publicRoot != null) publicRoot.setPadding(extra, 0, extra, 0);
            return in;
        });

        buildHeader();
        buildHubView();
        buildPublicView();
        buildLobbyView();
        setContentView(frame);
        frame.requestApplyInsets();
        if (savedInstanceState == null) captureJoinIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        captureJoinIntent(intent);
    }

    private void captureJoinIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return;
        pendingJoinLink = intent.getData().toString();
        intent.setData(null);
        intent.setAction(null);
    }

    private void consumePendingJoinLink() {
        if (pendingJoinLink == null) return;
        String raw = pendingJoinLink;
        pendingJoinLink = null;
        if (EdenRoomService.current().isSessionOpen()) {
            Toasts.makeText(this, "Disconnect from your current room before opening an invite link.", Toast.LENGTH_SHORT).show();
            return;
        }
        EdenRoomCode.Endpoint ep = EdenRoomCode.parseInviteLink(raw);
        if (ep == null) {
            Toasts.makeText(this, "Invalid Eden Room invite link.", Toast.LENGTH_SHORT).show();
            return;
        }
        dismissUsernameDialog();
        dismissHostDialog();
        dismissPublicSortDialog();
        dismissPublicConfirmDialog();
        browsingPublic = false;
        applyDisconnectedModeUi(EdenRoomService.current());
        openDirectConnectSheet(null, ep);
    }

    @Override protected void onStart() {
        super.onStart();
        savedUsername = EdenRoom.read(this).username;
        loadPublicFilterPrefs();
        styleFilterChips();
        refreshHeaderUser();
        refreshDirectTileSubtitle();
        refreshRecents();
        refreshPersistedTitleIds();
        EdenRoom.addScanListener(scanListener);
        if (browsingPublic && publicLoaded && !publicLoading) renderPublicRooms();
        EdenRoomService.addListener(this);
    }

    @Override protected void onResume() {
        super.onResume();
        consumePendingJoinLink();
    }

    @Override protected void onStop() {
        reorderingPins = false;
        dismissUsernameDialog();
        dismissDirectConnectDialog();
        dismissHostDialog();
        dismissModDialog();
        dismissShareDialog();
        dismissPublicSortDialog();
        dismissPublicConfirmDialog();
        dismissConnectingDialog();
        if (playersList != null) playersList.removeCallbacks(refreshBannedTask);
        EdenRoom.removeScanListener(scanListener);
        EdenRoomService.removeListener(this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        dismissUsernameDialog();
        dismissDirectConnectDialog();
        dismissHostDialog();
        dismissModDialog();
        dismissShareDialog();
        dismissPublicSortDialog();
        dismissPublicConfirmDialog();
        dismissConnectingDialog();
        if (playersList != null) playersList.removeCallbacks(refreshBannedTask);
        publicFetchGen++;
        httpExec.shutdownNow();
        pingExec.shutdownNow();
        if (isFinishing()) EdenRoomService.clearFailure();
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFY && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED
                && EdenRoomService.isHosting()) {
            EdenRoomService.repostHostNote(this);
        }
    }

    private void handleBackNavigation() {
        if (browsingPublic && !isInLobby(EdenRoomService.current())) {
            setPublicBrowse(false);
            return;
        }
        if (reorderingPins && !isInLobby(EdenRoomService.current())) {
            reorderingPins = false;
            refreshRecents();
            return;
        }
        if (isInLobby(EdenRoomService.current()) && isTaskRoot()) {
            Intent lib = new Intent(this, dev.peanuts.app.MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(lib);
        }
        finish();
    }

    @Override public void onBackPressed() {
        handleBackNavigation();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyHubGridLayout();
        applyLobbyOrientation();
        if (frame != null) frame.requestApplyInsets();
    }

    private static boolean isInLobby(EdenLobbyState s) {
        return s != null && (s.state == EdenLobbyState.CONNECTED || s.state == EdenLobbyState.RECONNECTING);
    }

    private void buildHeader() {
        LinearLayout trailing = PUi.row(this);

        headerUserPill = PUi.row(this);
        headerUserPill.setBackground(ThemeParts.pressable(this, ThemeParts.Part.PILL,
                PUi.col(this, R.color.pn_tint), PUi.dp(this, 999), PUi.col(this, R.color.pn_card_stroke), PUi.dp(this, 1)));
        headerUserPill.setPadding(PUi.dp(this, 12), PUi.dp(this, 7), PUi.dp(this, 10), PUi.dp(this, 7));
        headerUserPill.setClickable(true);
        headerUserPill.setFocusable(true);
        headerUserPill.setOnClickListener(v -> openUsernameSheet());

        headerUserText = PUi.text(this, "", 13, R.color.pn_text, 600);
        headerUserText.setSingleLine(true);
        headerUserText.setEllipsize(TextUtils.TruncateAt.END);
        headerUserText.setMaxWidth(PUi.dp(this, 140));
        headerUserPill.addView(headerUserText, PUi.wrap());

        ImageView editIcon = new ImageView(this);
        editIcon.setImageDrawable(PUi.icon(this, R.drawable.ic_edit, R.color.pn_text_2));
        editIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams eilp = new LinearLayout.LayoutParams(PUi.dp(this, 14), PUi.dp(this, 14));
        eilp.leftMargin = PUi.dp(this, 6);
        headerUserPill.addView(editIcon, eilp);
        trailing.addView(headerUserPill, PUi.wrap());
        refreshHeaderUser();

        headerStatusChip = PUi.chip(this, "");
        headerStatusChip.setSingleLine(true);
        headerStatusChip.setVisibility(View.GONE);
        trailing.addView(headerStatusChip);

        Drawable shareDrawable = Icons.get(this, "share", Icons.Ink.NORMAL);
        if (shareDrawable == null) shareDrawable = PUi.icon(this, android.R.drawable.ic_menu_share, R.color.pn_text);
        shareBtn = PUi.iconButton(this, android.R.drawable.ic_menu_share, "Share room", PUi.Kind.TONAL,
                v -> openShareSheet());
        shareBtn.setImageDrawable(shareDrawable);
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(PUi.dp(this, 44), PUi.dp(this, 44));
        shlp.leftMargin = PUi.dp(this, 8);
        shareBtn.setVisibility(View.GONE);
        trailing.addView(shareBtn, shlp);

        disconnectBtn = PUi.iconButton(this, R.drawable.ic_close, "Disconnect", PUi.Kind.DANGER,
                v -> onDisconnectClicked());
        disconnectBtn.setImageDrawable(PUi.icon(this, R.drawable.ic_close, R.color.pn_danger));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(PUi.dp(this, 44), PUi.dp(this, 44));
        dlp.leftMargin = PUi.dp(this, 8);
        disconnectBtn.setVisibility(View.GONE);
        trailing.addView(disconnectBtn, dlp);

        publicUrlBtn = PUi.iconButton(this, R.drawable.ic_settings, "Lobby URL", PUi.Kind.TONAL, v -> openUrlSheet());
        publicUrlBtn.setVisibility(View.GONE);
        trailing.addView(publicUrlBtn);

        Drawable refreshDrawable = Icons.get(this, "sync", Icons.Ink.NORMAL);
        if (refreshDrawable == null) refreshDrawable = PUi.icon(this, android.R.drawable.ic_popup_sync, R.color.pn_text);
        publicRefreshBtn = PUi.iconButton(this, android.R.drawable.ic_popup_sync, "Refresh", PUi.Kind.TONAL, v -> fetchPublicRooms());
        publicRefreshBtn.setImageDrawable(refreshDrawable);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(PUi.dp(this, 44), PUi.dp(this, 44));
        rlp.leftMargin = PUi.dp(this, 8);
        publicRefreshBtn.setVisibility(View.GONE);
        trailing.addView(publicRefreshBtn, rlp);

        headerRow = PUi.header(this, PUi.back(this, v -> handleBackNavigation()), "Eden Room", trailing);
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

    private String usernameLabel() {
        return savedUsername.isEmpty() ? "Auto name" : savedUsername;
    }

    private void refreshHeaderUser() {
        if (headerUserText == null || headerUserPill == null) return;
        String label = usernameLabel();
        headerUserText.setText(label);
        headerUserPill.setContentDescription("Username: " + label + ". Tap to edit.");
    }

    private LinearLayout makePingRow(TextView label, Button btn) {
        LinearLayout row = PUi.row(this);
        row.addView(label, PUi.weight());
        btn.setTextSize(13);
        btn.setMinHeight(PUi.dp(this, 36));
        btn.setMinimumHeight(PUi.dp(this, 36));
        int hp = PUi.dp(this, 12);
        btn.setPadding(hp, 0, hp, 0);
        LinearLayout.LayoutParams lp = PUi.wrap();
        lp.leftMargin = PUi.dp(this, 10);
        row.addView(btn, lp);
        return row;
    }

    private LinearLayout makeLoadingRow(TextView label) {
        LinearLayout row = PUi.row(this);
        ProgressBar pb = new ProgressBar(this);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(PUi.dp(this, 20), PUi.dp(this, 20));
        pblp.rightMargin = PUi.dp(this, 10);
        row.addView(pb, pblp);
        row.addView(label, PUi.weight());
        row.setVisibility(View.GONE);
        return row;
    }

    private void cancelConnectModal(boolean wasConnecting, Runnable dismiss) {
        boolean wasFailed = EdenRoomService.current().state == EdenLobbyState.FAILED;
        dismiss.run();
        if (wasConnecting) {
            returnToPublicOnLeave = false;
            EdenRoomService.disconnect(this);
        } else if (wasFailed) {
            EdenRoomService.clearFailure();
        }
    }

    private static void showModalError(TextView box, EdenLobbyState s) {
        if (s.state == EdenLobbyState.FAILED && box != null) {
            String err = s.error != null && !s.error.isEmpty() ? s.error : "Could not join room.";
            box.setText(err);
            box.setVisibility(View.VISIBLE);
        }
    }

    private void saveSharedUsername(String cleanUser) {
        savedUsername = cleanUser;
        refreshHeaderUser();
        if (hubErrorBox != null && EdenRoomService.current().state != EdenLobbyState.FAILED) {
            hubErrorBox.setVisibility(View.GONE);
        }
        EdenRoomConfig prev = EdenRoom.read(this);
        if (!cleanUser.equals(prev.username)) {
            EdenRoom.save(this, new EdenRoomConfig(prev.host, prev.port, cleanUser, prev.password));
        }
    }

    private void refreshDirectTileSubtitle() {
        if (hubDirectSubtitle == null) return;
        EdenRoomConfig saved = EdenRoom.read(this);
        hubDirectSubtitle.setText(saved.host.isEmpty() ? "Join by IP or domain" : saved.host + ":" + saved.port);
    }

    private void openUsernameSheet() {
        if (isFinishing() || isDestroyed()) return;
        dismissUsernameDialog();

        Sheet.Body body = new Sheet.Body(this);
        body.note("Shown to other players in Eden rooms (4–20 chars, blank = auto Peanuts-XXXX).");
        EditText in = makeField("4-20 chars (blank = auto)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        in.setText(savedUsername);
        in.setSelection(in.getText().length());
        in.setImeOptions(EditorInfo.IME_ACTION_DONE);
        body.add(in, Sheet.LABEL);

        AlertDialog d = new Sheet(this)
                .setTitle("Username")
                .setView(body)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();

        Runnable submit = () -> {
            String raw = in.getText().toString();
            String err = EdenRoomConfig.usernameError(raw);
            if (err != null) {
                in.setError(err);
                in.requestFocus();
                return;
            }
            saveSharedUsername(raw.trim());
            dismissUsernameDialog();
        };

        in.setOnEditorActionListener((v, act, ev) -> {
            if (act != EditorInfo.IME_ACTION_DONE && act != EditorInfo.IME_ACTION_GO) return false;
            submit.run();
            return true;
        });

        d.setOnShowListener(x -> {
            Button pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (pos != null) pos.setOnClickListener(v -> submit.run());
            in.requestFocus();
            InputMethodManager im = getSystemService(InputMethodManager.class);
            if (im != null) in.post(() -> im.showSoftInput(in, 0));
        });
        d.setOnDismissListener(x -> { if (usernameDialog == d) usernameDialog = null; });
        usernameDialog = d;
        d.show();
    }

    private void dismissUsernameDialog() {
        if (usernameDialog != null) {
            if (usernameDialog.isShowing()) usernameDialog.dismiss();
            usernameDialog = null;
        }
    }

    private LinearLayout makeHubTile(String iconName, String title, String subtitle, View.OnClickListener click) {
        LinearLayout tile = PUi.card(this);
        int p = PUi.dp(this, 16);
        tile.setPadding(p, p, p, p);
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setForeground(PUi.ripple(this, PUi.round(Color.TRANSPARENT,
                ThemeParts.radius(this, ThemeParts.Part.CARD, PUi.dp(this, 20)), 0, 0)));
        tile.setOnClickListener(click);

        Drawable d = Icons.get(this, iconName, Icons.Ink.NORMAL);
        if (d != null) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(d);
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout iconBox = new LinearLayout(this);
            iconBox.setGravity(Gravity.CENTER);
            iconBox.setBackground(PUi.round(PUi.col(this, R.color.pn_tint), PUi.dp(this, 12), 0, 0));
            iconBox.addView(iv, new LinearLayout.LayoutParams(PUi.dp(this, 22), PUi.dp(this, 22)));
            tile.addView(iconBox, new LinearLayout.LayoutParams(PUi.dp(this, 40), PUi.dp(this, 40)));
        }

        TextView t = PUi.text(this, title, 16, R.color.pn_text, 700);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        PUi.add(tile, t, 12);

        TextView sub = PUi.small(this, subtitle);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        PUi.add(tile, sub, 4);
        return tile;
    }

    private void buildHubView() {
        hubScroll = new ScrollView(this);
        hubScroll.setFillViewport(true);
        hubScroll.setClipToPadding(false);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, 0, 0, PUi.dp(this, 12));
        hubScroll.addView(wrap, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        hubErrorBox = makeErrorBanner();
        LinearLayout.LayoutParams elp = PUi.fill();
        elp.topMargin = PUi.dp(this, 8);
        wrap.addView(hubErrorBox, elp);

        // 2-col + full-width Host tile on phones (< 600 dp), 3-col row on tablets (>= 600 dp)
        hubTilesContainer = new LinearLayout(this);
        hubTilesContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gLp = PUi.fill();
        gLp.topMargin = PUi.dp(this, 10);

        hubBrowseTile = makeHubTile("globe", "Browse Public", "Find open Eden rooms", v -> openPublicBrowse());
        hubDirectTile = makeHubTile("link", "Direct Connect", "Join by IP or domain", v -> openDirectConnectSheet(null));
        hubDirectSubtitle = (TextView) hubDirectTile.getChildAt(hubDirectTile.getChildCount() - 1);
        hubHostTile = makeHubTile("add", "Host a Room", "Share on Wi-Fi or VPN", v -> openHostSheet());

        wrap.addView(hubTilesContainer, gLp);
        applyHubGridLayout();
        refreshDirectTileSubtitle();

        pinnedCard = PUi.card(this);
        LinearLayout pinnedHead = PUi.row(this);
        pinnedHead.addView(PUi.heading(this, "Pinned rooms"), PUi.weight());
        pinnedReorderBtn = PUi.text(this, "Reorder", 13, R.color.pn_accent, 700);
        pinnedReorderBtn.setPadding(PUi.dp(this, 10), PUi.dp(this, 4), PUi.dp(this, 10), PUi.dp(this, 4));
        pinnedReorderBtn.setBackground(ThemeParts.pressable(this, ThemeParts.Part.PILL,
                PUi.col(this, R.color.pn_tint), PUi.dp(this, 999), 0, 0));
        pinnedReorderBtn.setClickable(true);
        pinnedReorderBtn.setFocusable(true);
        pinnedReorderBtn.setVisibility(View.GONE);
        pinnedReorderBtn.setOnClickListener(v -> {
            reorderingPins = !reorderingPins;
            refreshRecents();
        });
        pinnedHead.addView(pinnedReorderBtn, PUi.wrap());
        PUi.add(pinnedCard, pinnedHead, 0);
        pinnedList = new LinearLayout(this);
        pinnedList.setOrientation(LinearLayout.VERTICAL);
        PUi.add(pinnedCard, pinnedList, 10);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = PUi.dp(this, 12);
        pinnedCard.setVisibility(View.GONE);
        wrap.addView(pinnedCard, plp);

        recentCard = PUi.card(this);
        PUi.add(recentCard, PUi.heading(this, "Recent rooms"), 0);
        recentList = new LinearLayout(this);
        recentList.setOrientation(LinearLayout.VERTICAL);
        PUi.add(recentCard, recentList, 10);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = PUi.dp(this, 12);
        recentCard.setVisibility(View.GONE);
        wrap.addView(recentCard, rlp);

        root.addView(hubScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    private void buildPublicView() {
        publicRoot = new LinearLayout(this);
        publicRoot.setOrientation(LinearLayout.VERTICAL);
        publicRoot.setClipToPadding(false);
        publicRoot.setVisibility(View.GONE);

        publicConnectErrorBox = makeErrorBanner();
        LinearLayout.LayoutParams celp = PUi.fill();
        celp.topMargin = PUi.dp(this, 8);
        publicRoot.addView(publicConnectErrorBox, celp);

        LinearLayout searchRow = PUi.row(this);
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
        searchRow.addView(searchBox, PUi.weight());

        publicCountText = PUi.text(this, "—", 13, R.color.pn_text_2, 600);
        publicCountText.setBackground(PUi.round(PUi.col(this, R.color.pn_tint), PUi.dp(this, 12), PUi.col(this, R.color.pn_card_stroke), PUi.dp(this, 1)));
        publicCountText.setPadding(PUi.dp(this, 8), 0, PUi.dp(this, 8), 0);
        publicCountText.setSingleLine(true);
        publicCountText.setMinWidth(PUi.dp(this, 72));
        publicCountText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        cntLp.leftMargin = PUi.dp(this, 8);
        searchRow.addView(publicCountText, cntLp);

        LinearLayout.LayoutParams slp = PUi.fill();
        slp.topMargin = PUi.dp(this, 8);
        publicRoot.addView(searchRow, slp);

        LinearLayout filters = PUi.row(this);
        LinearLayout.LayoutParams flp = PUi.fill();
        flp.topMargin = PUi.dp(this, 8);
        flp.bottomMargin = PUi.dp(this, 8);

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout chipStrip = PUi.row(this);

        publicOpenChip = PUi.chip(this, "Open");
        publicOpenChip.setClickable(true);
        publicOpenChip.setFocusable(true);
        publicOpenChip.setOnClickListener(v -> {
            publicOpenOnly = !publicOpenOnly;
            savePublicFilterPrefs();
            styleFilterChips();
            renderPublicRooms();
        });
        chipStrip.addView(publicOpenChip);

        publicNotFullChip = PUi.chip(this, "Not full");
        publicNotFullChip.setClickable(true);
        publicNotFullChip.setFocusable(true);
        LinearLayout.LayoutParams nflp = PUi.wrap();
        nflp.leftMargin = PUi.dp(this, 8);
        publicNotFullChip.setOnClickListener(v -> {
            publicNotFullOnly = !publicNotFullOnly;
            savePublicFilterPrefs();
            styleFilterChips();
            renderPublicRooms();
        });
        chipStrip.addView(publicNotFullChip, nflp);

        publicMyGamesChip = PUi.chip(this, "My games");
        publicMyGamesChip.setClickable(true);
        publicMyGamesChip.setFocusable(true);
        LinearLayout.LayoutParams mglp = PUi.wrap();
        mglp.leftMargin = PUi.dp(this, 8);
        publicMyGamesChip.setOnClickListener(v -> {
            publicMyGamesOnly = !publicMyGamesOnly;
            savePublicFilterPrefs();
            styleFilterChips();
            renderPublicRooms();
        });
        chipStrip.addView(publicMyGamesChip, mglp);
        chipScroll.addView(chipStrip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        scLp.rightMargin = PUi.dp(this, 8);
        filters.addView(chipScroll, scLp);

        publicSortChip = PUi.row(this);
        publicSortChip.setBackground(PUi.round(PUi.col(this, R.color.pn_tint), PUi.dp(this, 999), 0, 0));
        publicSortChip.setPadding(PUi.dp(this, 11), PUi.dp(this, 5), PUi.dp(this, 8), PUi.dp(this, 5));
        publicSortChip.setClickable(true);
        publicSortChip.setFocusable(true);
        publicSortChip.setOnClickListener(v -> openPublicSortSheet());
        publicSortText = PUi.text(this, publicSort.label, 12, R.color.pn_text_2, 600);
        publicSortText.setSingleLine(true);
        publicSortChip.addView(publicSortText, PUi.wrap());
        ImageView sortChev = new ImageView(this);
        sortChev.setImageDrawable(PUi.icon(this, R.drawable.ic_chevron, R.color.pn_text_2));
        sortChev.setRotation(90f);
        sortChev.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(PUi.dp(this, 14), PUi.dp(this, 14));
        chLp.leftMargin = PUi.dp(this, 2);
        publicSortChip.addView(sortChev, chLp);
        filters.addView(publicSortChip, PUi.wrap());

        publicRoot.addView(filters, flp);
        styleFilterChips();

        publicScanNote = PUi.small(this, "Open Home once to scan your game folder.");
        publicScanNote.setPadding(PUi.dp(this, 2), 0, PUi.dp(this, 2), PUi.dp(this, 8));
        publicScanNote.setVisibility(View.GONE);
        publicRoot.addView(publicScanNote, PUi.fill());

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

    private void applyHubGridLayout() {
        if (hubTilesContainer == null || hubBrowseTile == null || hubDirectTile == null || hubHostTile == null) return;
        for (LinearLayout t : new LinearLayout[]{hubBrowseTile, hubDirectTile, hubHostTile}) {
            if (t.getParent() instanceof ViewGroup) ((ViewGroup) t.getParent()).removeView(t);
        }
        hubTilesContainer.removeAllViews();
        int gap = PUi.dp(this, 10);
        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        if (wide) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            bLp.rightMargin = gap / 2;
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            dLp.leftMargin = gap / 2;
            dLp.rightMargin = gap / 2;
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            hLp.leftMargin = gap / 2;
            row.addView(hubBrowseTile, bLp);
            row.addView(hubDirectTile, dLp);
            row.addView(hubHostTile, hLp);
            hubTilesContainer.addView(row, PUi.fill());
        } else {
            LinearLayout row1 = new LinearLayout(this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            bLp.rightMargin = gap / 2;
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            dLp.leftMargin = gap / 2;
            row1.addView(hubBrowseTile, bLp);
            row1.addView(hubDirectTile, dLp);
            hubTilesContainer.addView(row1, PUi.fill());
            LinearLayout.LayoutParams hLp = PUi.fill();
            hLp.topMargin = gap;
            hubTilesContainer.addView(hubHostTile, hLp);
        }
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
        LinearLayout playersHead = PUi.row(this);
        playersTitle = PUi.heading(this, "Players");
        playersHead.addView(playersTitle, PUi.weight());
        bannedBtn = PUi.button(this, "Banned (0)", PUi.Kind.TONAL, v -> openBannedSheet());
        bannedBtn.setTextSize(12);
        bannedBtn.setMinHeight(PUi.dp(this, 30));
        bannedBtn.setMinimumHeight(PUi.dp(this, 30));
        int bhp = PUi.dp(this, 10);
        bannedBtn.setPadding(bhp, 0, bhp, 0);
        bannedBtn.setVisibility(View.GONE);
        playersHead.addView(bannedBtn, PUi.wrap());
        playersCard.addView(playersHead, PUi.fill());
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

    private void openDirectConnectSheet(EdenRecentRooms.Entry prefill) {
        openDirectConnectSheet(prefill, null);
    }

    private boolean readDirectIpModePref() {
        return getSharedPreferences("peanuts", MODE_PRIVATE).getBoolean(PREF_DIRECT_IP_MODE, false);
    }

    private void saveDirectIpModePref(boolean ipMode) {
        getSharedPreferences("peanuts", MODE_PRIVATE).edit().putBoolean(PREF_DIRECT_IP_MODE, ipMode).apply();
    }

    private Button makeSmallTonalBtn(String label, View.OnClickListener click) {
        Button b = PUi.button(this, label, PUi.Kind.TONAL, click);
        b.setTextSize(12);
        b.setMinHeight(PUi.dp(this, 30));
        b.setMinimumHeight(PUi.dp(this, 30));
        int hp = PUi.dp(this, 10);
        b.setPadding(hp, 0, hp, 0);
        return b;
    }

    private void openDirectConnectSheet(EdenRecentRooms.Entry prefill, EdenRoomCode.Endpoint joinLink) {
        if (isFinishing() || isDestroyed()) return;
        dismissDirectConnectDialog();
        EdenRoomService.clearFailure();
        applyDisconnectedModeUi(EdenRoomService.current());

        EdenRoomConfig saved = EdenRoom.read(this);
        boolean startIpMode;
        String initCode = "";
        String initHost = saved.host;
        int initPort = saved.port;
        String initPass = saved.password;
        if (joinLink != null) {
            // Never leak a previous room's saved password onto a deep-linked server.
            initPass = "";
            initHost = joinLink.host;
            initPort = joinLink.port;
            if (joinLink.fromCode) {
                startIpMode = false;
                String rawCode = EdenRoomCode.encode(joinLink.host, joinLink.port);
                initCode = rawCode != null ? EdenRoomCode.format(rawCode) : "";
            } else {
                startIpMode = true;
            }
        } else if (prefill != null) {
            startIpMode = true;
            initHost = prefill.host;
            initPort = prefill.port;
            initPass = prefill.password;
        } else {
            startIpMode = readDirectIpModePref();
            String savedCode = EdenRoomCode.encode(saved.host, saved.port);
            if (savedCode != null) initCode = EdenRoomCode.format(savedCode);
            if (!startIpMode && initCode.isEmpty()) initPass = "";
        }
        directIpMode = startIpMode;
        directPortEditedByUser = false;
        directSuppressPortWatch = false;

        // Plain LinearLayout (Sheet.Body) — Sheet already wraps its custom view in one ScrollView
        Sheet.Body body = new Sheet.Body(this);
        body.add(PUi.small(this, "Joining as " + usernameLabel()), 0);

        LinearLayout labelRow = PUi.row(this);
        directModeHeading = Sheet.heading(this, startIpMode ? "Host & Port" : "Room code");
        labelRow.addView(directModeHeading, PUi.weight());
        directPasteBtn = makeSmallTonalBtn("Paste", v -> onDirectPasteClicked());
        labelRow.addView(directPasteBtn, PUi.wrap());
        directModeBtn = makeSmallTonalBtn(startIpMode ? "Use code" : "Use IP", v -> {
            boolean nextIpMode = !directIpMode;
            if (!nextIpMode && directCodeIn != null && directCodeIn.getText().toString().trim().isEmpty() && directPassIn != null) {
                directPassIn.setText("");
            }
            applyDirectMode(nextIpMode, true);
            cancelDirectPing(true);
        });
        LinearLayout.LayoutParams mblp = PUi.wrap();
        mblp.leftMargin = PUi.dp(this, 6);
        labelRow.addView(directModeBtn, mblp);
        body.add(labelRow, Sheet.LABEL);

        // OTP-style Room code input
        directCodeIn = makeField("XXXX-XXX",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        directCodeIn.setTextSize(24);
        directCodeIn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        directCodeIn.setGravity(Gravity.CENTER);
        directCodeIn.setLetterSpacing(0.2f);
        directCodeIn.setFilters(new InputFilter[]{new InputFilter.AllCaps()});
        int chp = PUi.dp(this, 12), cvp = PUi.dp(this, 10);
        directCodeIn.setPadding(chp, cvp, chp, cvp);
        directCodeIn.setText(initCode);
        directCodeIn.setSelection(directCodeIn.getText().length());
        body.add(directCodeIn, 6);

        directPreviewText = PUi.small(this, "");
        directPreviewText.setGravity(Gravity.CENTER_HORIZONTAL);
        directPreviewText.setTextColor(PUi.col(this, R.color.pn_leaf));
        directPreviewText.setVisibility(View.GONE);
        body.add(directPreviewText, 4);

        // IP / Domain + Port row
        LinearLayout hostPortRow = new LinearLayout(this);
        hostPortRow.setOrientation(LinearLayout.HORIZONTAL);
        hostPortRow.setGravity(Gravity.TOP);

        directHostIn = makeField("IP or domain",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        directHostIn.setText(initHost);
        directHostIn.setSelection(directHostIn.getText().length());
        LinearLayout.LayoutParams hColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f);
        hColLp.rightMargin = PUi.dp(this, 8);
        hostPortRow.addView(directHostIn, hColLp);

        directPortIn = makeField(String.valueOf(EdenRoomConfig.DEFAULT_PORT), InputType.TYPE_CLASS_NUMBER);
        directPortIn.setText(String.valueOf(initPort));
        hostPortRow.addView(directPortIn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        directHostPortRow = hostPortRow;
        body.add(hostPortRow, 6);

        directCodeIn.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                cancelDirectPing(true);
                updateDirectPreview();
            }
        });
        directHostIn.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                cancelDirectPing(true);
            }
        });
        directPortIn.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (!directSuppressPortWatch) directPortEditedByUser = true;
                cancelDirectPing(true);
            }
        });

        body.add(Sheet.heading(this, "Password (optional)"), Sheet.GROUP);
        directPassIn = makeField("Leave blank if room has no password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        directPassIn.setText(initPass);
        directPassIn.setImeOptions(EditorInfo.IME_ACTION_DONE);
        body.under(directPassIn);

        directPingText = PUi.small(this, "Ping: —");
        directPingBtn = PUi.button(this, "Ping", PUi.Kind.TONAL, v -> startDirectPing());
        body.add(makePingRow(directPingText, directPingBtn), Sheet.GROUP);

        directErrorBox = makeErrorBanner();
        body.add(directErrorBox, Sheet.LABEL);

        directLoadingText = PUi.small(this, "Connecting…");
        directLoadingRow = makeLoadingRow(directLoadingText);
        body.add(directLoadingRow, Sheet.GROUP);

        AlertDialog d = new Sheet(this)
                .setTitle("Direct Connect")
                .setView(body)
                .setPositiveButton("Connect", null)
                .setNegativeButton("Cancel", null)
                .setCancelable(true)
                .create();
        d.setCanceledOnTouchOutside(true);

        Runnable cancelAction = () -> cancelConnectModal(directConnecting, this::dismissDirectConnectDialog);
        d.setOnCancelListener(x -> cancelAction.run());

        Runnable submit = () -> {
            if (directConnecting) return;
            String pw = directPassIn.getText().toString();
            EdenRoomCode.Endpoint ep = resolveActiveDirectEndpoint(true);
            if (ep == null) return;

            String uErr = EdenRoomConfig.usernameError(savedUsername);
            if (uErr != null) {
                if (directErrorBox != null) {
                    directErrorBox.setText(uErr);
                    directErrorBox.setVisibility(View.VISIBLE);
                }
                return;
            }
            String pwErr = EdenRoomConfig.passwordError(pw);
            if (pwErr != null) { directPassIn.setError(pwErr); directPassIn.requestFocus(); return; }

            cancelDirectPing(false);
            saveDirectIpModePref(directIpMode);
            EdenRoomConfig form = new EdenRoomConfig(ep.host, ep.port, savedUsername, pw);
            EdenRoom.save(this, form);
            refreshDirectTileSubtitle();
            returnToPublicOnLeave = false;
            connectingLabel = form.host + ":" + form.port;
            setDirectModalBusy(true, "Connecting to " + connectingLabel + "…");
            if (!EdenRoomService.connect(this, form.host, form.port, form.username, form.password, false)) {
                connectingLabel = "";
                setDirectModalBusy(false, null);
                if (directErrorBox != null) {
                    directErrorBox.setText("Could not start room service.");
                    directErrorBox.setVisibility(View.VISIBLE);
                }
            }
        };

        directPassIn.setOnEditorActionListener((v, act, ev) -> {
            if (act != EditorInfo.IME_ACTION_DONE && act != EditorInfo.IME_ACTION_GO && act != EditorInfo.IME_ACTION_SEND) {
                return false;
            }
            submit.run();
            return true;
        });

        boolean emptyInitial = startIpMode ? initHost.isEmpty() : initCode.isEmpty();
        Window w = d.getWindow();
        if (emptyInitial) {
            if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        } else {
            body.setFocusableInTouchMode(true);
            if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }

        d.setOnShowListener(x -> {
            directConnectBtn = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (directConnectBtn != null) directConnectBtn.setOnClickListener(v -> submit.run());
            Button neg = d.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (neg != null) neg.setOnClickListener(v -> cancelAction.run());
            if (emptyInitial) {
                (directIpMode ? directHostIn : directCodeIn).requestFocus();
            } else {
                body.requestFocus();
            }
        });

        directConnectDialog = d;
        directConnecting = false;
        applyDirectMode(startIpMode, false);
        d.show();
    }

    private void applyDirectMode(boolean ipMode, boolean persist) {
        directIpMode = ipMode;
        if (persist) saveDirectIpModePref(ipMode);
        if (directModeHeading != null) directModeHeading.setText(ipMode ? "Host & Port" : "Room code");
        if (directModeBtn != null) directModeBtn.setText(ipMode ? "Use code" : "Use IP");
        if (directCodeIn != null) directCodeIn.setVisibility(ipMode ? View.GONE : View.VISIBLE);
        if (directHostPortRow != null) directHostPortRow.setVisibility(ipMode ? View.VISIBLE : View.GONE);
        updateDirectPreview();
    }

    private EdenRoomCode.Endpoint resolveActiveDirectEndpoint(boolean showError) {
        if (!directIpMode) {
            String raw = directCodeIn != null ? directCodeIn.getText().toString().trim() : "";
            EdenRoomCode.Endpoint ep = EdenRoomCode.decode(raw);
            if (ep == null) {
                if (showError && directCodeIn != null) {
                    directCodeIn.setError(raw.isEmpty() ? "Enter a 7 or 10-character room code." : "Enter a valid 7 or 10-character room code.");
                    directCodeIn.requestFocus();
                }
                return null;
            }
            return ep;
        }
        String h = directHostIn != null ? directHostIn.getText().toString() : "";
        String pRaw = directPortIn != null ? directPortIn.getText().toString() : "";
        EdenRoomCode.Resolved r = EdenRoomCode.resolveDirectConnect(h, pRaw, directPortEditedByUser);
        if (!r.isOk()) {
            if (showError) {
                if (r.portError && directPortIn != null) {
                    directPortIn.setError(r.error);
                    directPortIn.requestFocus();
                } else if (directHostIn != null) {
                    directHostIn.setError(r.error);
                    directHostIn.requestFocus();
                }
            }
            return null;
        }
        return r.endpoint;
    }

    private void onDirectPasteClicked() {
        if (directConnectDialog == null || !directConnectDialog.isShowing() || directConnecting) return;
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        ClipData clip = cm != null ? cm.getPrimaryClip() : null;
        CharSequence raw = (clip != null && clip.getItemCount() > 0) ? clip.getItemAt(0).coerceToText(this) : null;
        EdenRoomCode.Endpoint ep = raw != null ? EdenRoomCode.parsePaste(raw.toString()) : null;
        if (ep == null) {
            Toasts.makeText(this, "No room code, IP, or invite link in clipboard.", Toast.LENGTH_SHORT).show();
            return;
        }
        EdenRoomCode.Endpoint prev = resolveActiveDirectEndpoint(false);
        boolean changed = prev == null || !ep.host.equals(prev.host) || ep.port != prev.port;
        if (changed && directPassIn != null) directPassIn.setText("");

        if (ep.fromCode) {
            String rawCode = EdenRoomCode.encode(ep.host, ep.port);
            String fmt = rawCode != null ? EdenRoomCode.format(rawCode) : "";
            applyDirectMode(false, false);
            if (directCodeIn != null) {
                directCodeIn.setError(null);
                directCodeIn.setText(fmt);
                directCodeIn.setSelection(directCodeIn.getText().length());
            }
        } else {
            applyDirectMode(true, false);
            directSuppressPortWatch = true;
            try {
                if (directHostIn != null) {
                    directHostIn.setError(null);
                    directHostIn.setText(ep.host);
                    directHostIn.setSelection(directHostIn.getText().length());
                }
                if (directPortIn != null) {
                    directPortIn.setError(null);
                    directPortIn.setText(String.valueOf(ep.port));
                }
                directPortEditedByUser = false;
            } finally {
                directSuppressPortWatch = false;
            }
        }
        cancelDirectPing(true);
        updateDirectPreview();
    }

    private void updateDirectPreview() {
        if (directPreviewText == null) return;
        if (directIpMode || directCodeIn == null) {
            directPreviewText.setVisibility(View.GONE);
            return;
        }
        EdenRoomCode.Endpoint ep = EdenRoomCode.decode(directCodeIn.getText().toString().trim());
        if (ep != null) {
            directPreviewText.setText("\u2192 " + ep.host + ":" + ep.port);
            directPreviewText.setVisibility(View.VISIBLE);
        } else {
            directPreviewText.setVisibility(View.GONE);
        }
    }

    private void setDirectModalBusy(boolean busy, String statusMsg) {
        directConnecting = busy;
        if (directConnectDialog != null) directConnectDialog.setCanceledOnTouchOutside(!busy);
        if (directCodeIn != null) directCodeIn.setEnabled(!busy);
        if (directHostIn != null) directHostIn.setEnabled(!busy);
        if (directPortIn != null) directPortIn.setEnabled(!busy);
        if (directPassIn != null) directPassIn.setEnabled(!busy);
        if (directPasteBtn != null) directPasteBtn.setEnabled(!busy);
        if (directModeBtn != null) directModeBtn.setEnabled(!busy);
        if (directPingBtn != null) directPingBtn.setEnabled(!busy && !directPinging);
        if (directConnectBtn != null) {
            directConnectBtn.setEnabled(!busy);
            directConnectBtn.setText(busy ? "Connecting…" : "Connect");
        }
        if (directLoadingRow != null) {
            directLoadingRow.setVisibility(busy ? View.VISIBLE : View.GONE);
        }
        if (directLoadingText != null && statusMsg != null) {
            directLoadingText.setText(statusMsg);
        }
        if (busy && directErrorBox != null) {
            directErrorBox.setVisibility(View.GONE);
        }
    }

    private void dismissDirectConnectDialog() {
        cancelDirectPing(false);
        if (directConnectDialog != null) {
            directConnectDialog.setOnCancelListener(null);
            if (directConnectDialog.isShowing()) directConnectDialog.dismiss();
            directConnectDialog = null;
        }
        directCodeIn = null;
        directHostIn = null;
        directPortIn = null;
        directPassIn = null;
        directHostPortRow = null;
        directModeHeading = null;
        directPreviewText = null;
        directErrorBox = null;
        directLoadingText = null;
        directLoadingRow = null;
        directPasteBtn = null;
        directModeBtn = null;
        directPingText = null;
        directPingBtn = null;
        directConnectBtn = null;
        directConnecting = false;
        directPortEditedByUser = false;
        directSuppressPortWatch = false;
    }

    private void connectFromRecent(EdenRecentRooms.Entry e) {
        EdenRoomService.clearFailure();
        String uErr = EdenRoomConfig.usernameError(savedUsername);
        if (uErr != null) {
            hubErrorBox.setText(uErr);
            hubErrorBox.setVisibility(View.VISIBLE);
            openUsernameSheet();
            return;
        }
        String pwErr = EdenRoomConfig.passwordError(e.password);
        if (pwErr != null) {
            Toasts.makeText(this, pwErr, Toast.LENGTH_SHORT).show();
            return;
        }
        returnToPublicOnLeave = false;
        connectingLabel = e.displayName();
        EdenRoomService.connect(this, e.host, e.port, savedUsername, e.password, e.isPublic);
    }

    private void openPublicBrowse() {
        EdenRoomService.clearFailure();
        setPublicBrowse(true);
        if ((!publicLoaded || publicError != null) && !publicLoading) {
            fetchPublicRooms();
        } else if (!publicLoading) {
            renderPublicRooms();
        }
    }

    private void setPublicBrowse(boolean show) {
        if (show) {
            if (reorderingPins) {
                reorderingPins = false;
                refreshRecents();
            }
        } else {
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
        if (publicRefreshBtn != null) {
            publicRefreshBtn.setEnabled(false);
            publicRefreshBtn.setAlpha(0.42f);
        }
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
                if (publicRefreshBtn != null) {
                    publicRefreshBtn.setEnabled(true);
                    publicRefreshBtn.setAlpha(1f);
                }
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

    private void loadPublicFilterPrefs() {
        SharedPreferences p = getSharedPreferences("peanuts", MODE_PRIVATE);
        publicOpenOnly = p.getBoolean(PREF_PUBLIC_OPEN, true);
        publicNotFullOnly = p.getBoolean(PREF_PUBLIC_NOT_FULL, false);
        publicMyGamesOnly = p.getBoolean(PREF_PUBLIC_MY_GAMES, false);
        publicSort = EdenPublicRoom.Sort.fromKey(p.getString(PREF_PUBLIC_SORT, EdenPublicRoom.Sort.MOST_PLAYERS.key));
    }

    private void savePublicFilterPrefs() {
        getSharedPreferences("peanuts", MODE_PRIVATE).edit()
                .putBoolean(PREF_PUBLIC_OPEN, publicOpenOnly)
                .putBoolean(PREF_PUBLIC_NOT_FULL, publicNotFullOnly)
                .putBoolean(PREF_PUBLIC_MY_GAMES, publicMyGamesOnly)
                .putString(PREF_PUBLIC_SORT, publicSort.key)
                .apply();
    }

    private void refreshPersistedTitleIds() {
        if (isFinishing() || isDestroyed() || httpExec.isShutdown()) return;
        httpExec.execute(() -> {
            Set<Long> loaded = EdenRoom.loadPersistedTitleIds(getApplicationContext());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!loaded.equals(persistedTitleIds)) {
                    persistedTitleIds = loaded;
                    if (browsingPublic) renderPublicRooms();
                }
            });
        });
    }

    private Set<Long> ownedTitleIds() {
        Set<Long> scanned = EdenRoom.scannedTitleIds();
        Set<Long> persisted = persistedTitleIds;
        if (scanned.isEmpty()) return persisted;
        if (persisted.isEmpty()) return scanned;
        Set<Long> merged = new HashSet<>(scanned.size() + persisted.size());
        merged.addAll(scanned);
        merged.addAll(persisted);
        return merged;
    }

    private void openPublicSortSheet() {
        if (isFinishing() || isDestroyed()) return;
        dismissPublicSortDialog();
        EdenPublicRoom.Sort[] modes = EdenPublicRoom.Sort.values();
        String[] labels = new String[modes.length];
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            labels[i] = modes[i].label;
            if (modes[i] == publicSort) checked = i;
        }
        AlertDialog dialog = new Sheet(this)
                .setTitle("Sort rooms")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    publicSort = modes[which];
                    savePublicFilterPrefs();
                    styleFilterChips();
                    renderPublicRooms();
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .create();
        dialog.setOnDismissListener(x -> { if (publicSortDialog == dialog) publicSortDialog = null; });
        publicSortDialog = dialog;
        dialog.show();
    }

    private void dismissPublicSortDialog() {
        if (publicSortDialog != null) {
            if (publicSortDialog.isShowing()) publicSortDialog.dismiss();
            publicSortDialog = null;
        }
    }

    private void styleFilterChips() {
        styleFilterChip(publicOpenChip, publicOpenOnly);
        styleFilterChip(publicNotFullChip, publicNotFullOnly);
        styleFilterChip(publicMyGamesChip, publicMyGamesOnly);
        if (publicSortText != null) publicSortText.setText(publicSort.label);
    }

    private void styleFilterChip(TextView chip, boolean active) {
        int bg = PUi.col(this, active ? R.color.pn_primary : R.color.pn_tint);
        int fg = PUi.col(this, active ? R.color.pn_on_primary : R.color.pn_text_2);
        chip.setBackground(PUi.round(bg, PUi.dp(this, 999), 0, 0));
        chip.setTextColor(fg);
    }

    private void renderPublicRooms() {
        publicStatusBox.removeAllViews();
        if (publicScanNote != null) {
            publicScanNote.setVisibility(!publicLoading && publicError == null && publicMyGamesOnly && !EdenRoom.hasScanned()
                    ? View.VISIBLE : View.GONE);
        }
        if (publicLoading) {
            publicCountText.setText("—");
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
            publicCountText.setText("—");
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
                publicRooms, publicSearchIn.getText().toString(),
                publicOpenOnly, publicNotFullOnly,
                publicMyGamesOnly, ownedTitleIds(), publicSort);
        publicCountText.setText(filteredPublicRooms.size() + "/" + publicRooms.size());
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

        String activeGames = r.activeGamesDisplay();
        if (!activeGames.isEmpty()) {
            body.add(Sheet.heading(this, "Playing now"), Sheet.GROUP);
            TextView gamesText = PUi.small(this, activeGames);
            gamesText.setMaxLines(2);
            gamesText.setEllipsize(TextUtils.TruncateAt.END);
            body.under(gamesText);

            TextView moreBtn = PUi.text(this, "Show more", 13, R.color.pn_accent, 600);
            moreBtn.setPadding(0, PUi.dp(this, 6), PUi.dp(this, 12), PUi.dp(this, 4));
            moreBtn.setClickable(true);
            moreBtn.setFocusable(true);
            moreBtn.setVisibility(View.GONE);
            final boolean[] expanded = {false};
            gamesText.addOnLayoutChangeListener((v, l, t, ri, b, ol, ot, or, ob) -> {
                if (expanded[0]) return;
                Layout layout = gamesText.getLayout();
                boolean overflow = layout != null && layout.getLineCount() > 0
                        && layout.getEllipsisCount(layout.getLineCount() - 1) > 0;
                int want = overflow ? View.VISIBLE : View.GONE;
                if (moreBtn.getVisibility() != want) {
                    gamesText.post(() -> {
                        if (!expanded[0]) moreBtn.setVisibility(want);
                    });
                }
            });
            moreBtn.setOnClickListener(v -> {
                expanded[0] = !expanded[0];
                gamesText.setMaxLines(expanded[0] ? Integer.MAX_VALUE : 2);
                gamesText.setEllipsize(expanded[0] ? null : TextUtils.TruncateAt.END);
                moreBtn.setText(expanded[0] ? "Show less" : "Show more");
            });
            body.add(moreBtn, 0);
        }

        publicModalErrorBox = makeErrorBanner();
        body.add(publicModalErrorBox, Sheet.LABEL);

        body.add(Sheet.heading(this, "Username"), Sheet.GROUP);
        publicModalUserIn = makeField("4-20 chars (blank = auto)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        publicModalUserIn.setText(savedUsername);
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

        publicModalLoadingText = PUi.small(this, "Connecting…");
        publicModalLoadingRow = makeLoadingRow(publicModalLoadingText);
        body.add(publicModalLoadingRow, Sheet.GROUP);

        AlertDialog d = new Sheet(this)
                .setTitle(r.name)
                .setView(body)
                .setPositiveButton("Connect", null)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Ping…", null)
                .setCancelable(true)
                .create();
        d.setCanceledOnTouchOutside(true);
        publicModalPingBtn = d.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (publicModalPingBtn != null) {
            publicModalPingDefaultColor = publicModalPingBtn.getCurrentTextColor();
            publicModalPingBtn.setOnClickListener(v -> startPublicModalPing(r));
            setPublicModalPingEnabled(false);
        }

        Runnable cancelAction = () -> cancelConnectModal(publicModalConnecting, this::dismissPublicConfirmDialog);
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
            saveSharedUsername(cleanUser);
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

    private static int pingColorRes(int rttMs) {
        switch (EdenLobbyState.pingTier(rttMs)) {
            case 0: return R.color.pn_leaf;
            case 1: return R.color.pn_accent;
            default: return R.color.pn_danger;
        }
    }

    private void applyPingText(TextView tv, int rttMs) {
        if (rttMs < 0) {
            tv.setText("Ping: unreachable");
            tv.setTextColor(PUi.col(this, R.color.pn_danger));
            return;
        }
        tv.setText("Ping: " + rttMs + " ms");
        tv.setTextColor(PUi.col(this, pingColorRes(rttMs)));
    }

    private void startDirectPing() {
        if (directConnectDialog == null || !directConnectDialog.isShowing() || directConnecting) return;
        EdenRoomCode.Endpoint ep = resolveActiveDirectEndpoint(true);
        if (ep == null) return;
        int port = ep.port;
        String host = ep.host;
        directPinging = true;
        if (directPingBtn != null) directPingBtn.setEnabled(false);
        if (directPingText != null) {
            directPingText.setText("Ping: checking…");
            directPingText.setTextColor(PUi.col(this, R.color.pn_text_2));
        }
        launchPing(host, port, rtt -> {
            if (directConnectDialog == null || !directConnectDialog.isShowing()) return;
            directPinging = false;
            if (directPingBtn != null) directPingBtn.setEnabled(!directConnecting);
            if (directPingText != null) applyPingText(directPingText, rtt);
        });
    }

    private void cancelDirectPing(boolean resetText) {
        boolean was = directPinging;
        if (was) {
            EdenLobbyNative.setPingGen(PING_GEN.incrementAndGet());
            directPinging = false;
        }
        if (directPingBtn != null) directPingBtn.setEnabled(!directConnecting);
        if (resetText && directPingText != null) {
            directPingText.setText("Ping: —");
            directPingText.setTextColor(PUi.col(this, R.color.pn_text_2));
        }
    }

    private void setPublicModalPingEnabled(boolean enabled) {
        if (publicModalPingBtn == null) return;
        publicModalPingBtn.setEnabled(enabled);
        publicModalPingBtn.setAlpha(enabled ? 1f : 0.42f);
    }

    private void applyPingButtonText(Button btn, int rttMs) {
        if (rttMs < 0) {
            btn.setText("Offline");
            btn.setTextColor(PUi.col(this, R.color.pn_danger));
            return;
        }
        btn.setText(rttMs + " ms");
        btn.setTextColor(PUi.col(this, pingColorRes(rttMs)));
    }

    private void startPublicModalPing(EdenPublicRoom r) {
        if (publicConfirmDialog == null || !publicConfirmDialog.isShowing() || publicModalConnecting) return;
        publicModalPinging = true;
        if (publicModalPingBtn != null) {
            publicModalPingBtn.setText("Ping…");
            publicModalPingBtn.setTextColor(publicModalPingDefaultColor);
            setPublicModalPingEnabled(false);
        }
        launchPing(r.address, r.port, rtt -> {
            if (publicConfirmDialog == null || !publicConfirmDialog.isShowing()) return;
            publicModalPinging = false;
            setPublicModalPingEnabled(!publicModalConnecting);
            if (publicModalPingBtn != null) applyPingButtonText(publicModalPingBtn, rtt);
        });
    }

    private void cancelPublicPing(boolean resetLabel) {
        boolean was = publicModalPinging;
        if (was) {
            EdenLobbyNative.setPingGen(PING_GEN.incrementAndGet());
            publicModalPinging = false;
        }
        setPublicModalPingEnabled(!publicModalConnecting);
        if (resetLabel && was && publicModalPingBtn != null) {
            publicModalPingBtn.setText("Ping");
            publicModalPingBtn.setTextColor(publicModalPingDefaultColor);
        }
    }

    private void setPublicModalBusy(boolean busy, String statusMsg) {
        publicModalConnecting = busy;
        if (publicConfirmDialog != null) publicConfirmDialog.setCanceledOnTouchOutside(!busy);
        if (publicModalUserIn != null) publicModalUserIn.setEnabled(!busy);
        if (publicModalPassIn != null) publicModalPassIn.setEnabled(!busy);
        setPublicModalPingEnabled(!busy && !publicModalPinging);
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
        publicModalPingBtn = null;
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
        if (recentCard == null || recentList == null || pinnedCard == null || pinnedList == null) return;
        List<EdenRecentRooms.Entry> entries = EdenRoom.readRecents(this);
        List<EdenRecentRooms.Entry> pinned = new java.util.ArrayList<>();
        List<EdenRecentRooms.Entry> recent = new java.util.ArrayList<>();
        for (EdenRecentRooms.Entry e : entries) {
            if (e.pinned) pinned.add(e);
            else recent.add(e);
        }
        if (pinned.size() < 2) reorderingPins = false;
        if (pinnedReorderBtn != null) {
            pinnedReorderBtn.setVisibility(pinned.size() >= 2 ? View.VISIBLE : View.GONE);
            pinnedReorderBtn.setText(reorderingPins ? "Done" : "Reorder");
        }

        pinnedList.removeAllViews();
        if (pinned.isEmpty()) {
            pinnedCard.setVisibility(View.GONE);
        } else {
            pinnedCard.setVisibility(View.VISIBLE);
            for (int i = 0; i < pinned.size(); i++) {
                PUi.add(pinnedList, buildRoomRow(pinned.get(i), reorderingPins, i, pinned.size()), 6);
            }
        }

        recentList.removeAllViews();
        if (recent.isEmpty()) {
            recentCard.setVisibility(View.GONE);
        } else {
            recentCard.setVisibility(View.VISIBLE);
            for (EdenRecentRooms.Entry e : recent) {
                PUi.add(recentList, buildRoomRow(e, false, -1, 0), 6);
            }
        }
    }

    private LinearLayout buildRoomRow(EdenRecentRooms.Entry e, boolean reorderMode, int pinIdx, int pinCount) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(PUi.round(PUi.col(this, R.color.pn_tint), PUi.dp(this, 14), 0, 0));
        row.setPadding(PUi.dp(this, 6), PUi.dp(this, 8), PUi.dp(this, 6), PUi.dp(this, 8));

        int starIcon = e.pinned ? R.drawable.ic_star : R.drawable.ic_star_outline;
        int starColor = e.pinned ? R.color.pn_accent : R.color.pn_text_2;
        String starDesc = (e.pinned ? "Unpin " : "Pin ") + e.displayName();
        ImageView star = PUi.iconButton(this, starIcon, starDesc, PUi.Kind.QUIET, v -> {
            if (reorderMode) return;
            boolean changed = EdenRoom.togglePinRecent(this, e.host, e.port);
            if (!changed && !e.pinned) {
                Toasts.makeText(this, "Up to " + EdenRecentRooms.MAX_PINNED + " pinned rooms.", Toast.LENGTH_SHORT).show();
            }
            refreshRecents();
        });
        star.setImageDrawable(PUi.icon(this, starIcon, starColor));
        if (reorderMode) {
            star.setEnabled(false);
            star.setAlpha(0.35f);
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
        slp.rightMargin = PUi.dp(this, 2);
        row.addView(star, slp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        if (!reorderMode) {
            info.setClickable(true);
            info.setFocusable(true);
            info.setOnClickListener(v -> connectFromRecent(e));
        }

        TextView title = PUi.text(this, e.displayName(), 14, R.color.pn_text, 700);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title, PUi.fill());

        TextView sub = PUi.small(this, e.addressLabel());
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        PUi.add(info, sub, 2);

        row.addView(info, PUi.weight());

        if (reorderMode) {
            ImageView up = PUi.iconButton(this, R.drawable.ic_chevron, "Move " + e.displayName() + " up", PUi.Kind.QUIET, v -> {
                if (EdenRoom.movePinRecent(this, e.host, e.port, -1)) refreshRecents();
            });
            up.setImageDrawable(PUi.icon(this, R.drawable.ic_chevron, R.color.pn_text_2));
            up.setRotation(-90f);
            boolean canUp = pinIdx > 0;
            up.setEnabled(canUp);
            up.setAlpha(canUp ? 1f : 0.28f);
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
            ulp.leftMargin = PUi.dp(this, 4);
            row.addView(up, ulp);

            ImageView down = PUi.iconButton(this, R.drawable.ic_chevron, "Move " + e.displayName() + " down", PUi.Kind.QUIET, v -> {
                if (EdenRoom.movePinRecent(this, e.host, e.port, 1)) refreshRecents();
            });
            down.setImageDrawable(PUi.icon(this, R.drawable.ic_chevron, R.color.pn_text_2));
            down.setRotation(90f);
            boolean canDown = pinIdx < pinCount - 1;
            down.setEnabled(canDown);
            down.setAlpha(canDown ? 1f : 0.28f);
            LinearLayout.LayoutParams dnlp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
            dnlp.leftMargin = PUi.dp(this, 2);
            row.addView(down, dnlp);
            return row;
        }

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

        ImageView fill = PUi.iconButton(this, R.drawable.ic_edit, "Edit " + e.displayName(), PUi.Kind.QUIET,
                v -> openDirectConnectSheet(e));
        fill.setImageDrawable(PUi.icon(this, R.drawable.ic_edit, R.color.pn_text_2));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
        flp.leftMargin = PUi.dp(this, 4);
        row.addView(fill, flp);

        if (!e.pinned) {
            ImageView del = PUi.iconButton(this, R.drawable.ic_close, "Remove " + e.displayName(), PUi.Kind.QUIET, v -> {
                EdenRoom.removeRecent(this, e.host, e.port);
                refreshRecents();
            });
            del.setImageDrawable(PUi.icon(this, R.drawable.ic_close, R.color.pn_text_2));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(PUi.dp(this, 36), PUi.dp(this, 36));
            dlp.leftMargin = PUi.dp(this, 2);
            row.addView(del, dlp);
        }
        return row;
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
        dismissModDialog();
        dismissShareDialog();
        hubScroll.setVisibility(browsingPublic ? View.GONE : View.VISIBLE);
        publicRoot.setVisibility(browsingPublic ? View.VISIBLE : View.GONE);
        lobbyRoot.setVisibility(View.GONE);
        if (shareBtn != null) shareBtn.setVisibility(View.GONE);
        disconnectBtn.setVisibility(View.GONE);
        headerStatusChip.setVisibility(View.GONE);
        headerUserPill.setVisibility(browsingPublic ? View.GONE : View.VISIBLE);
        publicUrlBtn.setVisibility(browsingPublic ? View.VISIBLE : View.GONE);
        publicRefreshBtn.setVisibility(browsingPublic ? View.VISIBLE : View.GONE);
        setHeaderTitle(browsingPublic ? "Public rooms" : "Eden Room");

        String err = s != null ? s.error : "";
        boolean modalOpen = (publicConfirmDialog != null && publicConfirmDialog.isShowing())
                || (directConnectDialog != null && directConnectDialog.isShowing())
                || (hostDialog != null && hostDialog.isShowing());
        if (browsingPublic) {
            hubErrorBox.setVisibility(View.GONE);
            if (!modalOpen && !err.isEmpty()) {
                publicConnectErrorBox.setText(err);
                publicConnectErrorBox.setVisibility(View.VISIBLE);
            } else {
                publicConnectErrorBox.setVisibility(View.GONE);
            }
        } else {
            publicConnectErrorBox.setVisibility(View.GONE);
            if (!modalOpen && !err.isEmpty()) {
                hubErrorBox.setText(err);
                hubErrorBox.setVisibility(View.VISIBLE);
            } else {
                hubErrorBox.setVisibility(View.GONE);
            }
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
            boolean publicModalOpen = publicConfirmDialog != null && publicConfirmDialog.isShowing();
            boolean directModalOpen = directConnectDialog != null && directConnectDialog.isShowing();
            boolean hostModalOpen = hostDialog != null && hostDialog.isShowing();
            if (s.state == EdenLobbyState.CONNECTING) {
                String target = !connectingLabel.isEmpty() ? connectingLabel
                        : (s.address != null && !s.address.isEmpty() ? s.address : "room");
                if (hostModalOpen) {
                    dismissConnectingDialog();
                    setHostModalBusy(true, "Starting " + target + "\u2026");
                } else if (publicModalOpen) {
                    dismissConnectingDialog();
                    setPublicModalBusy(true, "Connecting to " + target + "…");
                } else if (directModalOpen) {
                    dismissConnectingDialog();
                    setDirectModalBusy(true, "Connecting to " + target + "…");
                } else {
                    showConnectingDialog(s);
                }
            } else {
                dismissConnectingDialog();
                connectingLabel = "";
                if (hostModalOpen) {
                    setHostModalBusy(false, null);
                    showModalError(hostErrorBox, s);
                }
                if (publicModalOpen) {
                    setPublicModalBusy(false, null);
                    showModalError(publicModalErrorBox, s);
                }
                if (directModalOpen) {
                    setDirectModalBusy(false, null);
                    showModalError(directErrorBox, s);
                }
            }
            return;
        }

        dismissUsernameDialog();
        dismissDirectConnectDialog();
        dismissHostDialog();
        dismissPublicSortDialog();
        dismissPublicConfirmDialog();
        dismissConnectingDialog();
        reorderingPins = false;
        connectingLabel = "";
        browsingPublic = false;
        hubErrorBox.setVisibility(View.GONE);
        publicConnectErrorBox.setVisibility(View.GONE);
        hubScroll.setVisibility(View.GONE);
        publicRoot.setVisibility(View.GONE);
        headerUserPill.setVisibility(View.GONE);
        publicUrlBtn.setVisibility(View.GONE);
        publicRefreshBtn.setVisibility(View.GONE);
        lobbyRoot.setVisibility(View.VISIBLE);
        disconnectBtn.setVisibility(View.VISIBLE);

        boolean isHost = EdenRoomService.isHosting();
        if (shareBtn != null) shareBtn.setVisibility(isHost ? View.VISIBLE : View.GONE);
        disconnectBtn.setContentDescription(isHost ? "Close room" : "Disconnect");

        headerStatusChip.setVisibility(View.VISIBLE);
        if (s.state == EdenLobbyState.CONNECTED) {
            String countText = s.slots > 0 ? s.members.size() + "/" + s.slots : String.valueOf(s.members.size());
            if (isHost) {
                headerStatusChip.setText("Host \u00b7 " + countText);
                headerStatusChip.setTextColor(PUi.col(this, R.color.pn_leaf));
            } else if (s.rttMs > 0) {
                String rttPart = s.rttMs + " ms";
                SpannableStringBuilder sb = new SpannableStringBuilder(countText).append(" \u00b7 ");
                int start = sb.length();
                sb.append(rttPart);
                sb.setSpan(new ForegroundColorSpan(PUi.col(this, R.color.pn_leaf)), 0, start, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(PUi.col(this, pingColorRes(s.rttMs))), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                headerStatusChip.setText(sb);
            } else {
                headerStatusChip.setText(countText + " online");
                headerStatusChip.setTextColor(PUi.col(this, R.color.pn_leaf));
            }
        } else {
            headerStatusChip.setText("Reconnecting…");
            headerStatusChip.setTextColor(PUi.col(this, R.color.pn_accent));
        }

        if (s.version == lastRenderedVersion && s.state == lastState) return;
        lastRenderedVersion = s.version;
        lastState = s.state;

        String roomTitle = !s.roomName.isEmpty() ? s.roomName : (!s.address.isEmpty() ? s.address : "Eden Room");
        setHeaderTitle(roomTitle);

        boolean joined = s.state == EdenLobbyState.CONNECTED;
        chatIn.setEnabled(joined);
        sendBtn.setEnabled(joined);
        chatIn.setHint(joined ? "Message the room…" : "Waiting for connection…");

        renderMembers(s);
        renderChat(s);
    }

    private void setHeaderTitle(String title) {
        View c = headerRow.getChildCount() > 1 ? headerRow.getChildAt(1) : null;
        if (c instanceof TextView) ((TextView) c).setText(title);
    }

    private void onDisconnectClicked() {
        if (!EdenRoomService.isHosting()) {
            EdenRoomService.disconnect(this);
            return;
        }
        if (isFinishing() || isDestroyed()) return;
        showModDialog(new Sheet(this)
                .setTitle("Close room?")
                .setMessage("All connected players will be disconnected.")
                .setPositiveButton("Close room", (x, w) -> EdenRoomService.disconnect(this))
                .setNegativeButton("Cancel", null)
                .create());
    }

    private void openHostSheet() {
        if (isFinishing() || isDestroyed()) return;
        dismissHostDialog();
        EdenRoomService.clearFailure();
        applyDisconnectedModeUi(EdenRoomService.current());

        EdenHostConfig saved = EdenRoom.readHostConfig(this);
        String initName = saved.roomName.isEmpty() ? EdenHostConfig.defaultRoomName(savedUsername) : saved.roomName;

        Sheet.Body body = new Sheet.Body(this);
        body.add(PUi.small(this, "Hosting as " + usernameLabel() + ". Friends on your Wi-Fi or VPN can join."), 0);

        body.add(Sheet.heading(this, "Room name"), Sheet.GROUP);
        hostNameIn = makeField("1 to 64 characters",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        hostNameIn.setText(initName);
        hostNameIn.setSelection(hostNameIn.getText().length());
        body.under(hostNameIn);

        LinearLayout portSlotsRow = new LinearLayout(this);
        portSlotsRow.setOrientation(LinearLayout.HORIZONTAL);
        portSlotsRow.setGravity(Gravity.TOP);

        LinearLayout portCol = new LinearLayout(this);
        portCol.setOrientation(LinearLayout.VERTICAL);
        PUi.add(portCol, Sheet.heading(this, "Port (optional)"), 0);
        hostPortIn = makeField(String.valueOf(EdenRoomConfig.DEFAULT_PORT), InputType.TYPE_CLASS_NUMBER);
        if (saved.port != EdenRoomConfig.DEFAULT_PORT) hostPortIn.setText(String.valueOf(saved.port));
        PUi.add(portCol, hostPortIn, 4);
        LinearLayout.LayoutParams pColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pColLp.rightMargin = PUi.dp(this, 8);
        portSlotsRow.addView(portCol, pColLp);

        LinearLayout slotsCol = new LinearLayout(this);
        slotsCol.setOrientation(LinearLayout.VERTICAL);
        PUi.add(slotsCol, Sheet.heading(this, "Max players"), 0);
        hostSlotsIn = makeField("2-16", InputType.TYPE_CLASS_NUMBER);
        hostSlotsIn.setText(String.valueOf(saved.slots));
        PUi.add(slotsCol, hostSlotsIn, 4);
        portSlotsRow.addView(slotsCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        body.add(portSlotsRow, Sheet.LABEL);

        body.add(Sheet.heading(this, "Password (optional)"), Sheet.GROUP);
        hostPassIn = makeField("Leave blank for no password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hostPassIn.setText(saved.password);
        hostPassIn.setImeOptions(EditorInfo.IME_ACTION_DONE);
        body.under(hostPassIn);

        hostErrorBox = makeErrorBanner();
        body.add(hostErrorBox, Sheet.LABEL);

        hostLoadingText = PUi.small(this, "Starting room\u2026");
        hostLoadingRow = makeLoadingRow(hostLoadingText);
        body.add(hostLoadingRow, Sheet.GROUP);

        AlertDialog d = new Sheet(this)
                .setTitle("Host a Room")
                .setView(body)
                .setPositiveButton("Start hosting", null)
                .setNegativeButton("Cancel", null)
                .setCancelable(true)
                .create();
        d.setCanceledOnTouchOutside(true);

        Runnable cancelAction = () -> cancelConnectModal(hostStarting, this::dismissHostDialog);
        d.setOnCancelListener(x -> cancelAction.run());

        Runnable submit = () -> {
            if (hostStarting) return;
            String rn = hostNameIn.getText().toString();
            String pRaw = hostPortIn.getText().toString();
            String sRaw = hostSlotsIn.getText().toString();
            String pw = hostPassIn.getText().toString();

            String rnErr = EdenHostConfig.roomNameError(rn);
            if (rnErr != null) { hostNameIn.setError(rnErr); hostNameIn.requestFocus(); return; }
            String pErr = EdenHostConfig.portError(pRaw);
            if (pErr != null) { hostPortIn.setError(pErr); hostPortIn.requestFocus(); return; }
            String sErr = EdenHostConfig.slotsError(sRaw);
            if (sErr != null) { hostSlotsIn.setError(sErr); hostSlotsIn.requestFocus(); return; }
            String uErr = EdenRoomConfig.usernameError(savedUsername);
            if (uErr != null) {
                if (hostErrorBox != null) { hostErrorBox.setText(uErr); hostErrorBox.setVisibility(View.VISIBLE); }
                return;
            }
            String pwErr = EdenHostConfig.passwordError(pw);
            if (pwErr != null) { hostPassIn.setError(pwErr); hostPassIn.requestFocus(); return; }

            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            }

            EdenHostConfig cfg = new EdenHostConfig(rn, EdenHostConfig.parsePort(pRaw), EdenHostConfig.parseSlots(sRaw), pw);
            EdenRoom.saveHostConfig(this, cfg);
            returnToPublicOnLeave = false;
            connectingLabel = cfg.roomName;
            setHostModalBusy(true, "Starting " + cfg.roomName + "\u2026");
            if (!EdenRoomService.host(this, cfg.roomName, cfg.port, cfg.slots, savedUsername, cfg.password)) {
                connectingLabel = "";
                setHostModalBusy(false, null);
                if (hostErrorBox != null) {
                    hostErrorBox.setText("Could not start room service.");
                    hostErrorBox.setVisibility(View.VISIBLE);
                }
            }
        };

        hostPassIn.setOnEditorActionListener((v, act, ev) -> {
            if (act != EditorInfo.IME_ACTION_DONE && act != EditorInfo.IME_ACTION_GO) return false;
            submit.run();
            return true;
        });

        d.setOnShowListener(x -> {
            hostStartBtn = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (hostStartBtn != null) hostStartBtn.setOnClickListener(v -> submit.run());
            Button neg = d.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (neg != null) neg.setOnClickListener(v -> cancelAction.run());
        });

        hostDialog = d;
        hostStarting = false;
        d.show();
    }

    private void setHostModalBusy(boolean busy, String statusMsg) {
        hostStarting = busy;
        if (hostDialog != null) hostDialog.setCanceledOnTouchOutside(!busy);
        if (hostNameIn != null) hostNameIn.setEnabled(!busy);
        if (hostPortIn != null) hostPortIn.setEnabled(!busy);
        if (hostSlotsIn != null) hostSlotsIn.setEnabled(!busy);
        if (hostPassIn != null) hostPassIn.setEnabled(!busy);
        if (hostStartBtn != null) {
            hostStartBtn.setEnabled(!busy);
            hostStartBtn.setText(busy ? "Starting\u2026" : "Start hosting");
        }
        if (hostLoadingRow != null) hostLoadingRow.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (hostLoadingText != null && statusMsg != null) hostLoadingText.setText(statusMsg);
        if (busy && hostErrorBox != null) hostErrorBox.setVisibility(View.GONE);
    }

    private void dismissHostDialog() {
        if (hostDialog != null) {
            hostDialog.setOnCancelListener(null);
            if (hostDialog.isShowing()) hostDialog.dismiss();
            hostDialog = null;
        }
        hostNameIn = null;
        hostPortIn = null;
        hostSlotsIn = null;
        hostPassIn = null;
        hostErrorBox = null;
        hostLoadingText = null;
        hostLoadingRow = null;
        hostStartBtn = null;
        hostStarting = false;
    }

    private void copyToClipboard(String label, String text, String toastMsg) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toasts.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
        }
    }

    private void shareRoomMessage(String roomName, String formattedCode, String ipPort, String link) {
        String title = (roomName != null && !roomName.isEmpty()) ? roomName : "Eden Room";
        String msg = "Join " + title + " on Peanuts Eden\n"
                + "Room code: " + formattedCode + "\n"
                + "IP:Port: " + ipPort + "\n"
                + link;
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, msg);
        try {
            startActivity(Intent.createChooser(send, "Share room"));
        } catch (ActivityNotFoundException e) {
            Toasts.makeText(this, "No app available to share.", Toast.LENGTH_SHORT).show();
        }
    }

    private LinearLayout makeShareActionBtn(Drawable icon, String label, String desc, View.OnClickListener click) {
        LinearLayout btn = new LinearLayout(this);
        btn.setOrientation(LinearLayout.VERTICAL);
        btn.setGravity(Gravity.CENTER);
        btn.setMinimumWidth(PUi.dp(this, 40));
        btn.setMinimumHeight(PUi.dp(this, 42));
        btn.setPadding(PUi.dp(this, 5), PUi.dp(this, 5), PUi.dp(this, 5), PUi.dp(this, 4));
        btn.setBackground(ThemeParts.pressable(this, ThemeParts.Part.BUTTON,
                PUi.col(this, R.color.pn_card), PUi.dp(this, 10), PUi.col(this, R.color.pn_card_stroke), PUi.dp(this, 1)));
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setContentDescription(desc);
        btn.setOnClickListener(click);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(icon);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        btn.addView(iv, new LinearLayout.LayoutParams(PUi.dp(this, 16), PUi.dp(this, 16)));

        TextView tv = PUi.text(this, label, 8, R.color.pn_text_2, 600);
        tv.setSingleLine(true);
        tv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams tlp = PUi.wrap();
        tlp.topMargin = PUi.dp(this, 2);
        btn.addView(tv, tlp);
        return btn;
    }

    private void openShareSheet() {
        if (isFinishing() || isDestroyed() || !EdenRoomService.isHosting()) return;
        dismissShareDialog();
        EdenLobbyState s = EdenRoomService.current();
        int port = EdenRoomConfig.DEFAULT_PORT;
        int colon = s.address.lastIndexOf(':');
        if (colon >= 0) {
            int p = EdenRoomConfig.parsePort(s.address.substring(colon + 1));
            if (p > 0) port = p;
        }
        Sheet.Body body = new Sheet.Body(this);
        List<EdenHostConfig.ShareAddr> addrs = EdenRoom.shareableAddresses(this);
        if (addrs.isEmpty()) {
            body.note("Connect to Wi-Fi or a VPN to share this room (port " + port + ").");
            AlertDialog d = new Sheet(this)
                    .setTitle("Share room")
                    .setView(body)
                    .setPositiveButton("Refresh", (x, w) -> openShareSheet())
                    .setNegativeButton("Close", null)
                    .create();
            d.setOnDismissListener(x -> { if (shareDialog == d) shareDialog = null; });
            shareDialog = d;
            d.show();
            return;
        }
        for (int i = 0; i < addrs.size(); i++) {
            EdenHostConfig.ShareAddr a = addrs.get(i);
            String ipPort = a.ip + ":" + port;
            String rawCode = EdenRoomCode.encode(a.ip, port);
            String fmtCode = rawCode != null ? EdenRoomCode.format(rawCode) : ipPort;
            String link = EdenRoomCode.inviteLink(a.ip, port);

            LinearLayout card = PUi.inner(this, R.color.pn_tint);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            int cp = PUi.dp(this, 12);
            card.setPadding(cp, PUi.dp(this, 10), cp, PUi.dp(this, 10));

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);

            TextView codeTv = PUi.text(this, fmtCode, 17, R.color.pn_text, 800);
            codeTv.setSingleLine(true);
            codeTv.setEllipsize(TextUtils.TruncateAt.END);
            left.addView(codeTv, PUi.fill());

            TextView ipTv = PUi.text(this, ipPort, 12, R.color.pn_text_2, 400);
            ipTv.setSingleLine(true);
            ipTv.setEllipsize(TextUtils.TruncateAt.END);
            PUi.add(left, ipTv, 2);

            card.addView(left, PUi.weight());

            int gap = PUi.dp(this, 4);
            LinearLayout copyCodeBtn = makeShareActionBtn(
                    PUi.icon(this, R.drawable.ic_copy, R.color.pn_text), "Code", "Copy room code",
                    v -> copyToClipboard("Eden room code", fmtCode, "Copied " + fmtCode));
            LinearLayout.LayoutParams cclp = PUi.wrap();
            cclp.leftMargin = PUi.dp(this, 6);
            card.addView(copyCodeBtn, cclp);

            LinearLayout copyIpBtn = makeShareActionBtn(
                    PUi.icon(this, R.drawable.ic_copy, R.color.pn_text), "IP", "Copy IP:Port",
                    v -> copyToClipboard("Eden room address", ipPort, "Copied " + ipPort));
            LinearLayout.LayoutParams cilp = PUi.wrap();
            cilp.leftMargin = gap;
            card.addView(copyIpBtn, cilp);

            if (link != null) {
                Drawable sd = Icons.get(this, "share", Icons.Ink.NORMAL);
                if (sd == null) sd = PUi.icon(this, android.R.drawable.ic_menu_share, R.color.pn_text);
                LinearLayout rowShareBtn = makeShareActionBtn(sd, "Share", "Share room",
                        v -> shareRoomMessage(s.roomName, fmtCode, ipPort, link));
                LinearLayout.LayoutParams rslp = PUi.wrap();
                rslp.leftMargin = gap;
                card.addView(rowShareBtn, rslp);
            }
            body.add(card, i == 0 ? 0 : Sheet.GROUP);
        }
        AlertDialog d = new Sheet(this)
                .setTitle("Share room")
                .setView(body)
                .setPositiveButton("Close", null)
                .create();
        d.setOnDismissListener(x -> { if (shareDialog == d) shareDialog = null; });
        shareDialog = d;
        d.show();
    }

    private void dismissShareDialog() {
        if (shareDialog != null) {
            if (shareDialog.isShowing()) shareDialog.dismiss();
            shareDialog = null;
        }
    }

    private void refreshBannedButton(boolean isHost) {
        if (bannedBtn == null) return;
        int n = isHost ? EdenRoomService.banList().length : 0;
        bannedBtn.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        if (n > 0) bannedBtn.setText("Banned (" + n + ")");
    }

    private void showModDialog(AlertDialog d) {
        dismissModDialog();
        d.setOnDismissListener(x -> { if (modDialog == d) modDialog = null; });
        modDialog = d;
        d.show();
    }

    private void dismissModDialog() {
        if (modDialog != null) {
            if (modDialog.isShowing()) modDialog.dismiss();
            modDialog = null;
        }
    }

    private void scheduleBannedRefresh() {
        if (playersList == null) return;
        playersList.removeCallbacks(refreshBannedTask);
        playersList.postDelayed(refreshBannedTask, 80);
    }

    private void openMemberModSheet(EdenLobbyState.Member m) {
        if (isFinishing() || isDestroyed() || !EdenRoomService.isHosting()) return;
        Sheet.Body body = new Sheet.Body(this);
        body.text(m.gameDisplay());
        showModDialog(new Sheet(this)
                .setTitle(m.nick)
                .setView(body)
                .setPositiveButton("Kick", (x, w) -> confirmModAction(m.nick, false))
                .setNeutralButton("Ban", (x, w) -> confirmModAction(m.nick, true))
                .setNegativeButton("Cancel", null)
                .create());
    }

    private void confirmModAction(String nick, boolean ban) {
        showModDialog(new Sheet(this)
                .setTitle((ban ? "Ban " : "Kick ") + nick + "?")
                .setMessage(ban ? "They will be disconnected and their IP blocked for this session."
                        : "They will be disconnected from the room.")
                .setPositiveButton(ban ? "Ban" : "Kick", (x, w) -> {
                    boolean ok = ban ? EdenRoomService.ban(nick) : EdenRoomService.kick(nick);
                    Toasts.makeText(this, ok ? (ban ? "Banned " : "Kicked ") + nick : "Action failed.", Toast.LENGTH_SHORT).show();
                    if (ban) scheduleBannedRefresh();
                })
                .setNegativeButton("Cancel", null)
                .create());
    }

    private void openBannedSheet() {
        if (isFinishing() || isDestroyed() || !EdenRoomService.isHosting()) return;
        String[] bans = EdenRoomService.banList();
        if (bans.length == 0) {
            refreshBannedButton(true);
            return;
        }
        Sheet.Body body = new Sheet.Body(this);
        for (String ip : bans) {
            LinearLayout row = PUi.row(this);
            row.setPadding(0, PUi.dp(this, 6), 0, PUi.dp(this, 6));
            row.addView(PUi.text(this, ip, 14, R.color.pn_text, 600), PUi.weight());
            Button ub = PUi.button(this, "Unban", PUi.Kind.TONAL, v -> {
                EdenRoomService.unban(ip);
                Toasts.makeText(this, "Unbanned " + ip, Toast.LENGTH_SHORT).show();
                dismissModDialog();
                scheduleBannedRefresh();
            });
            ub.setTextSize(12);
            ub.setMinHeight(PUi.dp(this, 32));
            ub.setMinimumHeight(PUi.dp(this, 32));
            row.addView(ub, PUi.wrap());
            body.add(row, 0);
        }
        showModDialog(new Sheet(this)
                .setTitle("Banned IPs")
                .setView(body)
                .setNeutralButton("Clear all", (x, w) -> {
                    EdenRoomService.clearBans();
                    Toasts.makeText(this, "Cleared session bans", Toast.LENGTH_SHORT).show();
                    scheduleBannedRefresh();
                })
                .setPositiveButton("Close", null)
                .create());
    }

    private void renderMembers(EdenLobbyState s) {
        boolean isHost = EdenRoomService.isHosting();
        refreshBannedButton(isHost);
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
            boolean self = !s.nick.isEmpty() && m.nick.equals(s.nick);
            TextView name = PUi.text(this, self ? m.nick + " (you)" : m.nick, 14, R.color.pn_text, 700);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, PUi.fill());
            String gameText = !m.gameName.isEmpty() ? "Playing " + m.gameDisplay() : "In lobby";
            TextView game = PUi.small(this, gameText);
            game.setSingleLine(true);
            game.setEllipsize(TextUtils.TruncateAt.END);
            PUi.add(row, game, 2);
            if (isHost && !self) {
                row.setClickable(true);
                row.setFocusable(true);
                row.setForeground(PUi.ripple(this, PUi.round(Color.TRANSPARENT, PUi.dp(this, 12), 0, 0)));
                row.setOnClickListener(v -> openMemberModSheet(m));
            }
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
