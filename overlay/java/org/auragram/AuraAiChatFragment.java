package org.auragram;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.ExifInterface;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.MainTabsActivity;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Flagship Aura AI Tab & Standalone Chat Fragment:
 * - Clean official Telegram 13.4.6 light UI (zero Quick Action Chips, zero emojis)
 * - Antigravity / OpenCode Project Workspace switcher + Unified 6-in-1 Mode Selector
 * - Auto-hides floating glass bottom bar smoothly when keyboard opens
 * - Recycling RecyclerView (60 FPS on 4 GB RAM), live streaming, code copy, tool/diff trace + 1-tap Undo,
 *   Live Preview launch card, Confirm/Cancel account-safe guardrails, Image/File Vision, Voice Input & TTS.
 */
public class AuraAiChatFragment extends BaseFragment implements MainTabsActivity.TabFragmentDelegate {

    private static final int MENU_NEW_CHAT = 2;
    private static final int MENU_MORE = 5;
    private static final int RC_VOICE = 9601;
    private static final int RC_ATTACH = 9602;
    private static final int RC_PERM_AUDIO = 9603;
    private static final Pattern CODE_BLOCK_RE = Pattern.compile("```(?:[a-zA-Z0-9_-]+)?\\n([\\s\\S]*?)```");
    private static final java.util.concurrent.ExecutorService ATTACH_EXEC = Executors.newFixedThreadPool(2, AuraUiHelper.daemonFactory("AuraAiAttach"));
    private static final java.util.concurrent.ExecutorService THUMB_EXEC = Executors.newFixedThreadPool(2, AuraUiHelper.daemonFactory("AuraChatThumb"));
    private static final java.util.concurrent.ExecutorService TTS_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraAiTts"));
    private static final LruCache<String, Bitmap> PREVIEW_THUMB_CACHE = new LruCache<>(16);
    private static final Object PAYLOAD_STATUS = new Object();
    private static final Object PAYLOAD_STREAM = new Object();

    private final boolean hasMainTabs;
    private MainTabsActivity parentTabsActivity;
    private String initialPrompt;
    private String sharedFilePath;
    private String sharedFileMime;
    private String sharedFileName;
    private String shareErrorMessage;
    private boolean autoSendInitialPrompt;
    private boolean pendingStartVoiceTalk;
    private volatile boolean voiceTalkMode = false;
    private volatile boolean requestingAudioPermission = false;
    private LinearLayout voiceTalkBanner;
    private ImageView vtMic;
    private TextView voiceTalkStatusTv;
    private TextView voiceTalkSendBtn;
    private TextView vtEndBtn;
    private boolean voiceHeardSpeech = false;
    private long voiceRecordStartMs = 0L;
    private long voiceLastSpeechMs = 0L;
    private Runnable voiceSilencePoller = null;

    private String currentWorkspace = AuraAiWorkspace.DEFAULT_WORKSPACE;
    private String sessionId;
    private final List<AuraAiAgent.UiMessage> messages = new ArrayList<>();
    private final java.util.HashMap<String, String> translatedReplies = new java.util.HashMap<>();
    private final java.util.HashSet<String> showingTranslatedIds = new java.util.HashSet<>();
    private final java.util.HashSet<String> translatingIds = new java.util.HashSet<>();
    private ChatAdapter adapter;
    private RecyclerView recyclerView;
    private LinearLayout emptyStateView;
    private android.widget.ScrollView emptyScroll;
    private FrameLayout halo;
    private TextView heroTitle;
    private TextView heroSub;
    private TextView emptyModelBadge;
    private LinearLayout controlBar;
    private TextView workspacePill;
    private TextView modePill;
    private TextView projectsBtn;
    private TextView attachChip;
    private TextView scrollBottomBtn;
    private LinearLayout inputDock;
    private LinearLayout liveBrowserBanner;
    private ImageView liveBrowserIcon;
    private TextView liveBrowserSubTv;
    private TextView liveBrowserOpenBtn;
    private ImageView liveBrowserCloseBtn;
    private AuraCloudBrowserEngine.StateListener browserStateListener;
    private LinearLayout composerPill;
    private ImageView attachBtn;
    private EditText inputBox;
    private ImageView micBtn;
    private ImageView sendBtn;
    private volatile String streamingStatus = "";
    private String lastThemeSurfaceKey = "";

    private MediaRecorder voiceRecorder = null;
    private volatile boolean voiceRecording = false;
    private File activeMicFile = null;
    private final AtomicLong micTransGen = new AtomicLong(0L);
    private volatile AtomicBoolean activeMicCancel = null;

    private String pendingImageBase64 = null;
    private String pendingImageMime = null;
    private String pendingFileText = null;
    private String pendingAttachLabel = null;

    private AtomicBoolean activeCancelToken = null;
    private String activeLiveMessageId = null;
    private boolean isRunning = false;
    private volatile boolean ttsReady = false;
    private volatile boolean ttsSpeaking = false;
    private volatile boolean aiVoicePlaying = false;
    private final AtomicLong attachGen = new AtomicLong(0L);
    private final AtomicLong voiceGen = new AtomicLong(0L);
    private volatile File activeVoiceTempFile = null;
    private volatile String speakingMessageId = null;
    private final Object audioFocusLock = new Object();
    private volatile String pendingTtsClean = null;
    private volatile long pendingTtsGen = -1L;
    private volatile String pendingTtsMsgId = null;
    private AudioManager voiceAudioManager = null;
    private Object voiceFocusRequest = null;
    private final AudioManager.OnAudioFocusChangeListener voiceFocusListener = focusChange -> {
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            AndroidUtilities.runOnUIThread(this::stopAudioPlayback);
        }
    };
    private long activeTurnId = 0L;
    private long lastStreamUiMs = 0L;
    private boolean keyboardVisible = false;
    private boolean isResumedVisible = false;
    private int lastKeypadHeight = 0;
    private int lastDockBottomInset = -1;
    private ViewTreeObserver.OnGlobalLayoutListener keyboardListener;
    private volatile TextToSpeech tts;
    private volatile MediaPlayer aiVoicePlayer;

    public AuraAiChatFragment() {
        this(null);
    }

    public AuraAiChatFragment(Bundle args) {
        super(args);
        this.hasMainTabs = args != null && args.getBoolean("hasMainTabs", false);
        this.initialPrompt = args != null ? args.getString("initialPrompt", null) : null;
        this.sharedFilePath = args != null ? args.getString("sharedFilePath", null) : null;
        this.sharedFileMime = args != null ? args.getString("sharedFileMime", null) : null;
        this.sharedFileName = args != null ? args.getString("sharedFileName", null) : null;
        this.shareErrorMessage = args != null ? args.getString("shareError", null) : null;
        this.autoSendInitialPrompt = args != null && args.getBoolean("autoSendPrompt", false);
        this.pendingStartVoiceTalk = args != null && args.getBoolean("startVoiceTalk", false);
    }

    public void setParentTabsActivity(MainTabsActivity parent) {
        this.parentTabsActivity = parent;
    }

    private Activity resolveHostActivity() {
        if (isFinished) return null;
        Activity act = getParentActivity();
        if (act == null && parentTabsActivity != null) {
            act = parentTabsActivity.getParentActivity();
        }
        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return null;
        }
        return act;
    }

    private void openSubFragment(BaseFragment fragment) {
        if (fragment == null) return;
        if (parentTabsActivity != null) {
            parentTabsActivity.presentFragment(fragment);
        } else {
            presentFragment(fragment);
        }
    }

    public static void openWithContext(BaseFragment host, String prompt) {
        openWithContext(host, prompt, false);
    }

    public static void openWithContext(BaseFragment host, String prompt, boolean autoSend) {
        if (host == null) return;
        Bundle b = new Bundle();
        b.putBoolean("hasMainTabs", false);
        b.putString("initialPrompt", prompt);
        b.putBoolean("autoSendPrompt", autoSend);
        host.presentFragment(new AuraAiChatFragment(b));
    }

    private AuraUiHelper.FrostedHeaderScrim headerScrim;

    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
    }

    @Override
    protected void onViewCreated(View view) {
        super.onViewCreated(view);
        if (view instanceof FrameLayout && actionBar != null) {
            actionBar.setBackgroundColor(Color.TRANSPARENT);
            getBaseSimpleGlass().setViews((FrameLayout) view, actionBar, getResourceProvider());
            if (hasMainTabs) {
                actionBar.setCenterTitleAndGlass(false);
            }
            if (headerScrim != null) headerScrim.detach();
            headerScrim = AuraUiHelper.attachFrostedHeaderScrim((FrameLayout) view, actionBar);
        }
    }

    private String currentThemeSurfaceKey() {
        return AuraUiHelper.pageBg() + "|" + AuraUiHelper.cardBg() + "|" + AuraUiHelper.accentBlue() + "|" + AuraUiHelper.isDarkSurface();
    }

    private void refreshThemeSurface() {
        lastThemeSurfaceKey = currentThemeSurfaceKey();
        if (headerScrim != null) headerScrim.refresh();
        int pg = AuraUiHelper.pageBg();
        int pgSolid = Color.argb(242, Color.red(pg), Color.green(pg), Color.blue(pg));
        int pgMid = Color.argb(225, Color.red(pg), Color.green(pg), Color.blue(pg));
        int pgClear = Color.argb(0, Color.red(pg), Color.green(pg), Color.blue(pg));
        if (fragmentView != null) fragmentView.setBackgroundColor(pg);
        if (actionBar != null) {
            actionBar.setTitleColor(AuraUiHelper.textPrimary());
            actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
            actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);
        }
        if (halo != null) {
            GradientDrawable haloCircle = new GradientDrawable();
            haloCircle.setShape(GradientDrawable.OVAL);
            haloCircle.setColor(Color.argb(AuraUiHelper.isDarkSurface() ? 32 : 20, 38, 132, 232));
            halo.setBackground(haloCircle);
        }
        if (heroTitle != null) heroTitle.setTextColor(AuraUiHelper.textPrimary());
        if (heroSub != null) heroSub.setTextColor(AuraUiHelper.textSecondary());
        if (emptyModelBadge != null) {
            emptyModelBadge.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
            emptyModelBadge.setTextColor(AuraUiHelper.softBlueText());
        }
        if (controlBar != null) {
            controlBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{pgSolid, pgSolid, pgClear}));
        }
        if (workspacePill != null) {
            workspacePill.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 14));
            workspacePill.setTextColor(AuraUiHelper.textPrimary());
        }
        if (modePill != null) {
            modePill.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
            modePill.setTextColor(AuraUiHelper.softBlueText());
        }
        if (projectsBtn != null) {
            projectsBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), 0, 14));
            projectsBtn.setTextColor(AuraUiHelper.accentBlue());
        }
        if (inputDock != null) {
            inputDock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{pgClear, pgMid, pgMid}));
        }
        if (attachChip != null) {
            attachChip.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
            attachChip.setTextColor(AuraUiHelper.softBlueText());
        }
        if (composerPill != null) {
            composerPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 24));
        }
        if (attachBtn != null) {
            attachBtn.setColorFilter(AuraUiHelper.textSecondary());
        }
        if (micBtn != null && !voiceRecording) {
            micBtn.setColorFilter(AuraUiHelper.textSecondary());
        }
        if (scrollBottomBtn != null) {
            scrollBottomBtn.setTextColor(AuraUiHelper.textPrimary());
            scrollBottomBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 18));
        }
        if (inputBox != null) {
            inputBox.setTextColor(AuraUiHelper.textPrimary());
            inputBox.setHintTextColor(AuraUiHelper.textSecondary());
        }
        if (liveBrowserBanner != null) {
            liveBrowserBanner.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 20));
        }
        if (liveBrowserIcon != null) {
            liveBrowserIcon.setColorFilter(AuraUiHelper.accentBlue());
        }
        if (liveBrowserSubTv != null) {
            liveBrowserSubTv.setTextColor(AuraUiHelper.textPrimary());
        }
        if (liveBrowserOpenBtn != null) {
            liveBrowserOpenBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        }
        if (liveBrowserCloseBtn != null) {
            liveBrowserCloseBtn.setColorFilter(AuraUiHelper.textSecondary());
        }
        if (voiceTalkBanner != null) {
            voiceTalkBanner.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.accentBlue(), 20));
        }
        if (vtMic != null) {
            vtMic.setColorFilter(AuraUiHelper.accentBlue());
        }
        if (voiceTalkStatusTv != null) {
            voiceTalkStatusTv.setTextColor(AuraUiHelper.textPrimary());
        }
        if (voiceTalkSendBtn != null) {
            voiceTalkSendBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
        }
        updateSendButtonState();
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    @Override
    public ArrayList<org.telegram.ui.ActionBar.ThemeDescription> getThemeDescriptions() {
        ArrayList<org.telegram.ui.ActionBar.ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new ArrayList<>();
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, Theme.key_windowBackgroundGray));
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, Theme.key_windowBackgroundWhite));
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null,
                this::refreshThemeSurface, Theme.key_featuredStickers_addButton));
        return list;
    }

    @Override
    public View createView(Context context) {
        AuraConfig.load(context);
        sessionId = AuraAiAgent.getActiveSessionId(context);

        actionBar.setAddToContainer(false);
        actionBar.setBackgroundColor(Color.TRANSPARENT);
        actionBar.setTitleColor(AuraUiHelper.textPrimary());
        actionBar.setSubtitleColor(AuraUiHelper.textSecondary());
        actionBar.setItemsColor(AuraUiHelper.textPrimary(), false);
        actionBar.setCastShadows(false);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle("Aura AI");
        actionBar.setSubtitle(AuraAiKeyRouter.getActiveSummary(context));
        if (!hasMainTabs) {
            actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        }

        org.telegram.ui.ActionBar.ActionBarMenu menu = actionBar.createMenu();
        final View newChatItem = menu.addItem(MENU_NEW_CHAT, R.drawable.msg_edit);
        if (newChatItem != null) newChatItem.setContentDescription("New chat");
        final View moreItem = menu.addItem(MENU_MORE, R.drawable.ic_ab_other);
        if (moreItem != null) moreItem.setContentDescription("More options");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_NEW_CHAT) {
                    AuraUiHelper.hapticTap(newChatItem);
                    cancelActiveTurnIfAny(context);
                    sessionId = AuraAiAgent.createNewSession(context);
                    reloadSession(context);
                    AuraUiHelper.showSuccessBulletin(AuraAiChatFragment.this, "New chat started");
                } else if (id == MENU_MORE) {
                    showHeaderOverflowMenu(context, moreItem != null ? moreItem : actionBar);
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(AuraUiHelper.pageBg());
        final int headerTopInset = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(6);

        // Main Messages Area (Full-bleed behind floating glass header, context ribbon & floating composer)
        FrameLayout listWrap = new FrameLayout(context);
        recyclerView = new RecyclerView(context);
        LinearLayoutManager lm = new LinearLayoutManager(context);
        lm.setStackFromEnd(true);
        recyclerView.setLayoutManager(lm);
        recyclerView.setItemAnimator(null);
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(AndroidUtilities.dp(10), headerTopInset + AndroidUtilities.dp(50), AndroidUtilities.dp(10), AndroidUtilities.dp(90));
        adapter = new ChatAdapter(context);
        recyclerView.setAdapter(adapter);
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (scrollBottomBtn != null) {
                    boolean canScrollDown = rv.canScrollVertically(1);
                    scrollBottomBtn.setVisibility(canScrollDown && !messages.isEmpty() ? View.VISIBLE : View.GONE);
                }
            }
        });
        listWrap.addView(recyclerView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // Clean flagship empty-state hero (ZERO quick-action chips!)
        emptyStateView = new LinearLayout(context);
        emptyStateView.setOrientation(LinearLayout.VERTICAL);
        emptyStateView.setGravity(Gravity.CENTER);
        emptyStateView.setPadding(AndroidUtilities.dp(28), AndroidUtilities.dp(16), AndroidUtilities.dp(28), AndroidUtilities.dp(64));

        halo = new FrameLayout(context);
        int haloBg = Color.argb(AuraUiHelper.isDarkSurface() ? 32 : 20, 38, 132, 232);
        GradientDrawable haloCircle = new GradientDrawable();
        haloCircle.setShape(GradientDrawable.OVAL);
        haloCircle.setColor(haloBg);
        halo.setBackground(haloCircle);

        FrameLayout emblemCard = new FrameLayout(context);
        GradientDrawable emblemBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF65CAFF, 0xFF2991F2, 0xFF1569CF}
        );
        emblemBg.setCornerRadius(AndroidUtilities.dp(18));
        emblemCard.setBackground(emblemBg);
        emblemCard.setElevation(AndroidUtilities.dp(4));

        ImageView emblemIcon = new ImageView(context);
        emblemIcon.setImageResource(R.drawable.aura_ic_ai);
        emblemIcon.setColorFilter(Color.WHITE);
        emblemCard.addView(emblemIcon, LayoutHelper.createFrame(30, 30, Gravity.CENTER));
        halo.addView(emblemCard, LayoutHelper.createFrame(60, 60, Gravity.CENTER));
        emptyStateView.addView(halo, LayoutHelper.createLinear(84, 84, Gravity.CENTER_HORIZONTAL));

        heroTitle = new TextView(context);
        heroTitle.setText("Aura AI");
        heroTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 21);
        heroTitle.setTypeface(AndroidUtilities.bold());
        heroTitle.setTextColor(AuraUiHelper.textPrimary());
        heroTitle.setGravity(Gravity.CENTER);
        heroTitle.setPadding(0, AndroidUtilities.dp(12), 0, 0);
        emptyStateView.addView(heroTitle, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        emptyModelBadge = createControlPill(context, AuraUiHelper.softBlueBg(), 0, AuraUiHelper.softBlueText());
        emptyModelBadge.setElevation(AndroidUtilities.dp(1));
        emptyModelBadge.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            openSubFragment(new AuraAiKeysActivity());
        });
        emptyStateView.addView(emptyModelBadge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));

        heroSub = new TextView(context);
        heroSub.setText("Ask anything, build Mini Apps, browse the web, or manage Telegram.\nTap a mode above or type /help to explore commands.");
        heroSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        heroSub.setTextColor(AuraUiHelper.textSecondary());
        heroSub.setLineSpacing(AndroidUtilities.dp(3), 1.08f);
        heroSub.setGravity(Gravity.CENTER);
        heroSub.setPadding(0, AndroidUtilities.dp(10), 0, 0);
        emptyStateView.addView(heroSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        emptyScroll = new android.widget.ScrollView(context);
        emptyScroll.setFillViewport(true);
        emptyScroll.setVerticalScrollBarEnabled(false);
        emptyScroll.addView(emptyStateView, new android.widget.ScrollView.LayoutParams(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        listWrap.addView(emptyScroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        root.addView(listWrap, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // Seamless Floating Top Context Ribbon (Workspace + Unified 6-in-1 Mode + Optional Preview)
        controlBar = new LinearLayout(context);
        controlBar.setOrientation(LinearLayout.HORIZONTAL);
        controlBar.setGravity(Gravity.CENTER_VERTICAL);
        int pg = AuraUiHelper.pageBg();
        int pgSolid = Color.argb(242, Color.red(pg), Color.green(pg), Color.blue(pg));
        int pgClear = Color.argb(0, Color.red(pg), Color.green(pg), Color.blue(pg));
        controlBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{pgSolid, pgSolid, pgClear}));
        controlBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(4), AndroidUtilities.dp(12), AndroidUtilities.dp(10));

        workspacePill = createControlPill(context, AuraUiHelper.cardBg(), 0, AuraUiHelper.textPrimary());
        workspacePill.setElevation(AndroidUtilities.dp(2));
        workspacePill.setMaxWidth(AndroidUtilities.dp(120));
        workspacePill.setEllipsize(TextUtils.TruncateAt.END);
        workspacePill.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            showWorkspacePicker(context);
        });
        controlBar.addView(workspacePill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        modePill = createControlPill(context, AuraUiHelper.softBlueBg(), 0, AuraUiHelper.softBlueText());
        modePill.setElevation(AndroidUtilities.dp(1));
        modePill.setMaxWidth(AndroidUtilities.dp(116));
        modePill.setEllipsize(TextUtils.TruncateAt.END);
        modePill.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            showModePicker(context);
        });
        controlBar.addView(modePill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        View spacer = new View(context);
        controlBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        projectsBtn = createControlPill(context, AuraUiHelper.cardBg(), 0, AuraUiHelper.accentBlue());
        projectsBtn.setElevation(AndroidUtilities.dp(2));
        projectsBtn.setText("Preview");
        projectsBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            showProjectsPicker(context);
        });
        controlBar.addView(projectsBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        FrameLayout.LayoutParams cbLp = LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP);
        cbLp.topMargin = headerTopInset;
        root.addView(controlBar, cbLp);

        // Floating Translucent Bottom Input Dock (gentle fade scrim; never a heavy opaque wall!)
        inputDock = new LinearLayout(context);
        inputDock.setOrientation(LinearLayout.VERTICAL);
        int pgMid = Color.argb(225, Color.red(pg), Color.green(pg), Color.blue(pg));
        inputDock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{pgClear, pgMid, pgMid}));
        inputDock.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int dockH = b - t;
            if (dockH > 0 && dockH != (ob - ot)) {
                v.post(() -> syncDockOffsets(dockH));
            }
        });

        // Floating Voice Talk banner (visible only in hands-free Voice Talk Mode)
        voiceTalkBanner = new LinearLayout(context);
        voiceTalkBanner.setOrientation(LinearLayout.HORIZONTAL);
        voiceTalkBanner.setGravity(Gravity.CENTER_VERTICAL);
        voiceTalkBanner.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
        voiceTalkBanner.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.accentBlue(), 20));
        voiceTalkBanner.setElevation(AndroidUtilities.dp(5));
        voiceTalkBanner.setVisibility(View.GONE);

        vtMic = new ImageView(context);
        vtMic.setImageResource(R.drawable.aura_ic_mic);
        vtMic.setColorFilter(AuraUiHelper.accentBlue());
        voiceTalkBanner.addView(vtMic, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        voiceTalkStatusTv = new TextView(context);
        voiceTalkStatusTv.setText("Voice Talk · Ready");
        voiceTalkStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        voiceTalkStatusTv.setTypeface(AndroidUtilities.bold());
        voiceTalkStatusTv.setTextColor(AuraUiHelper.textPrimary());
        voiceTalkStatusTv.setSingleLine(true);
        voiceTalkStatusTv.setEllipsize(TextUtils.TruncateAt.END);
        voiceTalkBanner.addView(voiceTalkStatusTv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        voiceTalkSendBtn = new TextView(context);
        voiceTalkSendBtn.setText("Send");
        voiceTalkSendBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        voiceTalkSendBtn.setTypeface(AndroidUtilities.bold());
        voiceTalkSendBtn.setTextColor(Color.WHITE);
        voiceTalkSendBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        voiceTalkSendBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
        voiceTalkSendBtn.setOnClickListener(v -> {
            if (voiceRecording) {
                stopAndTranscribeMic(context);
            } else if (voiceTalkMode) {
                if (isRunning) cancelActiveTurnIfAny(context);
                stopAudioPlayback();
                toggleWhisperMicRecording(context);
            }
        });
        voiceTalkBanner.addView(voiceTalkSendBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        vtEndBtn = new TextView(context);
        vtEndBtn.setText("End");
        vtEndBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        vtEndBtn.setTypeface(AndroidUtilities.bold());
        vtEndBtn.setTextColor(Color.WHITE);
        vtEndBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        vtEndBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFFDC2626, 0, 12));
        vtEndBtn.setOnClickListener(v -> {
            stopVoiceTalkMode();
            AuraUiHelper.showInfoBulletin(this, "Voice Talk ended");
        });
        voiceTalkBanner.addView(vtEndBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        inputDock.addView(voiceTalkBanner, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 12, 0, 12, 6));

        // Attachment capsule (hidden unless photo/file attached)
        attachChip = new TextView(context);
        attachChip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        attachChip.setTypeface(AndroidUtilities.bold());
        attachChip.setTextColor(AuraUiHelper.softBlueText());
        attachChip.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
        attachChip.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
        attachChip.setVisibility(View.GONE);
        attachChip.setOnClickListener(v -> clearAttachment());
        inputDock.addView(attachChip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 14, 0, 14, 6));

        composerPill = new LinearLayout(context);
        composerPill.setOrientation(LinearLayout.HORIZONTAL);
        composerPill.setGravity(Gravity.BOTTOM);
        composerPill.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(5), AndroidUtilities.dp(6), AndroidUtilities.dp(5));
        composerPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 24));
        composerPill.setElevation(AndroidUtilities.dp(5));

        // Smart '+' Context Picker (Attach Photo/File, Last Mini App URL, Mini App Hub, Workspace File, Providers)
        attachBtn = new ImageView(context);
        attachBtn.setImageResource(R.drawable.msg_add);
        attachBtn.setContentDescription("Attach or tools");
        attachBtn.setColorFilter(AuraUiHelper.textSecondary());
        attachBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 18));
        attachBtn.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7));
        attachBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            showSmartContextMenu(context, v);
        });
        composerPill.addView(attachBtn, LayoutHelper.createLinear(36, 36, Gravity.BOTTOM));

        // Borderless clean text input inside floating composer pill
        inputBox = new EditText(context);
        inputBox.setHint("Ask Aura AI...");
        inputBox.setHintTextColor(AuraUiHelper.textSecondary());
        inputBox.setTextColor(AuraUiHelper.textPrimary());
        inputBox.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        inputBox.setMaxLines(4);
        inputBox.setVerticalFadingEdgeEnabled(true);
        inputBox.setFadingEdgeLength(AndroidUtilities.dp(10));
        inputBox.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        inputBox.setBackground(null);
        inputBox.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(9), AndroidUtilities.dp(6), AndroidUtilities.dp(9));
        inputBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updateSendButtonState(); }
        });
        composerPill.addView(inputBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Voice Mic button (tap = system voice w/ Whisper fallback, long-press = direct Free Whisper recorder)
        micBtn = new ImageView(context);
        micBtn.setImageResource(R.drawable.aura_ic_mic);
        micBtn.setContentDescription("Voice input");
        micBtn.setColorFilter(AuraUiHelper.textSecondary());
        micBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 18));
        micBtn.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7));
        micBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            if (voiceRecording) {
                stopAndTranscribeMic(context);
            } else {
                startVoiceInput(context);
            }
        });
        micBtn.setOnLongClickListener(v -> {
            AuraUiHelper.hapticLongPress(v);
            toggleWhisperMicRecording(context);
            return true;
        });
        composerPill.addView(micBtn, LayoutHelper.createLinear(36, 36, Gravity.BOTTOM, 2, 0, 2, 0));

        // Send / Stop circular button
        sendBtn = new ImageView(context);
        sendBtn.setImageResource(R.drawable.aura_ic_send);
        sendBtn.setContentDescription("Send message");
        sendBtn.setColorFilter(0xFFFFFFFF);
        sendBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));
        sendBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            onSendOrStopClicked(context);
        });
        composerPill.addView(sendBtn, LayoutHelper.createLinear(36, 36, Gravity.BOTTOM, 2, 0, 2, 0));

        inputDock.addView(composerPill, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 10, 4, 10, 8));
        root.addView(inputDock, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));

        scrollBottomBtn = new TextView(context);
        scrollBottomBtn.setText("\u2193");
        scrollBottomBtn.setContentDescription("Scroll to bottom");
        scrollBottomBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        scrollBottomBtn.setTypeface(AndroidUtilities.bold());
        scrollBottomBtn.setTextColor(AuraUiHelper.textPrimary());
        scrollBottomBtn.setGravity(Gravity.CENTER);
        GradientDrawable sbBg = new GradientDrawable();
        sbBg.setShape(GradientDrawable.OVAL);
        sbBg.setColor(AuraUiHelper.cardBg());
        sbBg.setStroke(AndroidUtilities.dp(1), AuraUiHelper.cardBorder());
        scrollBottomBtn.setBackground(sbBg);
        scrollBottomBtn.setElevation(AndroidUtilities.dp(4));
        scrollBottomBtn.setVisibility(View.GONE);
        scrollBottomBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            if (!messages.isEmpty()) {
                recyclerView.smoothScrollToPosition(messages.size() - 1);
            }
        });
        root.addView(scrollBottomBtn, LayoutHelper.createFrame(38, 38, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, 14, 150));

        // Live Cloud Browser floating banner (visible right inside Chat whenever Cloud Browser is active, even mid-turn!)
        liveBrowserBanner = new LinearLayout(context);
        liveBrowserBanner.setOrientation(LinearLayout.HORIZONTAL);
        liveBrowserBanner.setGravity(Gravity.CENTER_VERTICAL);
        liveBrowserBanner.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));
        liveBrowserBanner.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 20));
        liveBrowserBanner.setElevation(AndroidUtilities.dp(4));
        liveBrowserBanner.setVisibility(View.GONE);

        liveBrowserIcon = new ImageView(context);
        liveBrowserIcon.setImageResource(R.drawable.aura_ic_globe);
        liveBrowserIcon.setColorFilter(AuraUiHelper.accentBlue());
        liveBrowserBanner.addView(liveBrowserIcon, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        liveBrowserSubTv = new TextView(context);
        liveBrowserSubTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        liveBrowserSubTv.setTypeface(AndroidUtilities.bold());
        liveBrowserSubTv.setTextColor(AuraUiHelper.textPrimary());
        liveBrowserSubTv.setSingleLine(true);
        liveBrowserSubTv.setEllipsize(TextUtils.TruncateAt.END);
        liveBrowserBanner.addView(liveBrowserSubTv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        liveBrowserOpenBtn = new TextView(context);
        liveBrowserOpenBtn.setText("Open");
        liveBrowserOpenBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        liveBrowserOpenBtn.setTypeface(AndroidUtilities.bold());
        liveBrowserOpenBtn.setTextColor(Color.WHITE);
        liveBrowserOpenBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), AndroidUtilities.dp(6));
        liveBrowserOpenBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        liveBrowserOpenBtn.setOnClickListener(v -> openCloudBrowser(context));
        liveBrowserBanner.addView(liveBrowserOpenBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        liveBrowserCloseBtn = new ImageView(context);
        liveBrowserCloseBtn.setImageResource(R.drawable.msg_close);
        liveBrowserCloseBtn.setColorFilter(AuraUiHelper.textSecondary());
        liveBrowserCloseBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 14));
        liveBrowserCloseBtn.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4));
        liveBrowserCloseBtn.setContentDescription("Close browser");
        liveBrowserCloseBtn.setOnClickListener(v -> AuraCloudBrowserEngine.destroySession(context));
        liveBrowserBanner.addView(liveBrowserCloseBtn, LayoutHelper.createLinear(28, 28, Gravity.CENTER_VERTICAL, 6, 0, 0, 0));

        liveBrowserBanner.setOnClickListener(v -> openCloudBrowser(context));
        FrameLayout.LayoutParams lbLp = LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP, 12, 0, 12, 0);
        lbLp.topMargin = headerTopInset + AndroidUtilities.dp(46);
        root.addView(liveBrowserBanner, lbLp);

        browserStateListener = st -> {
            if (liveBrowserBanner == null || liveBrowserSubTv == null) return;
            if (st != null && st.active) {
                liveBrowserBanner.setVisibility(View.VISIBLE);
                String txt = st.waitingForHuman ? "Browser · Action needed"
                        : (st.userTookOver ? "Browser · You're in control"
                        : (!TextUtils.isEmpty(st.statusText) ? st.statusText : "Browser · Active"));
                liveBrowserSubTv.setText(txt);
                if (liveBrowserCloseBtn != null) {
                    liveBrowserCloseBtn.setVisibility((st.aiDriving || st.waitingForHuman) ? View.GONE : View.VISIBLE);
                }
            } else {
                liveBrowserBanner.setVisibility(View.GONE);
            }
            if (inputDock != null) {
                int dockH = inputDock.getHeight() > 0 ? inputDock.getHeight() : AndroidUtilities.dp(74);
                syncDockOffsets(dockH);
            }
        };
        AuraCloudBrowserEngine.addListener(browserStateListener);
        browserStateListener.onBrowserStateChanged(AuraCloudBrowserEngine.getState());

        applyBottomDockPadding(false, AndroidUtilities.navigationBarHeight);
        refreshTopBarState(context);
        reloadSession(context);
        updateSendButtonState();

        // Smooth keyboard detection -> lifts input bar cleanly above soft keyboard & hides bottom glass tabs while typing!
        keyboardListener = () -> {
            if (isFinished || !isResumedVisible || !root.isShown()
                    || (hasMainTabs && parentTabsActivity != null && parentTabsActivity.getCurrentVisibleFragment() != this)) {
                return;
            }
            Rect r = new Rect();
            root.getWindowVisibleDisplayFrame(r);
            int screenH = root.getRootView().getHeight();
            int keypadH = Math.max(0, screenH - r.bottom);
            boolean open = keypadH > AndroidUtilities.dp(140);
            int dockInset = AuraUiHelper.computeDockBottomInsetPx(root, open, AndroidUtilities.navigationBarHeight);
            if (open != keyboardVisible || dockInset != lastDockBottomInset || (open && keypadH != lastKeypadHeight)) {
                boolean openChanged = (open != keyboardVisible);
                keyboardVisible = open;
                lastKeypadHeight = open ? keypadH : 0;
                lastDockBottomInset = dockInset;
                applyBottomDockPadding(open, dockInset);
                if (openChanged && hasMainTabs && parentTabsActivity != null) {
                    parentTabsActivity.setTabsVisibleByTab(!open);
                }
                if (open) scrollToBottom();
            }
        };
        root.getViewTreeObserver().addOnGlobalLayoutListener(keyboardListener);

        fragmentView = root;
        org.telegram.ui.Components.Bulletin.addDelegate(this, new org.telegram.ui.Components.Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                if (inputDock != null && inputDock.getHeight() > 0) {
                    return inputDock.getHeight() + AndroidUtilities.dp(4);
                }
                return AndroidUtilities.navigationBarHeight
                        + (hasMainTabs ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS + 74) : AndroidUtilities.dp(74));
            }
        });
        if (!TextUtils.isEmpty(shareErrorMessage)) {
            final String err = shareErrorMessage;
            shareErrorMessage = null;
            AndroidUtilities.runOnUIThread(() -> {
                if (resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, err);
            }, 260);
        }
        if (!TextUtils.isEmpty(sharedFilePath)) {
            final File sf = new File(sharedFilePath);
            final String sm = sharedFileMime;
            final String sn = sharedFileName;
            sharedFilePath = null;
            sharedFileMime = null;
            sharedFileName = null;
            AndroidUtilities.runOnUIThread(() -> attachLocalFileAsync(context, sf, sm, sn), 180);
        }
        if (!TextUtils.isEmpty(initialPrompt)) {
            final String p = initialPrompt;
            final boolean autoSend = autoSendInitialPrompt;
            initialPrompt = null;
            autoSendInitialPrompt = false;
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinished || resolveHostActivity() == null) return;
                if (autoSend && !isRunning) {
                    sendUserPrompt(context, p, null, null);
                } else if (inputBox != null) {
                    inputBox.setText(p);
                    inputBox.setSelection(p.length());
                }
            }, 260);
        }
        if (pendingStartVoiceTalk) {
            pendingStartVoiceTalk = false;
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinished || resolveHostActivity() == null) return;
                startVoiceTalkMode(context);
            }, 300);
        }
        return fragmentView;
    }

    private TextView createControlPill(Context ctx, int bgColor, int textColor) {
        return createControlPill(ctx, bgColor, 0, textColor);
    }

    private TextView createControlPill(Context ctx, int bgColor, int strokeColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(textColor);
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(bgColor, strokeColor, 14f));
        tv.setPadding(AndroidUtilities.dp(11), AndroidUtilities.dp(5), AndroidUtilities.dp(11), AndroidUtilities.dp(5));
        tv.setSingleLine(true);
        return tv;
    }

    private void openCloudBrowser(Context ctx) {
        if (org.telegram.ui.LaunchActivity.instance != null && !org.telegram.ui.LaunchActivity.instance.isFinishing()) {
            AuraCloudBrowserEngine.openOrReuseBrowserOnMain(ctx, org.telegram.ui.LaunchActivity.instance, "", true);
        } else {
            openSubFragment(new AuraCloudBrowserActivity());
        }
    }

    private void showHeaderOverflowMenu(Context ctx, View anchor) {
        int mcpOn = AuraMcpClient.countEnabledServers(ctx);
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_folders, "Sessions & Branches", () -> showSessionsDialog(ctx));
        o.add(R.drawable.msg_search, "Search Messages", () -> showSearchMessagesSheet(ctx, ""));
        o.add(R.drawable.aura_ic_mic, "Voice Talk Mode (Hands-Free)", () -> startVoiceTalkMode(ctx));
        o.add(R.drawable.aura_ic_sparkle, "AI Workflows (1-Tap Recipes)", () ->
                AuraWorkflowManager.showWorkflowsSheet(this, ctx, (wf, resolved) -> sendUserPrompt(ctx, resolved, null, null)));
        o.add(R.drawable.aura_ic_mcp, mcpOn > 0 ? ("MCP Connectors (" + mcpOn + " active)") : "MCP Connectors", () -> openSubFragment(new AuraAiStoreActivity(AuraAiStoreActivity.TAB_CONNECTORS)));
        o.add(R.drawable.aura_ic_store, "Aura Store · Plugins & Skills", () -> openSubFragment(new AuraAiStoreActivity(AuraAiStoreActivity.TAB_DISCOVER)));
        o.add(R.drawable.aura_ic_globe, "Cloud Browser", () -> openCloudBrowser(ctx));
        o.add(R.drawable.aura_ic_terminal, "Live Terminal (Local + Cloud)", () -> openSubFragment(new AuraTerminalActivity()));
        o.add(R.drawable.aura_ic_cloud, "VPS & Cloud Nodes", () -> openSubFragment(new AuraVpsManagerActivity()));
        o.add(R.drawable.aura_ic_shield, "Android Phone Control", () -> openSubFragment(new AuraPhoneControlActivity()));
        o.add(R.drawable.aura_ic_preview, "Live Preview Projects", () -> showProjectsPicker(ctx));
        o.add(R.drawable.msg_folders, "Browse Workspace Files", () -> openSubFragment(new AuraWorkspaceBrowserActivity()));
        o.add(R.drawable.msg_settings, "AI Settings", () -> openSubFragment(new AuraAiSettingsActivity()));
        o.setGravity(Gravity.RIGHT).show();
    }

    private void applyBottomDockPadding(boolean kbOpen, int dockBottomInset) {
        if (inputDock == null) return;
        int extraBottom;
        if (kbOpen) {
            extraBottom = Math.max(0, dockBottomInset);
        } else if (hasMainTabs) {
            extraBottom = Math.max(0, dockBottomInset) + AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT + DialogsActivity.MAIN_TABS_MARGIN + 12);
        } else {
            extraBottom = Math.max(0, dockBottomInset);
        }
        inputDock.setPadding(0, AndroidUtilities.dp(12), 0, extraBottom);
        final int fallbackDockH = extraBottom + AndroidUtilities.dp(74);
        int measuredDockH = inputDock.getHeight() > 0 ? inputDock.getHeight() : fallbackDockH;
        syncDockOffsets(measuredDockH);
        inputDock.post(() -> {
            if (inputDock != null) {
                syncDockOffsets(inputDock.getHeight() > 0 ? inputDock.getHeight() : fallbackDockH);
            }
        });
    }

    private void syncDockOffsets(int dockH) {
        boolean bannerOn = liveBrowserBanner != null && liveBrowserBanner.getVisibility() == View.VISIBLE;
        int headerTopInset = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(6);
        if (recyclerView != null) {
            int wantTop = headerTopInset + (bannerOn ? AndroidUtilities.dp(116) : AndroidUtilities.dp(50));
            int wantPad = dockH + AndroidUtilities.dp(10);
            if (recyclerView.getPaddingBottom() != wantPad || recyclerView.getPaddingTop() != wantTop) {
                recyclerView.setPadding(
                        AndroidUtilities.dp(10),
                        wantTop,
                        AndroidUtilities.dp(10),
                        wantPad);
            }
        }
        if (scrollBottomBtn != null && scrollBottomBtn.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) scrollBottomBtn.getLayoutParams();
            int wantMargin = dockH + AndroidUtilities.dp(8);
            if (lp.bottomMargin != wantMargin) {
                lp.bottomMargin = wantMargin;
                scrollBottomBtn.setLayoutParams(lp);
            }
        }
        if (emptyStateView != null) {
            int wantEmptyTop = headerTopInset + (bannerOn ? AndroidUtilities.dp(116) : AndroidUtilities.dp(58));
            int wantEmptyPad = dockH + AndroidUtilities.dp(16);
            if (emptyStateView.getPaddingTop() != wantEmptyTop || emptyStateView.getPaddingBottom() != wantEmptyPad) {
                emptyStateView.setPadding(
                        AndroidUtilities.dp(28),
                        wantEmptyTop,
                        AndroidUtilities.dp(28),
                        wantEmptyPad);
            }
        }
    }

    private void setEmptyStateVisible(boolean visible) {
        int vis = visible ? View.VISIBLE : View.GONE;
        if (emptyScroll != null) emptyScroll.setVisibility(vis);
        if (emptyStateView != null) emptyStateView.setVisibility(vis);
    }

    private void refreshTopBarState(Context ctx) {
        if (ctx == null) return;
        String summary = AuraAiKeyRouter.getActiveSummary(ctx);
        String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
        String wsLabel = AuraAiWorkspace.DEFAULT_WORKSPACE.equals(ws) ? "General" : ws;
        String mode = AuraAiAgent.MODE_NAMES[AuraAiAgent.getMode(ctx)];
        if (actionBar != null) {
            actionBar.setSubtitle(messages.isEmpty() ? (wsLabel + " \u00B7 " + mode) : summary);
        }
        if (emptyModelBadge != null) {
            emptyModelBadge.setText(summary + " \u203A");
        }
        if (workspacePill != null) {
            workspacePill.setText(wsLabel + " \u25BE");
        }
        if (modePill != null) {
            modePill.setText(mode + " \u25BE");
        }
        if (projectsBtn != null) {
            projectsBtn.setVisibility(AuraAiWorkspace.listProjects(ctx).isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void reloadSession(Context ctx) {
        currentWorkspace = AuraAiWorkspace.getActiveWorkspace(ctx);
        if (TextUtils.isEmpty(sessionId)) {
            sessionId = AuraAiAgent.getActiveSessionId(ctx);
        }
        messages.clear();
        translatedReplies.clear();
        showingTranslatedIds.clear();
        translatingIds.clear();
        messages.addAll(AuraAiAgent.loadMessages(ctx, currentWorkspace, sessionId));
        if (adapter != null) adapter.notifyDataSetChanged();
        setEmptyStateVisible(messages.isEmpty());
        refreshTopBarState(ctx);
        scrollToBottom();
    }

    private void scrollToBottom() {
        if (recyclerView != null && !messages.isEmpty()) {
            recyclerView.post(() -> recyclerView.scrollToPosition(messages.size() - 1));
        }
    }

    private void updateSendButtonState() {
        if (sendBtn == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (isRunning) {
            bg.setColor(0xFFDC2626);
            sendBtn.clearColorFilter();
            sendBtn.setImageDrawable(createStopSquareDrawable());
        } else {
            boolean hasText = (inputBox != null && !TextUtils.isEmpty(inputBox.getText().toString().trim())) || pendingImageBase64 != null || pendingFileText != null;
            int offCol = AuraUiHelper.isDarkSurface() ? 0xFF334155 : 0xFFCBD5E1;
            bg.setColor(hasText ? AuraUiHelper.accentBlue() : offCol);
            sendBtn.setImageResource(R.drawable.aura_ic_send);
            sendBtn.setColorFilter(0xFFFFFFFF);
        }
        sendBtn.setBackground(bg);
    }

    private static android.graphics.drawable.Drawable createStopSquareDrawable() {
        return new android.graphics.drawable.Drawable() {
            private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private final android.graphics.RectF r = new android.graphics.RectF();
            @Override
            public void draw(@NonNull android.graphics.Canvas canvas) {
                p.setColor(Color.WHITE);
                android.graphics.Rect b = getBounds();
                float sz = Math.min(b.width(), b.height()) * 0.62f;
                float cx = b.exactCenterX();
                float cy = b.exactCenterY();
                r.set(cx - sz / 2f, cy - sz / 2f, cx + sz / 2f, cy + sz / 2f);
                float rad = AndroidUtilities.dp(3);
                canvas.drawRoundRect(r, rad, rad, p);
            }
            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {}
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
    }

    private int findMessageIndexById(String id) {
        if (TextUtils.isEmpty(id)) return -1;
        for (int i = messages.size() - 1; i >= 0; i--) {
            AuraAiAgent.UiMessage m = messages.get(i);
            if (m != null && id.equals(m.id)) return i;
        }
        return -1;
    }

    private void cancelActiveTurnIfAny(Context ctx) {
        activeTurnId++;
        if (activeCancelToken != null) {
            activeCancelToken.set(true);
            activeCancelToken = null;
        }
        activeLiveMessageId = null;
        isRunning = false;
        streamingStatus = "";
        updateSendButtonState();
    }

    private void onSendOrStopClicked(Context ctx) {
        if (isRunning) {
            cancelActiveTurnIfAny(ctx);
            if (!messages.isEmpty()) {
                AuraAiAgent.UiMessage last = messages.get(messages.size() - 1);
                if ("assistant".equals(last.role)) {
                    if (TextUtils.isEmpty(last.text) || "...".equals(last.text.trim())) {
                        last.text = "Stopped.";
                    }
                    last.meta = "Stopped";
                    AuraAiAgent.saveMessages(ctx, currentWorkspace, sessionId, messages);
                    if (adapter != null) adapter.notifyDataSetChanged();
                }
            }
            if (voiceTalkMode) {
                updateVoiceTalkStatus("Stopped · Tap Speak to continue", false);
            }
            return;
        }
        String text = inputBox != null ? inputBox.getText().toString().trim() : "";
        if (!TextUtils.isEmpty(pendingFileText)) {
            text = (text.isEmpty() ? "Analyze this attached file:" : text) + "\n\n[Attached File: " + pendingAttachLabel + "]\n" + pendingFileText;
        }
        if (text.isEmpty() && pendingImageBase64 == null) return;
        if (text.isEmpty()) text = "Analyze this attached image.";

        String imgB64 = pendingImageBase64;
        String imgMime = pendingImageMime;
        if (inputBox != null) inputBox.setText("");
        clearAttachment();

        sendUserPrompt(ctx, text, imgB64, imgMime);
    }

    private void sendUserPrompt(Context ctx, String text, String imgB64, String imgMime) {
        if (ctx == null || isFinished || resolveHostActivity() == null) return;
        String trimmedCheck = text != null ? text.trim() : "";
        if (trimmedCheck.equalsIgnoreCase("/search") || trimmedCheck.toLowerCase(java.util.Locale.US).startsWith("/search ")) {
            String q = trimmedCheck.length() > 7 ? trimmedCheck.substring(7).trim() : "";
            showSearchMessagesSheet(ctx, q);
            return;
        }
        if (isRunning) {
            int oldLiveIdx = findMessageIndexById(activeLiveMessageId);
            if (oldLiveIdx >= 0 && oldLiveIdx < messages.size()) {
                AuraAiAgent.UiMessage oldLive = messages.get(oldLiveIdx);
                if ("assistant".equals(oldLive.role) && (TextUtils.isEmpty(oldLive.text) || "...".equals(oldLive.text.trim()))) {
                    messages.remove(oldLiveIdx);
                }
            }
            cancelActiveTurnIfAny(ctx);
        }
        AuraAiAgent.UiMessage userMsg = new AuraAiAgent.UiMessage();
        userMsg.role = "user";
        userMsg.text = text;
        userMsg.hasImage = !TextUtils.isEmpty(imgB64);
        final String turnWorkspace = AuraAiWorkspace.getActiveWorkspace(ctx);
        if (userMsg.hasImage) {
            try {
                byte[] imgBytes = Base64.decode(imgB64, Base64.DEFAULT);
                if (imgBytes != null && imgBytes.length > 0 && imgBytes.length <= 6 * 1024 * 1024) {
                    String ext = (imgMime != null && imgMime.toLowerCase(Locale.US).contains("png")) ? ".png" : ".jpg";
                    String rel = ".attachments/img_" + System.currentTimeMillis() + ext;
                    File outF = AuraAiWorkspace.resolveSafe(ctx, rel);
                    if (outF != null) {
                        File parent = outF.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(outF)) {
                            fos.write(imgBytes);
                        }
                        userMsg.previewRelPath = rel;
                    }
                }
            } catch (Throwable ignore) {
            }
        }
        messages.add(userMsg);
        AuraAiAgent.saveMessages(ctx, turnWorkspace, sessionId, messages);

        // Placeholder assistant bubble for live streaming
        AuraAiAgent.UiMessage streaming = new AuraAiAgent.UiMessage();
        streaming.role = "assistant";
        streaming.text = "...";
        messages.add(streaming);
        final String liveMsgId = streaming.id;
        activeLiveMessageId = liveMsgId;

        setEmptyStateVisible(false);
        adapter.notifyDataSetChanged();
        scrollToBottom();

        isRunning = true;
        streamingStatus = "Thinking (" + AuraAiAgent.MODE_NAMES[AuraAiAgent.getMode(ctx)] + ")...";
        updateSendButtonState();

        final String turnSessionId = sessionId;
        final String trimmedCmd = text != null ? text.trim() : "";
        final boolean isClearCmd = trimmedCmd.equalsIgnoreCase("/clear") || trimmedCmd.equalsIgnoreCase("/reset");
        final long thisTurnId = ++activeTurnId;
        lastStreamUiMs = 0L;
        activeCancelToken = AuraAiAgent.runTurnAsync(ctx, UserConfig.selectedAccount, turnSessionId, text, imgB64, imgMime, new AuraAiAgent.RunCallback() {
            @Override
            public void onStatus(String status) {
                if (thisTurnId != activeTurnId || resolveHostActivity() == null || !turnSessionId.equals(sessionId)) return;
                streamingStatus = !TextUtils.isEmpty(status) ? status : "Thinking...";
                int liveIdx = findMessageIndexById(liveMsgId);
                if (adapter != null && liveIdx >= 0 && liveIdx < messages.size()) {
                    adapter.notifyItemChanged(liveIdx, PAYLOAD_STATUS);
                }
            }

            @Override
            public void onStreamText(String partialText) {
                if (!isRunning || thisTurnId != activeTurnId || resolveHostActivity() == null || !turnSessionId.equals(sessionId)) return;
                int liveIdx = findMessageIndexById(liveMsgId);
                if (liveIdx >= 0 && liveIdx < messages.size()) {
                    messages.get(liveIdx).text = partialText;
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastStreamUiMs >= 140L) {
                        lastStreamUiMs = now;
                        if (adapter != null) adapter.notifyItemChanged(liveIdx, PAYLOAD_STREAM);
                        if (recyclerView != null && !recyclerView.canScrollVertically(1)) {
                            scrollToBottom();
                        }
                    }
                }
            }

            @Override
            public void onFinished(AuraAiAgent.UiMessage reply) {
                if (thisTurnId != activeTurnId || !turnSessionId.equals(sessionId)) {
                    return;
                }
                activeTurnId++;
                isRunning = false;
                activeCancelToken = null;
                activeLiveMessageId = null;
                // Sync with disk in case Auto-Compress, /compact, /fork, or /clear rewrote session history during this run!
                List<AuraAiAgent.UiMessage> onDisk = AuraAiAgent.loadMessages(ctx, turnWorkspace, turnSessionId);
                boolean diskHasCheckpoint = !onDisk.isEmpty() && onDisk.get(0).text != null
                        && onDisk.get(0).text.startsWith("[Compressed Context Checkpoint");
                boolean memHasCheckpoint = !messages.isEmpty() && messages.get(0).text != null
                        && messages.get(0).text.startsWith("[Compressed Context Checkpoint");
                boolean checkpointChanged = diskHasCheckpoint
                        && (!memHasCheckpoint || !onDisk.get(0).text.equals(messages.get(0).text));
                boolean wasCompressed = diskHasCheckpoint
                        && (onDisk.size() < Math.max(0, messages.size() - 1) || checkpointChanged);
                boolean wasCleared = isClearCmd || (onDisk.isEmpty() && messages.size() > 2);
                int liveIdx = findMessageIndexById(liveMsgId);
                if (wasCleared) {
                    messages.clear();
                    messages.add(reply);
                    liveIdx = 0;
                } else if (wasCompressed) {
                    messages.clear();
                    messages.addAll(onDisk);
                    messages.add(reply);
                    liveIdx = messages.size() - 1;
                } else if (liveIdx >= 0 && liveIdx < messages.size()) {
                    messages.set(liveIdx, reply);
                } else {
                    messages.add(reply);
                    liveIdx = messages.size() - 1;
                }
                String saveTargetSid = turnSessionId;
                String postSid = AuraAiAgent.getActiveSessionId(ctx);
                boolean forked = false;
                if (!TextUtils.isEmpty(postSid) && !postSid.equals(sessionId)
                        && (trimmedCmd.equalsIgnoreCase("/fork") || trimmedCmd.equalsIgnoreCase("/new"))) {
                    if ((trimmedCmd.equalsIgnoreCase("/new") || trimmedCmd.equalsIgnoreCase("/fork")) && !onDisk.isEmpty()) {
                        AuraAiAgent.UiMessage lastOld = onDisk.get(onDisk.size() - 1);
                        String lastTrim = lastOld != null && lastOld.text != null ? lastOld.text.trim() : "";
                        if (lastOld != null && "user".equals(lastOld.role)
                                && ("/new".equalsIgnoreCase(lastTrim) || "/fork".equalsIgnoreCase(lastTrim))) {
                            onDisk.remove(onDisk.size() - 1);
                            AuraAiAgent.saveMessages(ctx, turnWorkspace, turnSessionId, onDisk);
                        }
                    }
                    forked = true;
                    sessionId = postSid;
                    saveTargetSid = postSid;
                    messages.clear();
                    messages.addAll(AuraAiAgent.loadMessages(ctx, turnWorkspace, postSid));
                    messages.add(reply);
                }
                AuraAiAgent.saveMessages(ctx, turnWorkspace, saveTargetSid, messages);
                String activeWsNow = AuraAiWorkspace.getActiveWorkspace(ctx);
                boolean workspaceChanged = !TextUtils.isEmpty(activeWsNow) && !activeWsNow.equals(turnWorkspace);
                if (workspaceChanged) {
                    currentWorkspace = activeWsNow;
                    String nextSid = AuraAiAgent.getActiveSessionId(ctx);
                    sessionId = nextSid;
                    messages.clear();
                    messages.addAll(AuraAiAgent.loadMessages(ctx, activeWsNow, nextSid));
                }
                if (resolveHostActivity() == null) {
                    return;
                }
                streamingStatus = "";
                if (workspaceChanged) {
                    AuraUiHelper.showInfoBulletin(AuraAiChatFragment.this, "Switched workspace to " + activeWsNow + " (reply saved in " + turnWorkspace + ")");
                }
                setEmptyStateVisible(messages.isEmpty());
                if (adapter != null) {
                    if (!wasCleared && !wasCompressed && !forked && !workspaceChanged && liveIdx >= 0 && liveIdx < messages.size()) {
                        adapter.notifyItemChanged(liveIdx);
                    } else {
                        adapter.notifyDataSetChanged();
                    }
                }
                scrollToBottom();
                updateSendButtonState();
                refreshTopBarState(ctx);
                if (voiceTalkMode && !isFinished && resolveHostActivity() != null && reply != null && !TextUtils.isEmpty(reply.text)) {
                    String spoken = stripMarkdownForSpeech(reply.text);
                    if (!TextUtils.isEmpty(spoken)) {
                        updateVoiceTalkStatus("Voice Talk · Speaking...", false);
                        speakText(ctx, reply.id, spoken);
                    } else {
                        AndroidUtilities.runOnUIThread(() -> {
                            Activity a = resolveHostActivity();
                            if (voiceTalkMode && !isFinished && !voiceRecording && !isRunning && !aiVoicePlaying && !ttsSpeaking && a != null) {
                                startWhisperRecordingWithPermission(a);
                            }
                        }, 450);
                    }
                }
            }
        });
    }

    // ---- Pickers & Dialogs ----
    private void showModePicker(Context ctx) {
        ItemOptions o = ItemOptions.makeOptions(this, modePill != null ? modePill : fragmentView);
        int cur = AuraAiAgent.getMode(ctx);
        for (int i = 0; i < AuraAiAgent.MODE_NAMES.length; i++) {
            final int idx = i;
            o.addChecked(cur == idx, AuraAiAgent.MODE_NAMES[idx] + " — " + AuraAiAgent.MODE_DESCRIPTIONS[idx], () -> {
                AuraAiAgent.setMode(ctx, idx);
                refreshTopBarState(ctx);
            });
        }
        o.setGravity(Gravity.LEFT).show();
    }

    private void showWorkspacePicker(Context ctx) {
        List<String> workspaces = AuraAiWorkspace.listWorkspaces(ctx);
        String active = AuraAiWorkspace.getActiveWorkspace(ctx);
        ItemOptions o = ItemOptions.makeOptions(this, workspacePill != null ? workspacePill : fragmentView);
        for (final String w : workspaces) {
            String wLabel = AuraAiWorkspace.DEFAULT_WORKSPACE.equals(w) ? "General" : w;
            o.addChecked(w.equals(active), wLabel, () -> {
                cancelActiveTurnIfAny(ctx);
                AuraAiWorkspace.setActiveWorkspace(ctx, w);
                sessionId = AuraAiAgent.getActiveSessionId(ctx);
                refreshTopBarState(ctx);
                reloadSession(ctx);
            });
        }
        o.addGap();
        o.add(R.drawable.msg_add, "New Project Workspace", () -> promptCreateWorkspace(ctx));
        o.setGravity(Gravity.LEFT).show();
    }

    private void promptCreateWorkspace(Context ctx) {
        EditText et = AuraUiHelper.createStyledInput(ctx, "e.g. crypto-miniapp, portfolio-site", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New Project Workspace");
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Create", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog wsDlg = b.create();
        showDialog(wsDlg);
        View posBtn = wsDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(pv -> {
                String name = et.getText().toString().trim();
                if (name.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a workspace name");
                    return;
                }
                wsDlg.dismiss();
                cancelActiveTurnIfAny(ctx);
                AuraAiWorkspace.setActiveWorkspace(ctx, name);
                sessionId = AuraAiAgent.getActiveSessionId(ctx);
                refreshTopBarState(ctx);
                reloadSession(ctx);
            });
        }
    }

    private View buildSheetRow(Context ctx, String title, CharSequence subtitle, String badgeText, boolean active, int titleColor, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int bg = active ? AuraUiHelper.softBlueBg() : AuraUiHelper.pageBg();
        row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(bg, active ? AuraUiHelper.accentBlue() : AuraUiHelper.cardBorder(), 12));
        row.setPadding(AndroidUtilities.dp(13), AndroidUtilities.dp(10), AndroidUtilities.dp(13), AndroidUtilities.dp(10));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(titleColor != 0 ? titleColor : (active ? AuraUiHelper.softBlueText() : AuraUiHelper.textPrimary()));
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(tv);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView sub = new TextView(ctx);
            sub.setText(subtitle);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            sub.setTextColor(AuraUiHelper.textSecondary());
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setPadding(0, AndroidUtilities.dp(2), 0, 0);
            textCol.addView(sub);
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (!TextUtils.isEmpty(badgeText)) {
            TextView badge = new TextView(ctx);
            badge.setText(badgeText);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            badge.setTypeface(AndroidUtilities.bold());
            badge.setTextColor(active ? 0xFFFFFFFF : AuraUiHelper.softBlueText());
            badge.setBackground(AuraUiHelper.makeRoundedDrawable(active ? AuraUiHelper.accentBlue() : AuraUiHelper.softBlueBg(), 0, 8));
            badge.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(3), AndroidUtilities.dp(8), AndroidUtilities.dp(3));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bLp.leftMargin = AndroidUtilities.dp(8);
            row.addView(badge, bLp);
        }
        row.setOnClickListener(v -> onClick.run());
        return row;
    }

    private void showProjectsPicker(Context ctx) {
        List<File> projs = AuraAiWorkspace.listProjects(ctx);
        if (projs.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "No Mini App or web projects yet. Ask Aura AI to build one!");
            return;
        }
        AuraUiHelper.SheetRootLayout container = AuraUiHelper.createBottomSheetRoot(ctx,
                "Live Preview Studio",
                projs.size() + " project" + (projs.size() == 1 ? "" : "s") + " in workspace");
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout listCol = new LinearLayout(ctx);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        scroll.addView(listCol, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int displayH = ctx.getResources().getDisplayMetrics().heightPixels;
        int maxH = Math.min(AndroidUtilities.dp(340), (int) (displayH * 0.48f));
        container.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        container.setFlexChild(scroll, maxH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);
        for (File f : projs) {
            String rel = f.isDirectory() ? ("projects/" + f.getName() + "/index.html") : ("projects/" + f.getName());
            String sub = f.isDirectory() ? "Project folder · index.html" : "Workspace HTML / asset";
            View row = buildSheetRow(ctx, f.getName(), sub, "Preview \u203A", false, 0, () -> {
                sheet.dismiss();
                openSubFragment(new AuraPreviewActivity(rel, fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)));
            });
            listCol.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }
        showDialog(sheet);
    }

    private void showSessionsDialog(Context ctx) {
        List<AuraAiAgent.SessionInfo> sessions = AuraAiAgent.listSessions(ctx);
        int estTok = AuraAiAgent.estimateSessionTokens(ctx, sessionId);
        AuraUiHelper.SheetRootLayout container = AuraUiHelper.createBottomSheetRoot(ctx,
                "Sessions & Context",
                AuraAiWorkspace.getActiveWorkspace(ctx) + " \u00B7 ~" + estTok + " tokens");

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout listCol = new LinearLayout(ctx);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        scroll.addView(listCol, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int displayH = ctx.getResources().getDisplayMetrics().heightPixels;
        int maxH = Math.min(AndroidUtilities.dp(400), (int) (displayH * 0.56f));
        container.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        container.setFlexChild(scroll, maxH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);
        final AlertDialog[] childDlgRef = new AlertDialog[1];
        sheet.setOnDismissListener(d -> {
            AlertDialog cd = childDlgRef[0];
            childDlgRef[0] = null;
            if (cd != null) {
                try { if (cd.isShowing()) cd.dismiss(); } catch (Throwable ignore) {}
            }
        });

        for (AuraAiAgent.SessionInfo s : sessions) {
            boolean active = s.id.equals(sessionId);
            String sub = s.messageCount + " message" + (s.messageCount == 1 ? "" : "s");
            View row = buildSheetRow(ctx, s.title, sub, active ? "Active" : null, active, 0, () -> {
                sheet.dismiss();
                cancelActiveTurnIfAny(ctx);
                sessionId = s.id;
                AuraAiAgent.switchSession(ctx, sessionId);
                reloadSession(ctx);
            });
            if (sessions.size() > 1) {
                row.setOnLongClickListener(v -> {
                    Activity act = resolveHostActivity();
                    if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return true;
                    AlertDialog.Builder db = new AlertDialog.Builder(act);
                    db.setTitle("Delete Session");
                    db.setMessage("Delete \"" + s.title + "\" permanently?");
                    db.setPositiveButton("Delete", (d, w) -> {
                        sheet.dismiss();
                        if (active) cancelActiveTurnIfAny(ctx);
                        AuraAiAgent.deleteSession(ctx, s.id);
                        sessionId = AuraAiAgent.getActiveSessionId(ctx);
                        reloadSession(ctx);
                        AuraUiHelper.showDeleteBulletin(AuraAiChatFragment.this, "Deleted session");
                        showSessionsDialog(ctx);
                    });
                    db.setNegativeButton("Cancel", null);
                    if (childDlgRef[0] != null) {
                        try { if (childDlgRef[0].isShowing()) childDlgRef[0].dismiss(); } catch (Throwable ignore) {}
                    }
                    AlertDialog delDlg = db.create();
                    childDlgRef[0] = delDlg;
                    delDlg.setOnDismissListener(d -> {
                        if (childDlgRef[0] == delDlg) childDlgRef[0] = null;
                    });
                    delDlg.show();
                    return true;
                });
            }
            listCol.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }

        View div = new View(ctx);
        div.setBackgroundColor(AuraUiHelper.dividerCol());
        listCol.addView(div, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 0, 4, 0, 10));

        listCol.addView(buildSheetRow(ctx, "Search Messages", "Find messages in workspace sessions (/search)", "/search", false, 0, () -> {
            sheet.dismiss();
            showSearchMessagesSheet(ctx, "");
        }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        listCol.addView(buildSheetRow(ctx, "Compress Context Now", "Summarize earlier turns (/compact)", "/compact", false, 0, () -> {
            sheet.dismiss();
            sendUserPrompt(ctx, "/compact", null, null);
        }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        listCol.addView(buildSheetRow(ctx, "Fork Current Session", "Branch conversation history (/fork)", "/fork", false, 0, () -> {
            sheet.dismiss();
            cancelActiveTurnIfAny(ctx);
            sessionId = AuraAiAgent.forkSession(ctx, sessionId);
            reloadSession(ctx);
            AuraUiHelper.showSuccessBulletin(this, "Forked chat into a new session branch");
        }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        listCol.addView(buildSheetRow(ctx, "Export Current Chat", "Save and share Markdown transcript", ".md", false, 0, () -> {
            sheet.dismiss();
            exportChatMarkdown(ctx);
        }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        listCol.addView(buildSheetRow(ctx, "Clear Current Chat", "Erase messages in this session", null, false, 0xFFDC2626, () -> {
            sheet.dismiss();
            cancelActiveTurnIfAny(ctx);
            AuraAiAgent.clearSession(ctx, sessionId);
            reloadSession(ctx);
            AuraUiHelper.showDeleteBulletin(this, "Cleared current chat");
        }), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        showDialog(sheet);
    }

    private static final class SearchEntry {
        final String sessionId;
        final String sessionTitle;
        final boolean isCurrent;
        final int msgIndex;
        final String role;
        final String text;

        SearchEntry(String sessionId, String sessionTitle, boolean isCurrent, int msgIndex, String role, String text) {
            this.sessionId = sessionId;
            this.sessionTitle = sessionTitle;
            this.isCurrent = isCurrent;
            this.msgIndex = msgIndex;
            this.role = role;
            this.text = text;
        }
    }

    private void showSearchMessagesSheet(Context ctx, String initialQuery) {
        if (ctx == null || isFinished || resolveHostActivity() == null) return;
        final String initQ = initialQuery != null ? initialQuery.trim() : "";
        final String curSid = sessionId;
        final List<SearchEntry> pool = new ArrayList<>();
        synchronized (pool) {
            for (int i = 0; i < messages.size(); i++) {
                AuraAiAgent.UiMessage m = messages.get(i);
                if (m != null && !TextUtils.isEmpty(m.text)) {
                    pool.add(new SearchEntry(curSid, "Current", true, i, m.role, m.text));
                }
            }
        }

        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Search AI Chat", "Find messages in current & workspace sessions");

        LinearLayout searchRow = new LinearLayout(ctx);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText searchEt = AuraUiHelper.createStyledInput(ctx, "Search messages...", initQ, false);
        searchEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchRow.addView(searchEt, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        TextView clearBtn = new TextView(ctx);
        clearBtn.setText("✕");
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f);
        clearBtn.setTypeface(AndroidUtilities.bold());
        clearBtn.setTextColor(AuraUiHelper.textSecondary());
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        clearBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 12));
        clearBtn.setVisibility(TextUtils.isEmpty(initQ) ? View.GONE : View.VISIBLE);
        clearBtn.setOnClickListener(v -> searchEt.setText(""));
        searchRow.addView(clearBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 8, 0, 0, 0));
        root.addView(searchRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 6));

        TextView statusTv = new TextView(ctx);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        statusTv.setTextColor(AuraUiHelper.textSecondary());
        statusTv.setPadding(AndroidUtilities.dp(2), 0, AndroidUtilities.dp(2), AndroidUtilities.dp(6));
        root.addView(statusTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout listCol = new LinearLayout(ctx);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, AndroidUtilities.dp(2), 0, AndroidUtilities.dp(6));
        sv.addView(listCol, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int maxH = Math.min(AndroidUtilities.dp(360), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.50f));
        root.addView(sv, new LinearLayout.LayoutParams(LayoutHelper.MATCH_PARENT, maxH));
        root.setFlexChild(sv, maxH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);
        final java.util.concurrent.atomic.AtomicBoolean sheetDismissed = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean allLoaded = new java.util.concurrent.atomic.AtomicBoolean(false);
        sheet.setOnDismissListener(d -> sheetDismissed.set(true));

        Runnable render = () -> {
            if (sheetDismissed.get() || isFinished || resolveHostActivity() == null) return;
            String q = searchEt.getText() != null ? searchEt.getText().toString().trim() : "";
            clearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
            String qLow = q.toLowerCase(java.util.Locale.US);
            listCol.removeAllViews();
            List<SearchEntry> hits = new ArrayList<>();
            synchronized (pool) {
                if (qLow.isEmpty()) {
                    for (int i = pool.size() - 1; i >= 0 && hits.size() < 40; i--) {
                        SearchEntry e = pool.get(i);
                        if (e.isCurrent) hits.add(e);
                    }
                } else {
                    for (int i = pool.size() - 1; i >= 0 && hits.size() < 40; i--) {
                        SearchEntry e = pool.get(i);
                        if (e.text.toLowerCase(java.util.Locale.US).contains(qLow)) {
                            hits.add(e);
                        }
                    }
                }
            }
            if (qLow.isEmpty()) {
                statusTv.setText(allLoaded.get()
                        ? ("Showing recent messages · type to search all sessions")
                        : "Loading other workspace sessions...");
            } else {
                statusTv.setText(hits.size() + (hits.size() >= 40 ? "+" : "") + " match"
                        + (hits.size() == 1 ? "" : "es")
                        + (allLoaded.get() ? "" : " (loading other sessions...)"));
            }
            if (hits.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText(qLow.isEmpty() ? "No messages in this chat yet." : "No matching messages found.");
                empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                empty.setTextColor(AuraUiHelper.textSecondary());
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(24), AndroidUtilities.dp(12), AndroidUtilities.dp(24));
                listCol.addView(empty, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                return;
            }
            for (final SearchEntry hit : hits) {
                String flat = hit.text.replace('\n', ' ').replaceAll("\\s+", " ").trim();
                String snippet = flat;
                if (!qLow.isEmpty()) {
                    int pos = flat.toLowerCase(java.util.Locale.US).indexOf(qLow);
                    if (pos >= 0 && flat.length() > 110) {
                        int start = Math.max(0, pos - 38);
                        int end = Math.min(flat.length(), start + 110);
                        snippet = (start > 0 ? "..." : "") + flat.substring(start, end) + (end < flat.length() ? "..." : "");
                    }
                } else if (snippet.length() > 110) {
                    snippet = snippet.substring(0, 110) + "...";
                }
                String who = "user".equals(hit.role) ? "You" : "Aura AI";
                String badge = hit.isCurrent ? "Current" : (hit.sessionTitle.length() > 16 ? hit.sessionTitle.substring(0, 16) + "..." : hit.sessionTitle);
                CharSequence styledSnippet = snippet;
                if (!qLow.isEmpty()) {
                    android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(snippet);
                    String snipLow = snippet.toLowerCase(java.util.Locale.US);
                    int idx = snipLow.indexOf(qLow);
                    while (idx >= 0) {
                        int endIdx = Math.min(ssb.length(), idx + qLow.length());
                        ssb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), idx, endIdx, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        ssb.setSpan(new android.text.style.ForegroundColorSpan(AuraUiHelper.accentBlue()), idx, endIdx, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        idx = snipLow.indexOf(qLow, endIdx);
                    }
                    styledSnippet = ssb;
                }
                View row = buildSheetRow(ctx, who, styledSnippet, badge, hit.isCurrent, 0, () -> {
                    sheet.dismiss();
                    if (hit.sessionId.equals(sessionId)) {
                        if (recyclerView != null && hit.msgIndex >= 0 && hit.msgIndex < messages.size()) {
                            RecyclerView.LayoutManager lm = recyclerView.getLayoutManager();
                            if (lm instanceof LinearLayoutManager) {
                                ((LinearLayoutManager) lm).scrollToPositionWithOffset(hit.msgIndex, AndroidUtilities.dp(76));
                            } else {
                                recyclerView.smoothScrollToPosition(hit.msgIndex);
                            }
                        }
                    } else {
                        cancelActiveTurnIfAny(ctx);
                        sessionId = hit.sessionId;
                        AuraAiAgent.switchSession(ctx, sessionId);
                        reloadSession(ctx);
                        if (recyclerView != null && hit.msgIndex >= 0 && hit.msgIndex < messages.size()) {
                            final int targetPos = hit.msgIndex;
                            recyclerView.post(() -> {
                                if (recyclerView != null && targetPos < messages.size()) {
                                    RecyclerView.LayoutManager lm = recyclerView.getLayoutManager();
                                    if (lm instanceof LinearLayoutManager) {
                                        ((LinearLayoutManager) lm).scrollToPositionWithOffset(targetPos, AndroidUtilities.dp(76));
                                    } else {
                                        recyclerView.scrollToPosition(targetPos);
                                    }
                                }
                            });
                        }
                    }
                });
                listCol.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }
        };

        final Runnable[] debouncedRender = new Runnable[1];
        searchEt.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                try { AndroidUtilities.hideKeyboard(searchEt); } catch (Throwable ignore) {}
                if (debouncedRender[0] != null) searchEt.removeCallbacks(debouncedRender[0]);
                render.run();
                return true;
            }
            return false;
        });
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (debouncedRender[0] != null) searchEt.removeCallbacks(debouncedRender[0]);
                debouncedRender[0] = render;
                searchEt.postDelayed(render, 120L);
            }
        });
        searchEt.post(() -> {
            if (!sheetDismissed.get()) {
                searchEt.requestFocus();
                try { AndroidUtilities.showKeyboard(searchEt); } catch (Throwable ignore) {}
            }
        });

        final Context appCtx = ctx.getApplicationContext();
        Thread loadT = new Thread(() -> {
            List<SearchEntry> otherEntries = new ArrayList<>();
            try {
                List<AuraAiAgent.SessionInfo> sessions = AuraAiAgent.listSessions(appCtx);
                for (AuraAiAgent.SessionInfo s : sessions) {
                    if (sheetDismissed.get()) return;
                    if (s == null || curSid.equals(s.id)) continue;
                    List<AuraAiAgent.UiMessage> sm = AuraAiAgent.loadMessages(appCtx, s.id);
                    for (int i = 0; i < sm.size(); i++) {
                        AuraAiAgent.UiMessage m = sm.get(i);
                        if (m != null && !TextUtils.isEmpty(m.text)) {
                            otherEntries.add(new SearchEntry(s.id, s.title, false, i, m.role, m.text));
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (sheetDismissed.get() || isFinished || resolveHostActivity() == null) return;
                synchronized (pool) {
                    pool.addAll(otherEntries);
                }
                allLoaded.set(true);
                render.run();
            });
        }, "AuraChatSearchLoad");
        loadT.setDaemon(true);
        loadT.start();

        render.run();
        showDialog(sheet);
    }

    private void exportChatMarkdown(Context ctx) {
        if (messages == null || messages.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "No messages to export yet");
            return;
        }
        try {
            String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
            String wsTitle = AuraAiWorkspace.DEFAULT_WORKSPACE.equals(ws) ? "General" : ws;
            StringBuilder md = new StringBuilder("# Aura AI Chat (" + wsTitle + ")\n\n");
            for (AuraAiAgent.UiMessage m : messages) {
                md.append("## ").append("user".equals(m.role) ? "You" : "Aura AI").append("\n").append(m.text).append("\n\n");
            }
            File cacheDir = new File(ctx.getFilesDir(), "cache");
            if (!cacheDir.exists()) cacheDir.mkdirs();
            File out = new File(cacheDir, "auragram_ai_" + System.currentTimeMillis() + ".md");
            AuraAiWorkspace.writeTextRaw(out, md.toString());
            try {
                Uri uri = FileProvider.getUriForFile(ctx, ApplicationLoader.getApplicationId() + ".provider", out);
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/markdown");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.putExtra(Intent.EXTRA_SUBJECT, "Aura AI Chat Export");
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                ctx.startActivity(Intent.createChooser(send, "Share Chat Markdown"));
            } catch (Throwable shareErr) {
                AuraUiHelper.showSuccessBulletin(this, "Exported to " + out.getName());
            }
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(this, "Could not export chat");
        }
    }

    // ---- Voice Input & Multimodal Image/File Attachment ----
    private void startVoiceInput(Context ctx) {
        if (voiceRecording) {
            stopAndTranscribeMic(ctx);
            return;
        }
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Aura AI...");
            if (parentTabsActivity != null) {
                parentTabsActivity.startActivityForResult(i, RC_VOICE);
            } else {
                startActivityForResult(i, RC_VOICE);
            }
        } catch (Throwable e) {
            toggleWhisperMicRecording(ctx);
        }
    }

    private void toggleWhisperMicRecording(Context ctx) {
        if (voiceRecording) {
            stopAndTranscribeMic(ctx);
            return;
        }
        Activity act = resolveHostActivity();
        if (act == null || ctx == null) return;
        if (Build.VERSION.SDK_INT >= 23 && act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            try {
                requestingAudioPermission = true;
                act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, RC_PERM_AUDIO);
            } catch (Throwable ignore) {
                requestingAudioPermission = false;
            }
            AuraUiHelper.showInfoBulletin(this, "Grant Microphone permission to record voice");
            return;
        }
        startWhisperRecordingWithPermission(ctx);
    }

    private void startWhisperRecordingWithPermission(Context ctx) {
        Activity act = resolveHostActivity();
        if (act == null || ctx == null || voiceRecording) return;
        stopMicRecordingQuietly();
        File f = new File(ctx.getApplicationContext().getCacheDir(), "aura_mic_" + System.currentTimeMillis() + ".m4a");
        MediaRecorder mr = new MediaRecorder();
        try {
            mr.setAudioSource(MediaRecorder.AudioSource.MIC);
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            mr.setAudioSamplingRate(16000);
            mr.setAudioEncodingBitRate(32000);
            mr.setMaxDuration(60_000);
            mr.setOutputFile(f.getAbsolutePath());
            mr.setOnInfoListener((r, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && voiceRecording) {
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity hostAct = resolveHostActivity();
                        if (hostAct != null && voiceRecording) {
                            stopAndTranscribeMic(hostAct);
                        }
                    });
                }
            });
            mr.prepare();
            mr.start();
            voiceRecorder = mr;
            activeMicFile = f;
            voiceRecording = true;
            voiceHeardSpeech = false;
            voiceRecordStartMs = System.currentTimeMillis();
            voiceLastSpeechMs = voiceRecordStartMs;
            if (micBtn != null) micBtn.setColorFilter(0xFFDC2626);
            if (voiceTalkMode) {
                updateVoiceTalkStatus("Voice Talk · Listening...", true);
                startSilencePoller();
            } else {
                AuraUiHelper.showInfoBulletin(this, "Recording voice... tap Mic to transcribe");
            }
        } catch (Throwable e) {
            try { mr.release(); } catch (Throwable ignore) {}
            deleteFileQuietly(f);
            voiceRecorder = null;
            activeMicFile = null;
            voiceRecording = false;
            if (micBtn != null) micBtn.setColorFilter(AuraUiHelper.textSecondary());
            if (voiceTalkMode) {
                updateVoiceTalkStatus("Mic unavailable · Tap Speak to retry", false);
            }
            AuraUiHelper.showErrorBulletin(this, "Microphone unavailable \u2014 check app permissions");
        }
    }

    private void stopAndTranscribeMic(Context ctx) {
        stopSilencePoller();
        MediaRecorder mr = voiceRecorder;
        voiceRecorder = null;
        voiceRecording = false;
        File f = activeMicFile;
        activeMicFile = null;
        if (micBtn != null) micBtn.setColorFilter(AuraUiHelper.textSecondary());
        long recDurMs = Math.max(0L, System.currentTimeMillis() - voiceRecordStartMs);
        boolean stopOk = false;
        if (mr != null) {
            try { mr.stop(); stopOk = true; } catch (Throwable ignore) {}
            try { mr.release(); } catch (Throwable ignore) {}
        }
        if (!stopOk || recDurMs < 450L || f == null || !f.exists() || f.length() < 256) {
            deleteFileQuietly(f);
            if (voiceTalkMode) {
                updateVoiceTalkStatus("Tap Speak to try again (End to exit)", false);
            } else {
                AuraUiHelper.showInfoBulletin(this, "Voice recording too short");
            }
            return;
        }
        final Context appCtx = (ctx != null ? ctx : ApplicationLoader.applicationContext).getApplicationContext();
        final boolean startedInVoiceTalk = voiceTalkMode;
        final long myGen = micTransGen.incrementAndGet();
        AtomicBoolean prevCancel = activeMicCancel;
        if (prevCancel != null) prevCancel.set(true);
        final AtomicBoolean myCancel = new AtomicBoolean(false);
        activeMicCancel = myCancel;
        if (startedInVoiceTalk) {
            updateVoiceTalkStatus("Voice Talk · Transcribing...", false);
        } else {
            AuraUiHelper.showInfoBulletin(this, AuraAiKeyRouter.hasOfflineTinyAsrPack() ? "Transcribing offline with TinyASR..." : "Transcribing with Free Whisper AI...");
        }
        ATTACH_EXEC.execute(() -> {
            String out;
            try {
                out = AuraAiKeyRouter.transcribeAudioFile(appCtx, f, "", myCancel);
            } finally {
                deleteFileQuietly(f);
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (activeMicCancel == myCancel) activeMicCancel = null;
                if (myCancel.get() || myGen != micTransGen.get() || (startedInVoiceTalk && !voiceTalkMode)) return;
                Activity act = resolveHostActivity();
                if (act == null) return;
                if (TextUtils.isEmpty(out) || out.startsWith("ERROR:") || out.startsWith("[Audio transcription cancelled]")) {
                    if (voiceTalkMode) {
                        updateVoiceTalkStatus("Didn't catch that · Tap Speak to retry", false);
                    } else {
                        AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this,
                                TextUtils.isEmpty(out) ? "Could not transcribe audio" : out);
                    }
                    return;
                }
                String clean = out.replaceFirst("^\\[[^\\]]+\\]\\s*", "").trim();
                if ("(No speech detected)".equalsIgnoreCase(clean)) {
                    clean = "";
                }
                if (!clean.isEmpty()) {
                    if (voiceTalkMode && !isRunning) {
                        updateVoiceTalkStatus("Voice Talk · Thinking...", false);
                        sendUserPrompt(act, clean, null, null);
                    } else if (inputBox != null && !startedInVoiceTalk) {
                        String cur = inputBox.getText().toString();
                        inputBox.setText((cur.isEmpty() ? "" : (cur + " ")) + clean);
                        inputBox.setSelection(inputBox.getText().length());
                    } else if (voiceTalkMode) {
                        updateVoiceTalkStatus("Didn't catch that · Tap Speak to retry", false);
                    }
                } else if (voiceTalkMode) {
                    updateVoiceTalkStatus("Didn't catch that · Tap Speak to retry", false);
                } else {
                    AuraUiHelper.showInfoBulletin(AuraAiChatFragment.this, "No speech detected — try speaking closer to the mic");
                }
            });
        });
    }

    private void startVoiceTalkMode(Context ctx) {
        if (ctx == null) return;
        if (isRunning) cancelActiveTurnIfAny(ctx);
        stopAudioPlayback();
        voiceTalkMode = true;
        if (voiceTalkBanner != null) voiceTalkBanner.setVisibility(View.VISIBLE);
        updateVoiceTalkStatus("Voice Talk · Starting mic...", false);
        toggleWhisperMicRecording(ctx);
    }

    private void stopVoiceTalkMode() {
        voiceTalkMode = false;
        micTransGen.incrementAndGet();
        AtomicBoolean mc = activeMicCancel;
        if (mc != null) {
            mc.set(true);
            activeMicCancel = null;
        }
        stopSilencePoller();
        stopMicRecordingQuietly();
        stopAudioPlayback();
        if (voiceTalkBanner != null) voiceTalkBanner.setVisibility(View.GONE);
    }

    private void updateVoiceTalkStatus(String text, boolean isListening) {
        if (voiceTalkStatusTv != null) voiceTalkStatusTv.setText(text);
        if (voiceTalkSendBtn != null) {
            voiceTalkSendBtn.setText(isListening ? "Send" : "Speak");
        }
    }

    private void startSilencePoller() {
        stopSilencePoller();
        voiceSilencePoller = new Runnable() {
            @Override
            public void run() {
                if (!voiceTalkMode || !voiceRecording || voiceRecorder == null) return;
                View rootV = getFragmentView();
                if (rootV == null || rootV.getWindowVisibility() != View.VISIBLE) {
                    stopMicRecordingQuietly();
                    return;
                }
                long now = System.currentTimeMillis();
                int amp = 0;
                try {
                    amp = voiceRecorder.getMaxAmplitude();
                } catch (Throwable ignore) {
                }
                if (amp > 1600) {
                    voiceHeardSpeech = true;
                    voiceLastSpeechMs = now;
                }
                Activity act = resolveHostActivity();
                if (voiceHeardSpeech && (now - voiceLastSpeechMs >= 1800L) && (now - voiceRecordStartMs >= 1200L)) {
                    if (act != null) stopAndTranscribeMic(act);
                    return;
                }
                if (!voiceHeardSpeech && (now - voiceRecordStartMs >= 12_000L)) {
                    stopMicRecordingQuietly();
                    updateVoiceTalkStatus("Tap Speak or talk... (End to exit)", false);
                    return;
                }
                AndroidUtilities.runOnUIThread(this, 250);
            }
        };
        AndroidUtilities.runOnUIThread(voiceSilencePoller, 250);
    }

    private void stopSilencePoller() {
        if (voiceSilencePoller != null) {
            AndroidUtilities.cancelRunOnUIThread(voiceSilencePoller);
            voiceSilencePoller = null;
        }
    }

    private static String stripMarkdownForSpeech(String md) {
        if (TextUtils.isEmpty(md)) return "";
        String s = md.replaceAll("```[\\s\\S]*?```", " code snippet omitted ");
        s = s.replaceAll("\\[([^\\]]+)\\]\\([^)]+\\)", "$1");
        s = s.replaceAll("[#*_`>~]+", " ");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > 900) s = s.substring(0, 900);
        return s;
    }

    private void stopMicRecordingQuietly() {
        stopSilencePoller();
        micTransGen.incrementAndGet();
        AtomicBoolean mc = activeMicCancel;
        if (mc != null) {
            mc.set(true);
            activeMicCancel = null;
        }
        voiceRecording = false;
        MediaRecorder mr = voiceRecorder;
        voiceRecorder = null;
        if (mr != null) {
            try { mr.stop(); } catch (Throwable ignore) {}
            try { mr.release(); } catch (Throwable ignore) {}
        }
        File f = activeMicFile;
        activeMicFile = null;
        deleteFileQuietly(f);
        if (micBtn != null) {
            try { micBtn.setColorFilter(AuraUiHelper.textSecondary()); } catch (Throwable ignore) {}
        }
    }

    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        Activity act = getParentActivity();
        if (act == null && parentTabsActivity != null) act = parentTabsActivity.getParentActivity();
        if (requestCode == RC_PERM_AUDIO) {
            requestingAudioPermission = false;
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && act != null) {
                startWhisperRecordingWithPermission(act);
            } else if (voiceTalkMode) {
                stopVoiceTalkMode();
                AuraUiHelper.showErrorBulletin(this, "Microphone permission denied \u2014 Voice Talk stopped");
            }
        }
    }

    private void showUserBubbleMenu(Context ctx, View anchor, AuraAiAgent.UiMessage msg, String rawUser) {
        String promptOnly = rawUser;
        int attCut = rawUser.indexOf("\n\n[Attached File:");
        if (attCut >= 0) {
            String head = rawUser.substring(0, attCut).trim();
            if (!head.isEmpty()) promptOnly = head;
        } else {
            int attStart = rawUser.indexOf("[Attached File:");
            if (attStart > 0) {
                String head = rawUser.substring(0, attStart).trim();
                if (!head.isEmpty()) promptOnly = head;
            }
        }
        final String loadText = promptOnly;
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_copy, "Copy", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "Message", rawUser);
            AuraUiHelper.showCopyBulletin(this, "Copied message");
        });
        o.add(R.drawable.msg_edit, "Load into Input", () -> {
            if (inputBox != null) {
                inputBox.setText(loadText);
                inputBox.setSelection(loadText.length());
                AuraUiHelper.showInfoBulletin(this, "Loaded message into input");
            }
        });
        if (!isRunning) {
            o.add(R.drawable.msg_retry, "Edit & Resend", () -> {
                if (isRunning) {
                    AuraUiHelper.showInfoBulletin(this, "Wait for current turn or tap Stop first");
                    return;
                }
                if (inputBox != null) {
                    inputBox.setText(loadText);
                    inputBox.setSelection(loadText.length());
                }
                int idx = messages.indexOf(msg);
                if (idx >= 0) {
                    while (messages.size() > idx) messages.remove(messages.size() - 1);
                    AuraAiAgent.saveMessages(ctx, currentWorkspace, sessionId, messages);
                    if (adapter != null) adapter.notifyDataSetChanged();
                    setEmptyStateVisible(messages.isEmpty());
                    refreshTopBarState(ctx);
                }
                AuraUiHelper.showInfoBulletin(this, "Edit and tap Send");
            });
            o.add(R.drawable.msg_delete, "Delete Message", true, () -> {
                if (isRunning) {
                    AuraUiHelper.showInfoBulletin(this, "Wait for current turn or tap Stop first");
                    return;
                }
                int idx = messages.indexOf(msg);
                if (idx >= 0) {
                    messages.remove(idx);
                    AuraAiAgent.saveMessages(ctx, currentWorkspace, sessionId, messages);
                    if (adapter != null) adapter.notifyDataSetChanged();
                    setEmptyStateVisible(messages.isEmpty());
                    refreshTopBarState(ctx);
                }
            });
        }
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showSmartContextMenu(Context ctx, View anchor) {
        org.telegram.ui.Components.ItemOptions o = org.telegram.ui.Components.ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_add, "Attach Photo or File", this::openAttachPicker);
        o.add(R.drawable.aura_ic_mic, "Voice Talk Mode (Hands-Free)", () -> startVoiceTalkMode(ctx));
        o.add(R.drawable.aura_ic_sparkle, "AI Workflows (1-Tap Recipes)", () ->
                AuraWorkflowManager.showWorkflowsSheet(this, ctx, (wf, resolved) -> sendUserPrompt(ctx, resolved, null, null)));
        o.add(R.drawable.msg_link2, "Insert Last Mini App URL", () -> {
            String u = AuraWebAppHelper.getLastCapturedUrl();
            if (TextUtils.isEmpty(u)) {
                AuraUiHelper.showInfoBulletin(this, "No Mini App opened in this session yet");
            } else if (inputBox != null) {
                String cur = inputBox.getText().toString();
                inputBox.setText((cur.isEmpty() ? "" : cur + "\n") + u);
                inputBox.setSelection(inputBox.getText().length());
            }
        });
        o.add(R.drawable.aura_ic_globe, "Cloud Browser (Take over)", () -> openCloudBrowser(ctx));
        o.add(R.drawable.aura_ic_terminal, "Live Terminal (Local + Cloud)", () -> openSubFragment(new AuraTerminalActivity()));
        o.add(R.drawable.msg_folders, "Mention Workspace File (@file)", () -> showMentionFilePicker(ctx));
        o.add(R.drawable.aura_ic_sync, "Compress Context (/compact)", () -> sendUserPrompt(ctx, "/compact", null, null));
        o.add(R.drawable.msg_folders, "Browse Workspace Files", () -> openSubFragment(new AuraWorkspaceBrowserActivity()));
        o.add(R.drawable.msg_share, "Export Chat (.md)", () -> exportChatMarkdown(ctx));
        o.add(R.drawable.aura_ic_key, "Providers & API Keys", () -> openSubFragment(new AuraAiKeysActivity()));
        int mcpActive = AuraMcpClient.countEnabledServers(ctx);
        o.add(R.drawable.aura_ic_mcp, mcpActive > 0 ? ("MCP Connectors (" + mcpActive + ")") : "MCP Connectors", () -> openSubFragment(new AuraAiStoreActivity(AuraAiStoreActivity.TAB_CONNECTORS)));
        o.add(R.drawable.aura_ic_remote, "Remote AI Control (MCP)", () -> openSubFragment(new AuraRemoteControlActivity()));
        o.setGravity(Gravity.LEFT).show();
    }

    private void showMentionFilePicker(Context ctx) {
        List<String> rels = new ArrayList<>();
        collectWorkspaceFiles(AuraAiWorkspace.getRoot(ctx), "", rels);
        if (rels.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "No workspace files yet");
            return;
        }
        AuraUiHelper.SheetRootLayout container = AuraUiHelper.createBottomSheetRoot(ctx,
                "Mention Workspace File",
                "Inserts @file context reference into your prompt");
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout listCol = new LinearLayout(ctx);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        scroll.addView(listCol, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int displayH = ctx.getResources().getDisplayMetrics().heightPixels;
        int maxH = Math.min(AndroidUtilities.dp(340), (int) (displayH * 0.48f));
        container.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        container.setFlexChild(scroll, maxH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);
        for (String rel : rels) {
            int slash = rel.lastIndexOf('/');
            String name = slash >= 0 ? rel.substring(slash + 1) : rel;
            String dir = slash >= 0 ? rel.substring(0, slash) : "workspace root";
            View row = buildSheetRow(ctx, name, dir, "@" + name, false, 0, () -> {
                sheet.dismiss();
                if (inputBox != null) {
                    String cur = inputBox.getText().toString();
                    String mention = "@" + rel + " ";
                    inputBox.setText((cur.isEmpty() || cur.endsWith(" ")) ? (cur + mention) : (cur + " " + mention));
                    inputBox.setSelection(inputBox.getText().length());
                }
            });
            listCol.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }
        showDialog(sheet);
    }

    private void collectWorkspaceFiles(File dir, String prefix, List<String> out) {
        if (dir == null || !dir.exists() || out.size() >= 30) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.getName().startsWith(".") || "sessions".equals(f.getName())) continue;
            String rel = prefix.isEmpty() ? f.getName() : (prefix + "/" + f.getName());
            if (f.isDirectory()) {
                collectWorkspaceFiles(f, rel, out);
            } else {
                if (isBinaryExtension(f.getName())) continue;
                out.add(rel);
                if (out.size() >= 30) return;
            }
        }
    }

    private static boolean isBinaryExtension(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String low = name.toLowerCase(Locale.US);
        return low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp")
                || low.endsWith(".gif") || low.endsWith(".bmp") || low.endsWith(".heic") || low.endsWith(".ico")
                || low.endsWith(".mp4") || low.endsWith(".mov") || low.endsWith(".webm") || low.endsWith(".mkv")
                || low.endsWith(".mp3") || low.endsWith(".wav") || low.endsWith(".ogg") || low.endsWith(".m4a")
                || low.endsWith(".zip") || low.endsWith(".tar") || low.endsWith(".gz") || low.endsWith(".7z")
                || low.endsWith(".apk") || low.endsWith(".so") || low.endsWith(".dex") || low.endsWith(".bin")
                || low.endsWith(".pdf") || low.endsWith(".docx") || low.endsWith(".xlsx") || low.endsWith(".pptx")
                || low.endsWith(".ods") || low.endsWith(".odt") || low.endsWith(".odp") || low.endsWith(".db")
                || low.endsWith(".sqlite") || low.endsWith(".woff") || low.endsWith(".woff2") || low.endsWith(".ttf");
    }

    private static boolean isLikelyBinary(byte[] data) {
        if (data == null || data.length == 0) return false;
        int check = Math.min(data.length, 4096);
        int suspicious = 0;
        for (int i = 0; i < check; i++) {
            int b = data[i] & 0xFF;
            if (b == 0) return true;
            if (b < 0x09 || (b > 0x0D && b < 0x20)) suspicious++;
        }
        return suspicious * 100 > check * 15;
    }

    private void openAttachPicker() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "image/*",
                    "text/*",
                    "application/pdf",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/vnd.oasis.opendocument.text",
                    "application/vnd.oasis.opendocument.spreadsheet",
                    "application/vnd.oasis.opendocument.presentation",
                    "text/csv",
                    "text/comma-separated-values",
                    "application/csv",
                    "application/xml",
                    "application/json",
                    "application/javascript"
            });
            if (parentTabsActivity != null) {
                parentTabsActivity.startActivityForResult(i, RC_ATTACH);
            } else {
                startActivityForResult(i, RC_ATTACH);
            }
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(this, "File picker unavailable");
        }
    }

    private void clearAttachment() {
        attachGen.incrementAndGet();
        pendingImageBase64 = null;
        pendingImageMime = null;
        pendingFileText = null;
        pendingAttachLabel = null;
        if (attachChip != null) attachChip.setVisibility(View.GONE);
        updateSendButtonState();
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        Context ctx = resolveHostActivity();
        if (ctx == null || resultCode != Activity.RESULT_OK || data == null) return;
        if (requestCode == RC_VOICE) {
            ArrayList<String> res = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (res != null && !res.isEmpty() && inputBox != null) {
                String cur = inputBox.getText().toString();
                inputBox.setText((cur.isEmpty() ? "" : cur + " ") + res.get(0));
                inputBox.setSelection(inputBox.getText().length());
            }
        } else if (requestCode == RC_ATTACH && data.getData() != null) {
            Uri uri = data.getData();
            String mime = ctx.getContentResolver().getType(uri);
            final Context appCtx = ctx.getApplicationContext();
            final long myAttachGen = attachGen.incrementAndGet();
            ATTACH_EXEC.execute(() -> {
                try {
                    String fileName = resolveDocumentDisplayName(appCtx, uri);
                    String lowerName = fileName.toLowerCase(Locale.US);
                    String lowerMime = mime != null ? mime.toLowerCase(Locale.US) : "";
                    boolean isSvg = "image/svg+xml".equals(lowerMime) || lowerName.endsWith(".svg");
                    boolean isImage = !isSvg && (lowerMime.startsWith("image/")
                            || (TextUtils.isEmpty(lowerMime) && (lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")
                            || lowerName.endsWith(".png") || lowerName.endsWith(".webp") || lowerName.endsWith(".gif"))));

                    if (isImage) {
                        int exifOrient = ExifInterface.ORIENTATION_NORMAL;
                        if (Build.VERSION.SDK_INT >= 24) {
                            try (InputStream isExif = appCtx.getContentResolver().openInputStream(uri)) {
                                if (isExif != null) {
                                    exifOrient = new ExifInterface(isExif).getAttributeInt(
                                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                                }
                            } catch (Throwable ignore) {
                            }
                        }
                        BitmapFactory.Options bounds = new BitmapFactory.Options();
                        bounds.inJustDecodeBounds = true;
                        try (InputStream isBounds = appCtx.getContentResolver().openInputStream(uri)) {
                            if (isBounds == null) {
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Unable to open selected image");
                                });
                                return;
                            }
                            BitmapFactory.decodeStream(isBounds, null, bounds);
                        }
                        int origW = bounds.outWidth;
                        int origH = bounds.outHeight;
                        int max = 1024;
                        int sample = 1;
                        if (origW > 0 && origH > 0) {
                            while ((origW / sample) > max || (origH / sample) > max) {
                                sample *= 2;
                            }
                        }
                        Bitmap bmp;
                        try (InputStream isDecode = appCtx.getContentResolver().openInputStream(uri)) {
                            if (isDecode == null) {
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Unable to open selected image");
                                });
                                return;
                            }
                            BitmapFactory.Options opts = new BitmapFactory.Options();
                            opts.inSampleSize = sample;
                            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                            bmp = BitmapFactory.decodeStream(isDecode, null, opts);
                        }
                        if (bmp == null) {
                            AndroidUtilities.runOnUIThread(() -> {
                                if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Could not decode image format");
                            });
                            return;
                        }
                        final int reportW = origW > 0 ? origW : bmp.getWidth();
                        final int reportH = origH > 0 ? origH : bmp.getHeight();
                        Bitmap rotated = applyExifOrientation(bmp, exifOrient);
                        if (rotated != bmp) bmp.recycle();
                        Bitmap scaled = rotated;
                        if (rotated.getWidth() > max || rotated.getHeight() > max) {
                            float scale = Math.min((float) max / rotated.getWidth(), (float) max / rotated.getHeight());
                            scaled = Bitmap.createScaledBitmap(rotated, Math.max(1, (int) (rotated.getWidth() * scale)), Math.max(1, (int) (rotated.getHeight() * scale)), true);
                            if (scaled != rotated) rotated.recycle();
                        }
                        Bitmap jpegSrc = scaled;
                        if (scaled.hasAlpha()) {
                            jpegSrc = Bitmap.createBitmap(scaled.getWidth(), scaled.getHeight(), Bitmap.Config.ARGB_8888);
                            Canvas canvas = new Canvas(jpegSrc);
                            canvas.drawColor(Color.WHITE);
                            canvas.drawBitmap(scaled, 0f, 0f, null);
                            scaled.recycle();
                        }
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        jpegSrc.compress(Bitmap.CompressFormat.JPEG, 82, bos);
                        jpegSrc.recycle();
                        String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                        AndroidUtilities.runOnUIThread(() -> {
                            if (myAttachGen != attachGen.get() || resolveHostActivity() == null || attachChip == null) return;
                            pendingImageBase64 = b64;
                            pendingImageMime = "image/jpeg";
                            pendingFileText = null;
                            pendingAttachLabel = "Image (" + reportW + "x" + reportH + ")";
                            attachChip.setText(pendingAttachLabel + " \u00B7 \u00D7");
                            attachChip.setVisibility(View.VISIBLE);
                            updateSendButtonState();
                        });
                    } else {
                        boolean isOfficeOrPdf = lowerMime.contains("pdf") || lowerMime.contains("officedocument")
                                || lowerMime.contains("opendocument")
                                || lowerName.endsWith(".pdf") || lowerName.endsWith(".docx")
                                || lowerName.endsWith(".xlsx") || lowerName.endsWith(".pptx")
                                || lowerName.endsWith(".ods") || lowerName.endsWith(".odt")
                                || lowerName.endsWith(".odp");

                        long declaredSize = resolveDocumentSize(appCtx, uri);
                        if (isOfficeOrPdf && declaredSize > 4_500_000L) {
                            AndroidUtilities.runOnUIThread(() -> {
                                if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Document exceeds 4.5 MB limit");
                            });
                            return;
                        }

                        try (InputStream is = appCtx.getContentResolver().openInputStream(uri)) {
                            if (is == null) return;
                            int maxRead = isOfficeOrPdf ? 4_500_000 : 32_768;
                            ByteArrayOutputStream bos = new ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int n;
                            int total = 0;
                            while (total <= maxRead && (n = is.read(buf, 0, Math.min(buf.length, (maxRead + 1) - total))) > 0) {
                                int keep = Math.min(n, maxRead - bos.size());
                                if (keep > 0) {
                                    bos.write(buf, 0, keep);
                                }
                                total += n;
                            }
                            if (isOfficeOrPdf && total > maxRead) {
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Document exceeds 4.5 MB limit");
                                });
                                return;
                            }
                            final String rawContent;
                            final String chipText;
                            if (isOfficeOrPdf) {
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showInfoBulletin(AuraAiChatFragment.this, "Reading " + fileName + "...");
                                });
                                rawContent = AuraAiKeyRouter.extractDocumentMarkdownSync(appCtx, fileName, bos.toByteArray(), mime);
                                if (rawContent.startsWith("ERROR:")) {
                                    AndroidUtilities.runOnUIThread(() -> {
                                        if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, rawContent);
                                    });
                                    return;
                                }
                                chipText = "Doc: " + fileName + " (Markdown) \u00B7 \u00D7";
                            } else {
                                byte[] bytes = bos.toByteArray();
                                if (isLikelyBinary(bytes)) {
                                    AndroidUtilities.runOnUIThread(() -> {
                                        if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Binary files aren't supported as text attachments");
                                    });
                                    return;
                                }
                                String s = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                                rawContent = total > maxRead ? (s + "\n... [file truncated at 32 KB]") : s;
                                chipText = "File: " + fileName + " \u00B7 \u00D7";
                            }
                            final String content = rawContent.length() > 24_000
                                    ? (rawContent.substring(0, 24_000) + "\n... [truncated to 24,000 chars]")
                                    : rawContent;
                            AndroidUtilities.runOnUIThread(() -> {
                                if (myAttachGen != attachGen.get() || resolveHostActivity() == null || attachChip == null) return;
                                pendingFileText = content;
                                pendingImageBase64 = null;
                                pendingAttachLabel = fileName;
                                attachChip.setText(chipText);
                                attachChip.setVisibility(View.VISIBLE);
                                updateSendButtonState();
                            });
                        }
                    }
                } catch (Throwable e) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (myAttachGen == attachGen.get() && resolveHostActivity() != null) AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Could not attach file");
                    });
                }
            });
        }
    }

    private void attachLocalFileAsync(Context ctx, File file, String mime, String fileName) {
        if (ctx == null || file == null || !file.exists()) return;
        final Context appCtx = ctx.getApplicationContext();
        final String resolvedName = !TextUtils.isEmpty(fileName) ? fileName : file.getName();
        final String lowerMime = mime != null ? mime.toLowerCase(Locale.US) : "";
        final String lowerName = resolvedName.toLowerCase(Locale.US);
        final long myAttachGen = attachGen.incrementAndGet();
        AndroidUtilities.runOnUIThread(() -> {
            if (myAttachGen != attachGen.get() || resolveHostActivity() == null || attachChip == null) return;
            attachChip.setText("Preparing " + resolvedName + "... \u00B7 \u00D7");
            attachChip.setVisibility(View.VISIBLE);
        });
        ATTACH_EXEC.execute(() -> {
            try {
                boolean isSvg = "image/svg+xml".equals(lowerMime) || lowerName.endsWith(".svg");
                boolean isImage = !isSvg && (lowerMime.startsWith("image/")
                        || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")
                        || lowerName.endsWith(".png") || lowerName.endsWith(".webp") || lowerName.endsWith(".gif"));
                if (isImage) {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
                    int origW = bounds.outWidth;
                    int origH = bounds.outHeight;
                    int max = 1024;
                    int sample = 1;
                    while (origW > 0 && origH > 0 && ((origW / sample) > max || (origH / sample) > max)) {
                        sample *= 2;
                    }
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
                    if (bmp == null) {
                        AndroidUtilities.runOnUIThread(() -> {
                            if (myAttachGen != attachGen.get() || resolveHostActivity() == null) return;
                            if (attachChip != null) attachChip.setVisibility(View.GONE);
                            AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Could not decode shared image");
                        });
                        return;
                    }
                    int exifOrient = ExifInterface.ORIENTATION_NORMAL;
                    try {
                        exifOrient = new ExifInterface(file.getAbsolutePath()).getAttributeInt(
                                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    } catch (Throwable ignore) {
                    }
                    final int rw = origW > 0 ? origW : bmp.getWidth();
                    final int rh = origH > 0 ? origH : bmp.getHeight();
                    Bitmap rotated = applyExifOrientation(bmp, exifOrient);
                    if (rotated != bmp) {
                        bmp.recycle();
                        bmp = rotated;
                    }
                    if (bmp.getWidth() > max || bmp.getHeight() > max) {
                        float scale = Math.min((float) max / bmp.getWidth(), (float) max / bmp.getHeight());
                        Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, (int) (bmp.getWidth() * scale)), Math.max(1, (int) (bmp.getHeight() * scale)), true);
                        if (scaled != bmp) bmp.recycle();
                        bmp = scaled;
                    }
                    if (bmp.hasAlpha()) {
                        Bitmap bg = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
                        Canvas c = new Canvas(bg);
                        c.drawColor(Color.WHITE);
                        c.drawBitmap(bmp, 0f, 0f, null);
                        bmp.recycle();
                        bmp = bg;
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos);
                    bmp.recycle();
                    String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (myAttachGen != attachGen.get() || resolveHostActivity() == null || attachChip == null) return;
                        pendingImageBase64 = b64;
                        pendingImageMime = "image/jpeg";
                        pendingFileText = null;
                        pendingAttachLabel = "Shared Image (" + rw + "x" + rh + ")";
                        attachChip.setText(pendingAttachLabel + " \u00B7 \u00D7");
                        attachChip.setVisibility(View.VISIBLE);
                        updateSendButtonState();
                    });
                } else {
                    boolean isOfficeOrPdf = lowerMime.contains("pdf") || lowerMime.contains("officedocument")
                            || lowerMime.contains("opendocument") || lowerName.endsWith(".pdf")
                            || lowerName.endsWith(".docx") || lowerName.endsWith(".xlsx") || lowerName.endsWith(".pptx")
                            || lowerName.endsWith(".ods") || lowerName.endsWith(".odt") || lowerName.endsWith(".odp");
                    int maxRead = isOfficeOrPdf ? 4_500_000 : 32_768;
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while (bos.size() < maxRead && (n = fis.read(buf, 0, Math.min(buf.length, maxRead - bos.size()))) > 0) {
                            bos.write(buf, 0, n);
                        }
                    }
                    byte[] bytes = bos.toByteArray();
                    if (!isOfficeOrPdf && isLikelyBinary(bytes)) {
                        AndroidUtilities.runOnUIThread(() -> {
                            if (myAttachGen == attachGen.get() && resolveHostActivity() != null) {
                                if (attachChip != null) attachChip.setVisibility(View.GONE);
                                AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Binary files aren't supported as text attachments");
                            }
                        });
                        return;
                    }
                    String rawContent = isOfficeOrPdf
                            ? AuraAiKeyRouter.extractDocumentMarkdownSync(appCtx, resolvedName, bytes, mime)
                            : new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                    if (rawContent.startsWith("ERROR:")) {
                        AndroidUtilities.runOnUIThread(() -> {
                            if (myAttachGen != attachGen.get() || resolveHostActivity() == null) return;
                            if (attachChip != null) attachChip.setVisibility(View.GONE);
                            AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, rawContent);
                        });
                        return;
                    }
                    final String content = rawContent.length() > 24_000
                            ? (rawContent.substring(0, 24_000) + "\n... [truncated to 24,000 chars]")
                            : rawContent;
                    AndroidUtilities.runOnUIThread(() -> {
                        if (myAttachGen != attachGen.get() || resolveHostActivity() == null || attachChip == null) return;
                        pendingFileText = content;
                        pendingImageBase64 = null;
                        pendingAttachLabel = resolvedName;
                        attachChip.setText("Shared: " + resolvedName + " \u00B7 \u00D7");
                        attachChip.setVisibility(View.VISIBLE);
                        updateSendButtonState();
                    });
                }
            } catch (Throwable ignore) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (myAttachGen != attachGen.get() || resolveHostActivity() == null) return;
                    if (attachChip != null) attachChip.setVisibility(View.GONE);
                    AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Could not attach shared file");
                });
            } finally {
                deleteFileQuietly(file);
            }
        });
    }

    private static Bitmap applyExifOrientation(Bitmap bmp, int orient) {
        if (bmp == null) return null;
        Matrix m = new Matrix();
        switch (orient) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.postRotate(90f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.postRotate(180f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.postRotate(270f);
                break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.preScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.preScale(1f, -1f);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.postRotate(90f);
                m.preScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.postRotate(270f);
                m.preScale(-1f, 1f);
                break;
            default:
                return bmp;
        }
        try {
            return Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        } catch (Throwable ignore) {
            return bmp;
        }
    }

    private static long resolveDocumentSize(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }
        } catch (Throwable ignore) {
        }
        return -1L;
    }

    private static String resolveDocumentDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (!TextUtils.isEmpty(n)) return n;
            }
        } catch (Throwable ignore) {
        }
        String last = uri.getLastPathSegment();
        return !TextUtils.isEmpty(last) ? last : "document.txt";
    }

    private void deleteActiveVoiceTempFile() {
        File f = activeVoiceTempFile;
        activeVoiceTempFile = null;
        deleteFileQuietly(f);
    }

    private static void deleteFileQuietly(File f) {
        if (f != null) {
            try {
                if (f.exists()) f.delete();
            } catch (Throwable ignore) {
            }
        }
    }

    private void requestSpeechAudioFocus(Context appCtx) {
        synchronized (audioFocusLock) {
            try {
                if (voiceAudioManager == null && appCtx != null) {
                    voiceAudioManager = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
                }
                if (voiceAudioManager == null) return;
                if (Build.VERSION.SDK_INT >= 26) {
                    AudioAttributes attrs = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build();
                    AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                            .setAudioAttributes(attrs)
                            .setOnAudioFocusChangeListener(voiceFocusListener)
                            .build();
                    voiceFocusRequest = req;
                    voiceAudioManager.requestAudioFocus(req);
                } else {
                    voiceAudioManager.requestAudioFocus(voiceFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
                }
            } catch (Throwable ignore) {
            }
        }
    }

    private void abandonSpeechAudioFocus() {
        synchronized (audioFocusLock) {
            try {
                AudioManager am = voiceAudioManager;
                if (am == null) return;
                if (Build.VERSION.SDK_INT >= 26 && voiceFocusRequest instanceof AudioFocusRequest) {
                    am.abandonAudioFocusRequest((AudioFocusRequest) voiceFocusRequest);
                    voiceFocusRequest = null;
                } else {
                    am.abandonAudioFocus(voiceFocusListener);
                }
            } catch (Throwable ignore) {
            }
        }
    }

    private void stopAudioPlayback() {
        voiceGen.incrementAndGet();
        ttsSpeaking = false;
        aiVoicePlaying = false;
        boolean hadMsg = speakingMessageId != null;
        speakingMessageId = null;
        if (tts != null) {
            try { tts.stop(); } catch (Throwable ignore) {}
        }
        MediaPlayer mp = aiVoicePlayer;
        aiVoicePlayer = null;
        if (mp != null) {
            try { mp.stop(); } catch (Throwable ignore) {}
            try { mp.release(); } catch (Throwable ignore) {}
        }
        deleteActiveVoiceTempFile();
        abandonSpeechAudioFocus();
        if (hadMsg && adapter != null && !isFinished) {
            AndroidUtilities.runOnUIThread(() -> {
                if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
            });
        }
        if (voiceTalkMode && !isFinished) {
            updateVoiceTalkStatus("Voice Talk · Tap Speak to continue", false);
        }
    }

    private void speakText(Context ctx, String msgId, String text) {
        boolean wasSpeaking = (tts != null && ttsSpeaking) || aiVoicePlaying;
        String prevId = speakingMessageId;
        if (wasSpeaking && (prevId == null || prevId.equals(msgId))) {
            stopAudioPlayback();
            AuraUiHelper.showInfoBulletin(this, "Stopped speaking");
            return;
        }
        if (wasSpeaking) {
            stopAudioPlayback();
        }
        if (TextUtils.isEmpty(text)) return;
        final String stripped = stripMarkdownForSpeech(text);
        if (TextUtils.isEmpty(stripped)) return;
        final String clean = stripped.length() > 1500 ? stripped.substring(0, 1500) : stripped;
        final String detectedLang = AuraTranslator.detectLanguageFast(clean);
        final String ttsLang = (!TextUtils.isEmpty(detectedLang) && !"und".equals(detectedLang)) ? detectedLang : "en";
        final Context appCtx = ctx.getApplicationContext();
        final long gen = voiceGen.incrementAndGet();
        aiVoicePlaying = true;
        speakingMessageId = msgId;
        if (adapter != null) adapter.notifyDataSetChanged();
        if (!"en".equals(ttsLang) && !"es".equals(ttsLang)) {
            aiVoicePlaying = false;
            speakViaSystemTts(appCtx, clean, gen, msgId);
            return;
        }
        if (!voiceTalkMode) AuraUiHelper.showInfoBulletin(this, "Synthesizing AI voice...");
        TTS_EXEC.execute(() -> {
            byte[] mp3 = AuraAiKeyRouter.synthesizeSpeechSync(appCtx, clean, ttsLang);
            if (mp3 != null && mp3.length > 64 && gen == voiceGen.get() && aiVoicePlaying) {
                File tmp = null;
                try {
                    tmp = new File(appCtx.getCacheDir(), "aura_tts_" + gen + ".mp3");
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp)) {
                        fos.write(mp3);
                    }
                    if (gen != voiceGen.get() || !aiVoicePlaying) {
                        deleteFileQuietly(tmp);
                        return;
                    }
                    final File readyFile = tmp;
                    AndroidUtilities.runOnUIThread(() -> {
                        if (gen != voiceGen.get() || !aiVoicePlaying || resolveHostActivity() == null) {
                            deleteFileQuietly(readyFile);
                            return;
                        }
                        MediaPlayer mp = null;
                        try {
                            MediaPlayer old = aiVoicePlayer;
                            aiVoicePlayer = null;
                            if (old != null) {
                                try { old.stop(); } catch (Throwable ignore) {}
                                try { old.release(); } catch (Throwable ignore) {}
                            }
                            deleteActiveVoiceTempFile();
                            activeVoiceTempFile = readyFile;

                            mp = new MediaPlayer();
                            aiVoicePlayer = mp;
                            mp.setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build());
                            mp.setDataSource(readyFile.getAbsolutePath());
                            mp.setOnPreparedListener(p -> {
                                if (gen != voiceGen.get() || !aiVoicePlaying || resolveHostActivity() == null) {
                                    if (aiVoicePlayer == p) aiVoicePlayer = null;
                                    try { p.release(); } catch (Throwable ignore) {}
                                    if (activeVoiceTempFile == readyFile) activeVoiceTempFile = null;
                                    deleteFileQuietly(readyFile);
                                    return;
                                }
                                requestSpeechAudioFocus(appCtx);
                                try {
                                    p.start();
                                } catch (Throwable startErr) {
                                    if (aiVoicePlayer == p) aiVoicePlayer = null;
                                    try { p.release(); } catch (Throwable ignore) {}
                                    if (activeVoiceTempFile == readyFile) activeVoiceTempFile = null;
                                    deleteFileQuietly(readyFile);
                                    aiVoicePlaying = false;
                                    speakViaSystemTts(appCtx, clean, gen, msgId);
                                }
                            });
                            mp.setOnCompletionListener(p -> {
                                boolean current = (gen == voiceGen.get());
                                if (current) {
                                    aiVoicePlaying = false;
                                    if (msgId != null && msgId.equals(speakingMessageId)) {
                                        speakingMessageId = null;
                                    }
                                }
                                if (aiVoicePlayer == p) aiVoicePlayer = null;
                                try { p.release(); } catch (Throwable ignore) {}
                                if (activeVoiceTempFile == readyFile) activeVoiceTempFile = null;
                                deleteFileQuietly(readyFile);
                                if (current) abandonSpeechAudioFocus();
                                if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                                if (current && voiceTalkMode && !isFinished) {
                                    AndroidUtilities.runOnUIThread(() -> {
                                        Activity a = resolveHostActivity();
                                        if (voiceTalkMode && !isFinished && !voiceRecording && !isRunning && !aiVoicePlaying && !ttsSpeaking && a != null) {
                                            startWhisperRecordingWithPermission(a);
                                        }
                                    }, 450);
                                }
                            });
                            mp.setOnErrorListener((p, what, extra) -> {
                                boolean current = (gen == voiceGen.get());
                                if (aiVoicePlayer == p) aiVoicePlayer = null;
                                try { p.release(); } catch (Throwable ignore) {}
                                if (activeVoiceTempFile == readyFile) activeVoiceTempFile = null;
                                deleteFileQuietly(readyFile);
                                if (current && resolveHostActivity() != null) {
                                    aiVoicePlaying = false;
                                    speakViaSystemTts(appCtx, clean, gen, msgId);
                                } else if (current) {
                                    abandonSpeechAudioFocus();
                                }
                                return true;
                            });
                            mp.prepareAsync();
                        } catch (Throwable err) {
                            boolean current = (gen == voiceGen.get());
                            if (mp != null) {
                                if (aiVoicePlayer == mp) aiVoicePlayer = null;
                                try { mp.release(); } catch (Throwable ignore) {}
                            }
                            if (activeVoiceTempFile == readyFile) activeVoiceTempFile = null;
                            deleteFileQuietly(readyFile);
                            if (current && resolveHostActivity() != null) {
                                aiVoicePlaying = false;
                                speakViaSystemTts(appCtx, clean, gen, msgId);
                            } else if (current) {
                                abandonSpeechAudioFocus();
                            }
                        }
                    });
                    return;
                } catch (Throwable ignore) {
                    deleteFileQuietly(tmp);
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (gen != voiceGen.get() || !aiVoicePlaying || resolveHostActivity() == null) return;
                aiVoicePlaying = false;
                speakViaSystemTts(appCtx, clean, gen, msgId);
            });
        });
    }

    private void applySystemTtsLanguage(TextToSpeech engine, String sampleText) {
        if (engine == null) return;
        String det = AuraTranslator.detectLanguageFast(sampleText != null ? sampleText : "");
        Locale targetLoc = (!TextUtils.isEmpty(det) && !"und".equals(det)) ? new Locale(det) : Locale.getDefault();
        int langRes = engine.setLanguage(targetLoc);
        if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.US);
        }
    }

    private void speakViaSystemTts(Context ctx, String clean, long gen, String msgId) {
        if (gen != voiceGen.get() || resolveHostActivity() == null) return;
        final Context appCtx = ctx.getApplicationContext();
        final String uttId = "aura_tts_" + gen;
        if (tts == null) {
            ttsReady = false;
            pendingTtsClean = clean;
            pendingTtsGen = gen;
            pendingTtsMsgId = msgId;
            final TextToSpeech[] holder = new TextToSpeech[1];
            holder[0] = new TextToSpeech(appCtx, status -> AndroidUtilities.runOnUIThread(() -> {
                TextToSpeech engine = holder[0];
                if (isFinished || engine == null || engine != tts) {
                    if (engine != null) {
                        try { engine.shutdown(); } catch (Throwable ignore) {}
                    }
                    return;
                }
                if (status == TextToSpeech.SUCCESS) {
                    applySystemTtsLanguage(engine, pendingTtsClean);
                    engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String utteranceId) { ttsSpeaking = true; }
                        @Override public void onDone(String utteranceId) {
                            boolean current = (utteranceId != null && utteranceId.equals("aura_tts_" + voiceGen.get()));
                            if (current) {
                                ttsSpeaking = false;
                                speakingMessageId = null;
                                abandonSpeechAudioFocus();
                            }
                            AndroidUtilities.runOnUIThread(() -> {
                                if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                                if (current && voiceTalkMode && !isFinished) {
                                    AndroidUtilities.runOnUIThread(() -> {
                                        Activity a = resolveHostActivity();
                                        if (voiceTalkMode && !isFinished && !voiceRecording && !isRunning && !aiVoicePlaying && !ttsSpeaking && a != null) {
                                            startWhisperRecordingWithPermission(a);
                                        }
                                    }, 450);
                                }
                            });
                        }
                        @Override public void onError(String utteranceId) { onDone(utteranceId); }
                        @Override public void onError(String utteranceId, int errorCode) { onDone(utteranceId); }
                    });
                    ttsReady = true;
                    String pClean = pendingTtsClean;
                    long pGen = pendingTtsGen;
                    String pMsgId = pendingTtsMsgId;
                    pendingTtsClean = null;
                    pendingTtsGen = -1L;
                    pendingTtsMsgId = null;
                    if (!TextUtils.isEmpty(pClean) && pGen == voiceGen.get() && resolveHostActivity() != null) {
                        speakingMessageId = pMsgId;
                        ttsSpeaking = true;
                        requestSpeechAudioFocus(appCtx);
                        int res = engine.speak(pClean, TextToSpeech.QUEUE_FLUSH, null, "aura_tts_" + pGen);
                        if (res != TextToSpeech.SUCCESS) {
                            ttsSpeaking = false;
                            if (pMsgId != null && pMsgId.equals(speakingMessageId)) speakingMessageId = null;
                            abandonSpeechAudioFocus();
                            if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                            if (voiceTalkMode && !isFinished) updateVoiceTalkStatus("Voice unavailable · Tap Speak to continue", false);
                            AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Text-to-speech failed to start");
                            return;
                        }
                        if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                    }
                } else {
                    ttsReady = false;
                    ttsSpeaking = false;
                    pendingTtsClean = null;
                    pendingTtsGen = -1L;
                    pendingTtsMsgId = null;
                    if (gen == voiceGen.get()) {
                        speakingMessageId = null;
                        abandonSpeechAudioFocus();
                    }
                    tts = null;
                    try { engine.shutdown(); } catch (Throwable ignore) {}
                    if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                    if (voiceTalkMode && !isFinished) updateVoiceTalkStatus("Voice unavailable · Tap Speak to continue", false);
                }
            }));
            tts = holder[0];
        } else if (!ttsReady) {
            pendingTtsClean = clean;
            pendingTtsGen = gen;
            pendingTtsMsgId = msgId;
            speakingMessageId = msgId;
            if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
            AuraUiHelper.showInfoBulletin(this, "Initializing voice engine...");
        } else {
            applySystemTtsLanguage(tts, clean);
            speakingMessageId = msgId;
            ttsSpeaking = true;
            requestSpeechAudioFocus(appCtx);
            int res = tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, uttId);
            if (res != TextToSpeech.SUCCESS) {
                ttsSpeaking = false;
                if (msgId != null && msgId.equals(speakingMessageId)) speakingMessageId = null;
                abandonSpeechAudioFocus();
                if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                if (voiceTalkMode && !isFinished) updateVoiceTalkStatus("Voice unavailable · Tap Speak to continue", false);
                AuraUiHelper.showErrorBulletin(this, "Text-to-speech failed to start");
                return;
            }
            if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
        }
    }

    // ---- TabFragmentDelegate ----
    @Override
    public boolean canParentTabsSlide(MotionEvent ev, boolean forward) {
        // Prevent horizontal tab swipes while interacting with input box or reading code
        if (inputDock != null && ev != null) {
            int[] loc = new int[2];
            inputDock.getLocationOnScreen(loc);
            if (ev.getRawY() >= loc[1]) return false;
        }
        return false;
    }

    @Override
    public void onParentTabAppear() {
        if (!currentThemeSurfaceKey().equals(lastThemeSurfaceKey)) {
            refreshThemeSurface();
        }
        Context ctx = resolveHostActivity();
        if (ctx != null) {
            refreshTopBarState(ctx);
            String liveWs = AuraAiWorkspace.getActiveWorkspace(ctx);
            String activeId = AuraAiAgent.getActiveSessionId(ctx);
            if (!liveWs.equals(currentWorkspace) || !activeId.equals(sessionId)) {
                cancelActiveTurnIfAny(ctx);
                sessionId = activeId;
                reloadSession(ctx);
            }
        }
    }

    @Override
    public void onParentScrollToTop() {
        if (recyclerView != null && !messages.isEmpty()) {
            recyclerView.smoothScrollToPosition(0);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        isResumedVisible = true;
        if (!currentThemeSurfaceKey().equals(lastThemeSurfaceKey)) {
            refreshThemeSurface();
        } else if (headerScrim != null) {
            headerScrim.refresh();
        }
        Context ctx = resolveHostActivity();
        if (ctx != null) {
            refreshTopBarState(ctx);
            String liveWs = AuraAiWorkspace.getActiveWorkspace(ctx);
            String activeId = AuraAiAgent.getActiveSessionId(ctx);
            if (!liveWs.equals(currentWorkspace) || !activeId.equals(sessionId)) {
                cancelActiveTurnIfAny(ctx);
                sessionId = activeId;
                reloadSession(ctx);
            }
        }
    }

    @Override
    public void onPause() {
        isResumedVisible = false;
        if (hasMainTabs && parentTabsActivity != null && keyboardVisible) {
            keyboardVisible = false;
            parentTabsActivity.setTabsVisibleByTab(true);
        }
        super.onPause();
        if (voiceTalkMode) {
            if (!requestingAudioPermission) {
                stopVoiceTalkMode();
            }
        } else {
            stopMicRecordingQuietly();
        }
    }

    @Override
    public void onFragmentDestroy() {
        if (headerScrim != null) {
            headerScrim.detach();
            headerScrim = null;
        }
        org.telegram.ui.Components.Bulletin.removeDelegate(this);
        if (browserStateListener != null) {
            AuraCloudBrowserEngine.removeListener(browserStateListener);
            browserStateListener = null;
        }
        cancelActiveTurnIfAny(getParentActivity());
        stopVoiceTalkMode();
        if (hasMainTabs && parentTabsActivity != null) {
            parentTabsActivity.setTabsVisibleByTab(true);
        }
        super.onFragmentDestroy();
        if (fragmentView != null && keyboardListener != null) {
            fragmentView.getViewTreeObserver().removeOnGlobalLayoutListener(keyboardListener);
        }
        ttsReady = false;
        stopAudioPlayback();
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Throwable ignore) {
            }
            tts = null;
        }
    }

    // ---- Recycling 60 FPS Chat Adapter ----
    private class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.Holder> {
        private final Context ctx;

        ChatAdapter(Context ctx) {
            this.ctx = ctx;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout outer = new LinearLayout(ctx);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            outer.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));
            return new Holder(outer);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position, @NonNull List<Object> payloads) {
            if (payloads == null || payloads.isEmpty()) {
                onBindViewHolder(h, position);
                return;
            }
            boolean handledStatus = false;
            boolean handledStream = false;
            if (payloads.contains(PAYLOAD_STATUS)) {
                if (h.liveStatusTv == null) {
                    onBindViewHolder(h, position);
                    return;
                }
                String liveTxt = !TextUtils.isEmpty(streamingStatus) ? streamingStatus : "Thinking...";
                h.liveStatusTv.setText(liveTxt);
                if (h.liveStreamTv != null && position >= 0 && position < messages.size()
                        && "...".equals(messages.get(position).text)) {
                    h.liveStreamTv.setText(liveTxt);
                }
                handledStatus = true;
            }
            if (payloads.contains(PAYLOAD_STREAM)) {
                if (h.liveStreamTv == null || position < 0 || position >= messages.size()) {
                    onBindViewHolder(h, position);
                    return;
                }
                String cur = messages.get(position).text;
                if (!"...".equals(cur)) {
                    h.liveStreamTv.setTextColor(AuraUiHelper.textPrimary());
                    h.liveStreamTv.setText(cur != null ? cur : "");
                }
                handledStream = true;
            }
            if (!handledStatus && !handledStream) {
                onBindViewHolder(h, position);
            }
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            h.liveStatusTv = null;
            h.liveStreamTv = null;
            AuraAiAgent.UiMessage msg = messages.get(position);
            boolean isUser = "user".equals(msg.role);
            h.root.removeAllViews();
            h.root.setGravity(isUser ? Gravity.RIGHT : Gravity.LEFT);

            float r18 = AndroidUtilities.dp(18);
            float r5 = AndroidUtilities.dp(5);

            LinearLayout bubble = new LinearLayout(ctx);
            bubble.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            if (isUser) {
                bg = new GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        new int[]{AuraUiHelper.accentBlueLight(), AuraUiHelper.accentBlue()});
                bg.setCornerRadii(new float[]{r18, r18, r18, r18, r5, r5, r18, r18});
                bubble.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
                bubble.setElevation(AndroidUtilities.dp(1));
            } else {
                bg.setColor(AuraUiHelper.cardBg());
                bg.setCornerRadii(new float[]{r18, r18, r18, r18, r18, r18, r5, r5});
                bubble.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
                bubble.setElevation(AndroidUtilities.dp(1.5f));
            }
            bubble.setBackground(bg);

            if (msg.hasImage) {
                TextView imgTag = new TextView(ctx);
                imgTag.setText("Attached Image");
                imgTag.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                imgTag.setTypeface(AndroidUtilities.bold());
                imgTag.setTextColor(isUser ? 0xFFE0F2FE : AuraUiHelper.softBlueText());
                imgTag.setPadding(0, 0, 0, AndroidUtilities.dp(4));
                bubble.addView(imgTag);
            }

            if (isUser) {
                String rawUser = msg.text != null ? msg.text : "";
                String displayUser = rawUser;
                String attachedLabel = null;
                int attIdx = rawUser.indexOf("[Attached File:");
                if (attIdx >= 0) {
                    int endBracket = rawUser.indexOf(']', attIdx);
                    if (endBracket > attIdx) {
                        attachedLabel = rawUser.substring(attIdx + "[Attached File:".length(), endBracket).trim();
                        displayUser = rawUser.substring(0, attIdx).trim();
                    }
                }
                if (!TextUtils.isEmpty(displayUser)) {
                    TextView body = new TextView(ctx);
                    body.setText(displayUser);
                    body.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
                    body.setTextColor(0xFFFFFFFF);
                    body.setLineSpacing(AndroidUtilities.dp(3), 1.06f);
                    body.setTextIsSelectable(true);
                    body.setOnLongClickListener(v -> {
                        showUserBubbleMenu(ctx, bubble, msg, rawUser);
                        return true;
                    });
                    bubble.addView(body);
                }
                if (!TextUtils.isEmpty(attachedLabel)) {
                    TextView pill = new TextView(ctx);
                    pill.setText("Attached: " + attachedLabel);
                    pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                    pill.setTypeface(AndroidUtilities.bold());
                    pill.setTextColor(0xFFE0F2FE);
                    pill.setBackground(AuraUiHelper.makeRoundedDrawable(0x33FFFFFF, 0, 8));
                    pill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4));
                    LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (!TextUtils.isEmpty(displayUser)) aLp.topMargin = AndroidUtilities.dp(6);
                    bubble.addView(pill, aLp);
                }
                bubble.setOnLongClickListener(v -> {
                    showUserBubbleMenu(ctx, bubble, msg, rawUser);
                    return true;
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = AndroidUtilities.dp(52);
                h.root.addView(bubble, lp);
                return;
            }

            // Assistant Header Row: Prism emblem + Aura AI + active spinner or model/latency meta
            LinearLayout headerRow = new LinearLayout(ctx);
            headerRow.setOrientation(LinearLayout.HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            headerRow.setPadding(0, 0, 0, AndroidUtilities.dp(8));

            FrameLayout miniBadge = new FrameLayout(ctx);
            GradientDrawable miniBg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFF65CAFF, 0xFF1569CF}
            );
            miniBg.setCornerRadius(AndroidUtilities.dp(7));
            miniBadge.setBackground(miniBg);
            ImageView miniIcon = new ImageView(ctx);
            miniIcon.setImageResource(R.drawable.aura_ic_ai);
            miniIcon.setColorFilter(Color.WHITE);
            miniBadge.addView(miniIcon, LayoutHelper.createFrame(13, 13, Gravity.CENTER));
            headerRow.addView(miniBadge, LayoutHelper.createLinear(22, 22, Gravity.CENTER_VERTICAL));

            TextView brandTv = new TextView(ctx);
            brandTv.setText("Aura AI");
            brandTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            brandTv.setTypeface(AndroidUtilities.bold());
            brandTv.setTextColor(AuraUiHelper.textPrimary());
            brandTv.setPadding(AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8), 0);
            headerRow.addView(brandTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

            boolean isLiveTurn = isRunning && activeLiveMessageId != null && activeLiveMessageId.equals(msg.id);
            boolean isThinking = isLiveTurn && "...".equals(msg.text);
            if (isLiveTurn) {
                String liveTxt = !TextUtils.isEmpty(streamingStatus) ? streamingStatus : "Thinking...";
                TextView statusTv = new TextView(ctx);
                statusTv.setText(liveTxt);
                statusTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                statusTv.setTypeface(AndroidUtilities.bold());
                statusTv.setTextColor(AuraUiHelper.accentBlue());
                statusTv.setSingleLine(true);
                statusTv.setEllipsize(TextUtils.TruncateAt.END);
                statusTv.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
                statusTv.setPadding(0, 0, AndroidUtilities.dp(6), 0);
                LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, LayoutHelper.WRAP_CONTENT, 1f);
                stLp.gravity = Gravity.CENTER_VERTICAL;
                headerRow.addView(statusTv, stLp);
                h.liveStatusTv = statusTv;

                ProgressBar spin = new ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall);
                if (spin.getIndeterminateDrawable() != null) {
                    spin.getIndeterminateDrawable().mutate().setColorFilter(AuraUiHelper.accentBlue(), PorterDuff.Mode.SRC_IN);
                }
                headerRow.addView(spin, LayoutHelper.createLinear(16, 16, Gravity.CENTER_VERTICAL));
            } else if (!TextUtils.isEmpty(msg.meta)) {
                TextView metaTv = new TextView(ctx);
                metaTv.setText(msg.meta);
                metaTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                metaTv.setTextColor(AuraUiHelper.textSecondary());
                metaTv.setSingleLine(true);
                metaTv.setEllipsize(TextUtils.TruncateAt.END);
                metaTv.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, LayoutHelper.WRAP_CONTENT, 1f);
                mLp.gravity = Gravity.CENTER_VERTICAL;
                headerRow.addView(metaTv, mLp);
            }
            bubble.addView(headerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            // Collapsible Team Discussion or Tool Steps & Diffs pill
            if (!TextUtils.isEmpty(msg.trace)) {
                boolean isTeam = msg.trace.startsWith("[1.");
                String showLabel = isTeam ? "Team Discussion \u25BE" : "Tool steps & diffs \u25BE";
                String hideLabel = isTeam ? "Hide team discussion \u25B4" : "Hide tool steps & diffs \u25B4";

                LinearLayout traceCard = new LinearLayout(ctx);
                traceCard.setOrientation(LinearLayout.VERTICAL);
                traceCard.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), 0, 12));
                traceCard.setPadding(AndroidUtilities.dp(11), AndroidUtilities.dp(8), AndroidUtilities.dp(11), AndroidUtilities.dp(8));

                TextView traceToggle = new TextView(ctx);
                traceToggle.setText(showLabel);
                traceToggle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                traceToggle.setTypeface(AndroidUtilities.bold());
                traceToggle.setTextColor(AuraUiHelper.softBlueText());

                android.widget.ScrollView traceScroll = new android.widget.ScrollView(ctx);
                traceScroll.setVerticalScrollBarEnabled(true);
                TextView traceBody = new TextView(ctx);
                traceBody.setText(msg.trace);
                traceBody.setTypeface(Typeface.MONOSPACE);
                traceBody.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                traceBody.setTextColor(AuraUiHelper.textSecondary());
                traceBody.setPadding(0, AndroidUtilities.dp(6), 0, 0);
                traceScroll.addView(traceBody, new android.widget.ScrollView.LayoutParams(
                        LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                traceScroll.setVisibility(View.GONE);

                traceToggle.setOnClickListener(v -> {
                    boolean show = traceScroll.getVisibility() != View.VISIBLE;
                    traceScroll.setVisibility(show ? View.VISIBLE : View.GONE);
                    traceToggle.setText(show ? hideLabel : showLabel);
                });
                traceCard.addView(traceToggle);
                int maxTraceH = AndroidUtilities.dp(240);
                traceCard.addView(traceScroll, new LinearLayout.LayoutParams(
                        LayoutHelper.MATCH_PARENT, Math.min(maxTraceH, AndroidUtilities.dp(220))));
                bubble.addView(traceCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }

            final String shownText = (!TextUtils.isEmpty(msg.id)
                    && showingTranslatedIds.contains(msg.id)
                    && translatedReplies.containsKey(msg.id))
                    ? translatedReplies.get(msg.id)
                    : msg.text;
            // Rich Markdown & Code Cards Body (with inline 1-tap Preview for HTML/SVG snippets)
            LinearLayout bodyWrap = new LinearLayout(ctx);
            bodyWrap.setOrientation(LinearLayout.VERTICAL);
            if (isLiveTurn) {
                TextView streamTv = new TextView(ctx);
                if (isThinking) {
                    streamTv.setText(!TextUtils.isEmpty(streamingStatus) ? streamingStatus : "Generating response...");
                    streamTv.setTextColor(AuraUiHelper.textSecondary());
                } else {
                    streamTv.setText(msg.text != null ? msg.text : "");
                    streamTv.setTextColor(AuraUiHelper.textPrimary());
                }
                streamTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
                streamTv.setLineSpacing(AndroidUtilities.dp(3), 1.06f);
                bodyWrap.addView(streamTv);
                h.liveStreamTv = streamTv;
            } else {
                AuraAiMarkdown.renderInto(ctx, bodyWrap, shownText, (lang, code) -> {
                    boolean isSvg = (lang != null && lang.toLowerCase(Locale.US).contains("svg"))
                            || (code != null && code.trim().toLowerCase(Locale.US).startsWith("<svg"));
                    String ext = isSvg ? "index.svg" : "index.html";
                    String rel = ".preview/" + ext;
                    AuraAiWorkspace.writeFileInternal(ctx, rel, code != null ? code : "", false);
                    openSubFragment(new AuraPreviewActivity(rel, fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)));
                });
            }
            bubble.addView(bodyWrap, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            // Live Browser Card (exact Screenshot 3 UX: Globe + live status + preview thumbnail + 'Open browser' pill)
            if ("__AURA_BROWSER__".equals(msg.previewRelPath)) {
                AuraCloudBrowserEngine.SessionState bst = AuraCloudBrowserEngine.getState();
                LinearLayout bCard = new LinearLayout(ctx);
                bCard.setOrientation(LinearLayout.VERTICAL);
                bCard.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
                bCard.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 16));

                LinearLayout bHead = new LinearLayout(ctx);
                bHead.setOrientation(LinearLayout.HORIZONTAL);
                bHead.setGravity(Gravity.CENTER_VERTICAL);
                FrameLayout bIconWrap = new FrameLayout(ctx);
                bIconWrap.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 18));
                ImageView bIcon = new ImageView(ctx);
                bIcon.setImageResource(R.drawable.aura_ic_globe);
                bIcon.setColorFilter(AuraUiHelper.accentBlue());
                bIconWrap.addView(bIcon, LayoutHelper.createFrame(18, 18, Gravity.CENTER));
                bHead.addView(bIconWrap, LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

                LinearLayout bTitles = new LinearLayout(ctx);
                bTitles.setOrientation(LinearLayout.VERTICAL);
                TextView bt1 = new TextView(ctx);
                bt1.setText("Browser");
                bt1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
                bt1.setTypeface(AndroidUtilities.bold());
                bt1.setTextColor(AuraUiHelper.textPrimary());
                bTitles.addView(bt1);

                TextView bt2 = new TextView(ctx);
                String bSub = !TextUtils.isEmpty(bst.statusText) ? bst.statusText : (!TextUtils.isEmpty(bst.pageTitle) ? bst.pageTitle : "Working");
                bt2.setText(bSub);
                bt2.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
                bt2.setTextColor(AuraUiHelper.textSecondary());
                bt2.setSingleLine(true);
                bt2.setEllipsize(TextUtils.TruncateAt.END);
                bTitles.addView(bt2);
                bHead.addView(bTitles, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
                bCard.addView(bHead, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

                if (!TextUtils.isEmpty(bst.latestThumbRelPath)) {
                    final File bThumbFile = resolvePreviewImageFile(ctx, bst.latestThumbRelPath);
                    if (bThumbFile != null) {
                        final ImageView bThumbIv = new ImageView(ctx);
                        bThumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        bThumbIv.setAdjustViewBounds(true);
                        bThumbIv.setMaxHeight(AndroidUtilities.dp(180));
                        bThumbIv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 12));
                        bThumbIv.setClipToOutline(true);
                        final String cKey = bThumbFile.getAbsolutePath() + ":" + bThumbFile.lastModified();
                        Bitmap cached = PREVIEW_THUMB_CACHE.get(cKey);
                        if (cached != null && !cached.isRecycled()) {
                            bThumbIv.setImageBitmap(cached);
                        } else {
                            bThumbIv.setTag(cKey);
                            THUMB_EXEC.execute(() -> {
                                Bitmap bmp = decodePreviewThumbnail(bThumbFile, 512);
                                if (bmp != null) {
                                    PREVIEW_THUMB_CACHE.put(cKey, bmp);
                                    AndroidUtilities.runOnUIThread(() -> {
                                        if (!isFinished && cKey.equals(bThumbIv.getTag())) bThumbIv.setImageBitmap(bmp);
                                    });
                                }
                            });
                        }
                        bCard.addView(bThumbIv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));
                    }
                }

                TextView openBrowserBtn = new TextView(ctx);
                openBrowserBtn.setText("Open browser");
                openBrowserBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                openBrowserBtn.setTypeface(AndroidUtilities.bold());
                openBrowserBtn.setTextColor(AuraUiHelper.textPrimary());
                openBrowserBtn.setGravity(Gravity.CENTER);
                openBrowserBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
                openBrowserBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.cardBg(), AuraUiHelper.cardBorder(), 20));
                openBrowserBtn.setOnClickListener(v -> openCloudBrowser(ctx));
                bCard.addView(openBrowserBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));

                bubble.addView(bCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));
            } else if ("__AURA_TERMINAL__".equals(msg.previewRelPath)) {
                AuraVpsManager.TerminalSnapshot tSnap = AuraVpsManager.getTerminalSnapshot();
                LinearLayout tCard = new LinearLayout(ctx);
                tCard.setOrientation(LinearLayout.VERTICAL);
                tCard.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
                tCard.setBackground(AuraUiHelper.makeRoundedDrawable(0xFF0F172A, 0x22FFFFFF, 16));

                TextView tTitle = new TextView(ctx);
                tTitle.setText("Terminal · " + tSnap.targetLabel);
                tTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
                tTitle.setTypeface(AndroidUtilities.bold());
                tTitle.setTextColor(0xFF38BDF8);
                tTitle.setSingleLine(true);
                tTitle.setEllipsize(TextUtils.TruncateAt.END);
                tCard.addView(tTitle);

                TextView openTermBtn = new TextView(ctx);
                openTermBtn.setText("Open terminal");
                openTermBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                openTermBtn.setTypeface(AndroidUtilities.bold());
                openTermBtn.setTextColor(Color.WHITE);
                openTermBtn.setGravity(Gravity.CENTER);
                openTermBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
                openTermBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 18));
                openTermBtn.setOnClickListener(v -> openSubFragment(new AuraTerminalActivity()));
                tCard.addView(openTermBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));

                bubble.addView(tCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));
            } else if (!TextUtils.isEmpty(msg.previewRelPath)) {
                final String thumbPath = msg.previewRelPath;
                final File thumbFile = resolvePreviewImageFile(ctx, thumbPath);
                String studioTarget = thumbPath;
                if (thumbFile != null && thumbPath.toLowerCase(Locale.US).endsWith(".html")) {
                    int slash = thumbPath.lastIndexOf('/');
                    studioTarget = (slash >= 0 ? thumbPath.substring(0, slash + 1) : "") + thumbFile.getName();
                }
                final String openPreviewRelPath = studioTarget;
                if (thumbFile != null) {
                    final ImageView thumbIv = new ImageView(ctx);
                    thumbIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    thumbIv.setAdjustViewBounds(true);
                    thumbIv.setMaxHeight(AndroidUtilities.dp(220));
                    thumbIv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 12));
                    thumbIv.setPadding(AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2));
                    thumbIv.setClipToOutline(true);

                    final String cacheKey = thumbFile.getAbsolutePath() + ":" + thumbFile.lastModified();
                    Bitmap cached = PREVIEW_THUMB_CACHE.get(cacheKey);
                    if (cached != null && !cached.isRecycled()) {
                        thumbIv.setImageBitmap(cached);
                    } else {
                        thumbIv.setTag(cacheKey);
                        THUMB_EXEC.execute(() -> {
                            Bitmap bmp = decodePreviewThumbnail(thumbFile, 512);
                            if (bmp != null) {
                                PREVIEW_THUMB_CACHE.put(cacheKey, bmp);
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (!isFinished && cacheKey.equals(thumbIv.getTag())) {
                                        thumbIv.setImageBitmap(bmp);
                                    }
                                });
                            }
                        });
                    }
                    thumbIv.setOnClickListener(v -> openSubFragment(new AuraPreviewActivity(
                            openPreviewRelPath,
                            fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)
                    )));
                    bubble.addView(thumbIv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));
                }

                LinearLayout prevBtn = new LinearLayout(ctx);
                prevBtn.setOrientation(LinearLayout.HORIZONTAL);
                prevBtn.setGravity(Gravity.CENTER);
                GradientDrawable pBg = new GradientDrawable();
                pBg.setColor(AuraUiHelper.accentBlue());
                pBg.setCornerRadius(AndroidUtilities.dp(12));
                prevBtn.setBackground(pBg);
                prevBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));

                ImageView prevIv = new ImageView(ctx);
                prevIv.setImageResource(R.drawable.aura_ic_preview);
                prevIv.setColorFilter(Color.WHITE);
                prevBtn.addView(prevIv, LayoutHelper.createLinear(16, 16, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

                String shortFile = openPreviewRelPath.contains("/")
                        ? openPreviewRelPath.substring(openPreviewRelPath.lastIndexOf('/') + 1)
                        : openPreviewRelPath;
                TextView prevTv = new TextView(ctx);
                prevTv.setText("Open Live Preview (" + shortFile + ")");
                prevTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                prevTv.setTypeface(AndroidUtilities.bold());
                prevTv.setTextColor(0xFFFFFFFF);
                prevTv.setSingleLine(true);
                prevTv.setEllipsize(TextUtils.TruncateAt.END);
                prevBtn.addView(prevTv);

                prevBtn.setOnClickListener(v -> openSubFragment(new AuraPreviewActivity(
                        openPreviewRelPath,
                        fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)
                )));
                bubble.addView(prevBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));
            }

            // Confirm / Cancel Guardrail Card (Account-Verified!)
            if (!TextUtils.isEmpty(msg.pendingActionJson)) {
                LinearLayout confirmCard = new LinearLayout(ctx);
                confirmCard.setOrientation(LinearLayout.VERTICAL);
                int amberBorder = AuraUiHelper.isDarkSurface() ? 0xFF6B4E1A : 0xFFFDE68A;
                confirmCard.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softAmberBg(), amberBorder, 12));
                confirmCard.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));

                TextView sum = new TextView(ctx);
                sum.setText(msg.pendingActionSummary);
                sum.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
                sum.setTextColor(AuraUiHelper.softAmberText());
                confirmCard.addView(sum);

                LinearLayout btnRow = new LinearLayout(ctx);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setPadding(0, AndroidUtilities.dp(8), 0, 0);

                TextView okBtn = createControlPill(ctx, 0xFF16A34A, 0xFFFFFFFF);
                okBtn.setText("Confirm & Run");
                okBtn.setOnClickListener(v -> {
                    int pos = h.getAdapterPosition();
                    if (pos < 0 || pos >= messages.size()) return;
                    long curUid = UserConfig.getInstance(UserConfig.selectedAccount).getClientUserId();
                    if (msg.pendingAccountUserId != 0 && curUid != msg.pendingAccountUserId) {
                        AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this,
                                "Blocked: Active Telegram account changed since this action was drafted.");
                        return;
                    }
                    String actJson = msg.pendingActionJson;
                    msg.pendingActionJson = "";
                    final String confirmedSessionId = sessionId;
                    final String confirmedWorkspace = currentWorkspace;
                    AuraAiAgent.saveMessages(ctx, confirmedWorkspace, confirmedSessionId, messages);
                    notifyItemChanged(pos);
                    AuraAiAgent.executeConfirmedActionAsync(ctx, UserConfig.selectedAccount, actJson, new AuraAiAgent.RunCallback() {
                        @Override public void onStatus(String status) {}
                        @Override public void onStreamText(String partialText) {}
                        @Override public void onFinished(AuraAiAgent.UiMessage res) {
                            if (confirmedSessionId.equals(sessionId)
                                    && confirmedWorkspace.equals(AuraAiWorkspace.getActiveWorkspace(ctx))) {
                                int liveIdx = isRunning ? findMessageIndexById(activeLiveMessageId) : -1;
                                if (liveIdx >= 0 && liveIdx < messages.size()) {
                                    messages.add(liveIdx, res);
                                } else {
                                    messages.add(res);
                                }
                                List<AuraAiAgent.UiMessage> toSave = messages;
                                if (isRunning && !TextUtils.isEmpty(activeLiveMessageId)) {
                                    toSave = new ArrayList<>();
                                    for (AuraAiAgent.UiMessage m : messages) {
                                        if (m != null && !activeLiveMessageId.equals(m.id)) toSave.add(m);
                                    }
                                }
                                AuraAiAgent.saveMessages(ctx, confirmedWorkspace, confirmedSessionId, toSave);
                                if (resolveHostActivity() == null) return;
                                notifyDataSetChanged();
                                scrollToBottom();
                            } else {
                                List<AuraAiAgent.UiMessage> targetList = AuraAiAgent.loadMessages(ctx, confirmedWorkspace, confirmedSessionId);
                                targetList.add(res);
                                AuraAiAgent.saveMessages(ctx, confirmedWorkspace, confirmedSessionId, targetList);
                            }
                        }
                    });
                });
                btnRow.addView(okBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

                TextView cancelBtn = createControlPill(ctx, AuraUiHelper.softGrayBg(), AuraUiHelper.softGrayText());
                cancelBtn.setText("Cancel");
                cancelBtn.setOnClickListener(v -> {
                    int pos = h.getAdapterPosition();
                    if (pos < 0 || pos >= messages.size()) return;
                    msg.pendingActionJson = "";
                    msg.text = msg.text + "\n(Cancelled)";
                    AuraAiAgent.saveMessages(ctx, currentWorkspace, sessionId, messages);
                    notifyItemChanged(pos);
                });
                btnRow.addView(cancelBtn);
                confirmCard.addView(btnRow);
                bubble.addView(confirmCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));
            }

            // Assistant Pill Action Footer: Copy · Translate · Retry · Undo · Speak · Share
            if (!isLiveTurn && !isThinking && !TextUtils.isEmpty(msg.text)) {
                android.widget.HorizontalScrollView footerScroll = new android.widget.HorizontalScrollView(ctx);
                footerScroll.setHorizontalScrollBarEnabled(false);
                footerScroll.setHorizontalFadingEdgeEnabled(true);
                footerScroll.setFadingEdgeLength(AndroidUtilities.dp(22));
                footerScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
                LinearLayout footer = new LinearLayout(ctx);
                footer.setOrientation(LinearLayout.HORIZONTAL);
                footer.setGravity(Gravity.CENTER_VERTICAL);
                footer.setPadding(0, AndroidUtilities.dp(10), 0, 0);

                TextView copyBtn = makeFooterChip(ctx, "Copy");
                copyBtn.setOnClickListener(v -> {
                    AuraWebAppHelper.copyToClipboard(ctx, "Aura AI", shownText);
                    AuraUiHelper.showCopyBulletin(AuraAiChatFragment.this, "Copied response");
                });
                footer.addView(copyBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 4, 0));

                final boolean isTranslating = !TextUtils.isEmpty(msg.id) && translatingIds.contains(msg.id);
                final boolean isShowingTrans = !TextUtils.isEmpty(msg.id)
                        && showingTranslatedIds.contains(msg.id) && translatedReplies.containsKey(msg.id);
                TextView transBtn = makeFooterChip(ctx, isTranslating ? "..." : (isShowingTrans ? "Original" : "Translate"));
                if (isShowingTrans) {
                    transBtn.setTextColor(AuraUiHelper.softBlueText());
                    transBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12f));
                }
                transBtn.setOnClickListener(v -> {
                    if (TextUtils.isEmpty(msg.id) || translatingIds.contains(msg.id)) return;
                    if (showingTranslatedIds.contains(msg.id)) {
                        showingTranslatedIds.remove(msg.id);
                        int p = findMessageIndexById(msg.id);
                        if (p >= 0 && adapter != null) adapter.notifyItemChanged(p);
                        else notifyDataSetChanged();
                        return;
                    }
                    if (translatedReplies.containsKey(msg.id)) {
                        showingTranslatedIds.add(msg.id);
                        int p = findMessageIndexById(msg.id);
                        if (p >= 0 && adapter != null) adapter.notifyItemChanged(p);
                        else notifyDataSetChanged();
                        return;
                    }
                    final String targetLang = AuraTranslator.resolveTargetLanguage(null);
                    final String mid = msg.id;
                    final String reqSessionId = sessionId;
                    final String reqWorkspace = currentWorkspace;
                    translatingIds.add(mid);
                    int pStart = findMessageIndexById(mid);
                    if (pStart >= 0 && adapter != null) adapter.notifyItemChanged(pStart);
                    else notifyDataSetChanged();
                    AuraTranslator.translateOutgoing(msg.text, targetLang, (res, rateLimited) -> {
                        translatingIds.remove(mid);
                        if (isFinished || resolveHostActivity() == null) return;
                        if (!reqSessionId.equals(sessionId) || !reqWorkspace.equals(currentWorkspace)) return;
                        if (!Boolean.TRUE.equals(rateLimited) && !TextUtils.isEmpty(res)) {
                            translatedReplies.put(mid, res.trim());
                            showingTranslatedIds.add(mid);
                            AuraUiHelper.showSuccessBulletin(AuraAiChatFragment.this,
                                    "Translated (" + AuraTranslator.getLanguageDisplayName(targetLang) + ")");
                        } else {
                            AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, Boolean.TRUE.equals(rateLimited)
                                    ? "Translator busy — try again in a moment"
                                    : "Could not translate response");
                        }
                        int pDone = findMessageIndexById(mid);
                        if (pDone >= 0 && adapter != null) adapter.notifyItemChanged(pDone);
                        else notifyDataSetChanged();
                    });
                });
                footer.addView(transBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 4, 0));

                TextView retryBtn = makeFooterChip(ctx, "Retry");
                retryBtn.setOnClickListener(v -> {
                    if (isRunning) {
                        AuraUiHelper.showInfoBulletin(AuraAiChatFragment.this, "Wait for current turn or tap Stop first");
                        return;
                    }
                    int curPos = h.getAdapterPosition();
                    String lastUserText = null;
                    String retryImgPath = null;
                    String retryImgMime = null;
                    int userIdx = -1;
                    for (int k = Math.min(curPos, messages.size() - 1); k >= 0; k--) {
                        AuraAiAgent.UiMessage m = messages.get(k);
                        if ("user".equals(m.role) && (!TextUtils.isEmpty(m.text) || m.hasImage)) {
                            lastUserText = m.text != null ? m.text : "";
                            if (m.hasImage && !TextUtils.isEmpty(m.previewRelPath)) {
                                retryImgPath = m.previewRelPath;
                            }
                            userIdx = k;
                            break;
                        }
                    }
                    if (!TextUtils.isEmpty(lastUserText) || !TextUtils.isEmpty(retryImgPath)) {
                        boolean userHasImage = userIdx >= 0 && messages.get(userIdx).hasImage;
                        String readyImgB64 = null;
                        if (userHasImage) {
                            if (!TextUtils.isEmpty(retryImgPath)) {
                                try {
                                    File imgF = AuraAiWorkspace.resolveSafe(ctx, retryImgPath);
                                    if (imgF != null && imgF.isFile() && imgF.length() <= 6 * 1024 * 1024) {
                                        byte[] raw;
                                        try (java.io.FileInputStream fis = new java.io.FileInputStream(imgF);
                                             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                                            byte[] buf = new byte[8192];
                                            int nRead;
                                            while ((nRead = fis.read(buf)) != -1) bos.write(buf, 0, nRead);
                                            raw = bos.toByteArray();
                                        }
                                        readyImgB64 = android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP);
                                        retryImgMime = retryImgPath.toLowerCase(java.util.Locale.US).endsWith(".png") ? "image/png" : "image/jpeg";
                                    }
                                } catch (Throwable ignore) {}
                            }
                            if (TextUtils.isEmpty(readyImgB64)) {
                                AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Re-attach the image to retry");
                                return;
                            }
                        }
                        if (curPos == messages.size() - 1 && userIdx == curPos - 1) {
                            messages.remove(curPos);
                            messages.remove(userIdx);
                        }
                        if (!TextUtils.isEmpty(readyImgB64)) {
                            sendUserPrompt(ctx, lastUserText, readyImgB64, retryImgMime);
                            return;
                        }
                        sendUserPrompt(ctx, lastUserText, null, null);
                    }
                });
                footer.addView(retryBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 4, 0));

                String lastUndoPath = AuraAiWorkspace.getLastUndoRelPath(ctx);
                int lastDiffPos = -1;
                if (!TextUtils.isEmpty(lastUndoPath)) {
                    for (int k = messages.size() - 1; k >= 0; k--) {
                        AuraAiAgent.UiMessage m = messages.get(k);
                        if ("assistant".equals(m.role) && !TextUtils.isEmpty(m.trace) && m.trace.contains(lastUndoPath)) {
                            lastDiffPos = k;
                            break;
                        }
                    }
                }
                if (lastDiffPos >= 0 && messages.get(lastDiffPos) == msg) {
                    TextView undoBtn = makeFooterChip(ctx, "Undo");
                    undoBtn.setOnClickListener(v -> {
                        String res = AuraAiWorkspace.undoLastEdit(ctx);
                        AuraUiHelper.showInfoBulletin(AuraAiChatFragment.this, res);
                        if (adapter != null) adapter.notifyDataSetChanged();
                    });
                    footer.addView(undoBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 4, 0));
                }

                boolean isThisSpeaking = !TextUtils.isEmpty(msg.id) && msg.id.equals(speakingMessageId) && (aiVoicePlaying || ttsSpeaking);
                TextView ttsBtn = makeFooterChip(ctx, isThisSpeaking ? "Stop" : "Speak");
                if (isThisSpeaking) {
                    ttsBtn.setTextColor(0xFFDC2626);
                }
                ttsBtn.setOnClickListener(v -> speakText(ctx, msg.id, shownText));
                footer.addView(ttsBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 4, 0));

                TextView shareBtn = makeFooterChip(ctx, "Share");
                shareBtn.setOnClickListener(v -> {
                    try {
                        Intent send = new Intent(Intent.ACTION_SEND);
                        if (shownText.length() > 32_000) {
                            File mdFile = new File(ctx.getCacheDir(), "aura_reply_" + System.currentTimeMillis() + ".md");
                            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(mdFile)) {
                                fos.write(shownText.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            }
                            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                                    ctx, org.telegram.messenger.ApplicationLoader.getApplicationId() + ".provider", mdFile);
                            send.setType("text/markdown");
                            send.putExtra(Intent.EXTRA_STREAM, uri);
                            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        } else {
                            send.setType("text/plain");
                            send.putExtra(Intent.EXTRA_TEXT, shownText);
                        }
                        ctx.startActivity(Intent.createChooser(send, "Share AI Response"));
                    } catch (Throwable se) {
                        AuraUiHelper.showErrorBulletin(AuraAiChatFragment.this, "Could not share response");
                    }
                });
                footer.addView(shareBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

                footerScroll.addView(footer, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                bubble.addView(footerScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = AndroidUtilities.dp(6);
            h.root.addView(bubble, lp);
        }

        private TextView makeFooterChip(Context ctx, String text) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            tv.setTypeface(AndroidUtilities.bold());
            tv.setTextColor(AuraUiHelper.softGrayText());
            tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 12f));
            tv.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(6), AndroidUtilities.dp(9), AndroidUtilities.dp(6));
            return tv;
        }

        @Override
        public int getItemCount() {
            return messages.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final LinearLayout root;
            TextView liveStatusTv;
            TextView liveStreamTv;
            Holder(LinearLayout root) {
                super(root);
                this.root = root;
            }
        }
    }

    private static File resolvePreviewImageFile(Context ctx, String relPath) {
        if (ctx == null || TextUtils.isEmpty(relPath)) return null;
        try {
            File f = AuraAiWorkspace.resolveSafe(ctx, relPath);
            if (f.isFile() && isRasterImageRel(f.getName())) {
                return f;
            }
            String low = relPath.toLowerCase(Locale.US);
            if ((low.startsWith("projects/images/") || low.startsWith("projects/charts/") || low.startsWith("projects/qr/"))
                    && low.endsWith(".html")) {
                String stem = relPath.substring(0, relPath.length() - 5);
                for (String ext : new String[]{".png", ".jpg", ".jpeg", ".webp"}) {
                    File sibling = AuraAiWorkspace.resolveSafe(ctx, stem + ext);
                    if (sibling.isFile()) return sibling;
                }
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    private static boolean isRasterImageRel(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String low = name.toLowerCase(Locale.US);
        return low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg")
                || low.endsWith(".webp") || low.endsWith(".gif");
    }

    private static Bitmap decodePreviewThumbnail(File f, int maxPx) {
        if (f == null || !f.isFile() || f.length() > 8_000_000L) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            while ((w / sample) > maxPx || (h / sample) > maxPx) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Throwable ignore) {
            return null;
        }
    }
}
