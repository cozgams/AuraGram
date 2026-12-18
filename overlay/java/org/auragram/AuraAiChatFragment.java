package org.auragram;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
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
import android.os.Environment;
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
import android.widget.TextView;
import android.widget.Toast;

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
import org.telegram.ui.ActionBar.Theme;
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
import java.util.regex.Matcher;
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

    private static final int MENU_SESSIONS = 1;
    private static final int MENU_NEW_CHAT = 2;
    private static final int MENU_STORE = 3;
    private static final int MENU_SETTINGS = 4;
    private static final int RC_VOICE = 9601;
    private static final int RC_ATTACH = 9602;
    private static final int RC_PERM_AUDIO = 9603;
    private static final Pattern CODE_BLOCK_RE = Pattern.compile("```(?:[a-zA-Z0-9_-]+)?\\n([\\s\\S]*?)```");
    private static final java.util.concurrent.ExecutorService ATTACH_EXEC = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.ExecutorService TTS_EXEC = Executors.newSingleThreadExecutor();
    private static final LruCache<String, Bitmap> PREVIEW_THUMB_CACHE = new LruCache<>(16);

    private final boolean hasMainTabs;
    private MainTabsActivity parentTabsActivity;
    private String initialPrompt;

    private String currentWorkspace = AuraAiWorkspace.DEFAULT_WORKSPACE;
    private String sessionId;
    private final List<AuraAiAgent.UiMessage> messages = new ArrayList<>();
    private ChatAdapter adapter;
    private RecyclerView recyclerView;
    private LinearLayout emptyStateView;
    private TextView emptyModelBadge;
    private TextView statusStrip;
    private TextView workspacePill;
    private TextView modePill;
    private TextView attachChip;
    private TextView scrollBottomBtn;
    private LinearLayout inputDock;
    private LinearLayout composerPill;
    private EditText inputBox;
    private ImageView micBtn;
    private ImageView sendBtn;

    private MediaRecorder voiceRecorder = null;
    private volatile boolean voiceRecording = false;
    private File activeMicFile = null;

    private String pendingImageBase64 = null;
    private String pendingImageMime = null;
    private String pendingFileText = null;
    private String pendingAttachLabel = null;

    private AtomicBoolean activeCancelToken = null;
    private boolean isRunning = false;
    private volatile boolean ttsReady = false;
    private volatile boolean ttsSpeaking = false;
    private volatile boolean aiVoicePlaying = false;
    private final AtomicLong voiceGen = new AtomicLong(0L);
    private volatile File activeVoiceTempFile = null;
    private volatile String speakingMessageId = null;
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
    private int lastKeypadHeight = 0;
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
    }

    public void setParentTabsActivity(MainTabsActivity parent) {
        this.parentTabsActivity = parent;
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
        if (host == null) return;
        Bundle b = new Bundle();
        b.putBoolean("hasMainTabs", false);
        b.putString("initialPrompt", prompt);
        host.presentFragment(new AuraAiChatFragment(b));
    }

    @Override
    public View createView(Context context) {
        AuraConfig.load(context);
        sessionId = AuraAiAgent.getActiveSessionId(context);

        actionBar.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        actionBar.setTitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        actionBar.setSubtitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        actionBar.setItemsColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), false);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle("Aura AI");
        actionBar.setSubtitle(AuraAiKeyRouter.getActiveSummary(context));
        if (!hasMainTabs) {
            actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        }

        org.telegram.ui.ActionBar.ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_SESSIONS, R.drawable.msg_folders);
        menu.addItem(MENU_NEW_CHAT, R.drawable.msg_edit);
        menu.addItem(MENU_STORE, R.drawable.aura_ic_store);
        menu.addItem(MENU_SETTINGS, R.drawable.msg_settings);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_SESSIONS) {
                    showSessionsDialog(context);
                } else if (id == MENU_NEW_CHAT) {
                    cancelActiveTurnIfAny(context);
                    sessionId = AuraAiAgent.createNewSession(context);
                    reloadSession(context);
                    Toast.makeText(context, "New chat started", Toast.LENGTH_SHORT).show();
                } else if (id == MENU_STORE) {
                    openSubFragment(new AuraAiStoreActivity());
                } else if (id == MENU_SETTINGS) {
                    openSubFragment(new AuraAiSettingsActivity());
                }
            }
        });

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(AuraUiHelper.pageBg());
        // Reserve exact clearance below Telegram's ActionBar when hosted inside MainTabsActivity ViewPager
        if (hasMainTabs) {
            int topInset = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight();
            root.setPadding(0, topInset, 0, 0);
        }

        // Compact Antigravity/OpenCode Top Control Bar: Workspace Selector + Unified 6-in-1 Mode Selector
        LinearLayout controlBar = new LinearLayout(context);
        controlBar.setOrientation(LinearLayout.HORIZONTAL);
        controlBar.setGravity(Gravity.CENTER_VERTICAL);
        controlBar.setBackgroundColor(AuraUiHelper.cardBg());
        controlBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(7), AndroidUtilities.dp(12), AndroidUtilities.dp(9));

        workspacePill = createControlPill(context, AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), AuraUiHelper.textPrimary());
        workspacePill.setMaxWidth(AndroidUtilities.dp(135));
        workspacePill.setEllipsize(TextUtils.TruncateAt.END);
        workspacePill.setOnClickListener(v -> showWorkspacePicker(context));
        controlBar.addView(workspacePill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        int softBlueStroke = AuraUiHelper.isDarkSurface() ? 0xFF284B73 : 0xFFBFDBFE;
        modePill = createControlPill(context, AuraUiHelper.softBlueBg(), softBlueStroke, AuraUiHelper.softBlueText());
        modePill.setOnClickListener(v -> showModePicker(context));
        controlBar.addView(modePill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        View spacer = new View(context);
        controlBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView projectsBtn = createControlPill(context, AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), AuraUiHelper.accentBlue());
        projectsBtn.setText("Preview");
        projectsBtn.setOnClickListener(v -> showProjectsPicker(context));
        controlBar.addView(projectsBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        root.addView(controlBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Hairline divider
        View div = new View(context);
        div.setBackgroundColor(AuraUiHelper.dividerCol());
        root.addView(div, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        // Live Agent Status Strip (shown only while thinking/running tools)
        statusStrip = new TextView(context);
        statusStrip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        statusStrip.setTypeface(AndroidUtilities.bold());
        statusStrip.setTextColor(AuraUiHelper.softBlueText());
        statusStrip.setBackgroundColor(AuraUiHelper.softBlueBg());
        statusStrip.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(7), AndroidUtilities.dp(14), AndroidUtilities.dp(7));
        statusStrip.setVisibility(View.GONE);
        root.addView(statusStrip, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Main Messages Area (Recycling RecyclerView for 60 FPS on 4 GB RAM)
        FrameLayout listWrap = new FrameLayout(context);
        recyclerView = new RecyclerView(context);
        LinearLayoutManager lm = new LinearLayoutManager(context);
        lm.setStackFromEnd(true);
        recyclerView.setLayoutManager(lm);
        recyclerView.setItemAnimator(null);
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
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

        scrollBottomBtn = new TextView(context);
        scrollBottomBtn.setText("\u2193");
        scrollBottomBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        scrollBottomBtn.setTypeface(AndroidUtilities.bold());
        scrollBottomBtn.setTextColor(AuraUiHelper.textPrimary());
        scrollBottomBtn.setGravity(Gravity.CENTER);
        GradientDrawable sbBg = new GradientDrawable();
        sbBg.setShape(GradientDrawable.OVAL);
        sbBg.setColor(AuraUiHelper.cardBg());
        sbBg.setStroke(AndroidUtilities.dp(1), AuraUiHelper.cardBorder());
        scrollBottomBtn.setBackground(sbBg);
        scrollBottomBtn.setElevation(AndroidUtilities.dp(3));
        scrollBottomBtn.setVisibility(View.GONE);
        scrollBottomBtn.setOnClickListener(v -> {
            if (!messages.isEmpty()) {
                recyclerView.smoothScrollToPosition(messages.size() - 1);
            }
        });
        listWrap.addView(scrollBottomBtn, LayoutHelper.createFrame(38, 38, Gravity.BOTTOM | Gravity.RIGHT, 0, 0, 14, 14));

        // Clean flagship empty-state hero (ZERO quick-action chips!)
        emptyStateView = new LinearLayout(context);
        emptyStateView.setOrientation(LinearLayout.VERTICAL);
        emptyStateView.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyStateView.setPadding(AndroidUtilities.dp(28), AndroidUtilities.dp(20), AndroidUtilities.dp(28), AndroidUtilities.dp(20));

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
        emptyStateView.addView(emblemCard, LayoutHelper.createLinear(60, 60, Gravity.CENTER_HORIZONTAL));

        TextView heroTitle = new TextView(context);
        heroTitle.setText("Aura AI");
        heroTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        heroTitle.setTypeface(AndroidUtilities.bold());
        heroTitle.setTextColor(AuraUiHelper.textPrimary());
        heroTitle.setGravity(Gravity.CENTER);
        heroTitle.setPadding(0, AndroidUtilities.dp(14), 0, 0);
        emptyStateView.addView(heroTitle, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        emptyModelBadge = createControlPill(context, AuraUiHelper.softBlueBg(), softBlueStroke, AuraUiHelper.softBlueText());
        emptyModelBadge.setOnClickListener(v -> openSubFragment(new AuraAiKeysActivity()));
        emptyStateView.addView(emptyModelBadge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));

        TextView heroSub = new TextView(context);
        heroSub.setText("Ask naturally, build Mini Apps, or manage Telegram.\nType /help for workspace and context tools.");
        heroSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        heroSub.setTextColor(AuraUiHelper.textSecondary());
        heroSub.setLineSpacing(AndroidUtilities.dp(3), 1.08f);
        heroSub.setGravity(Gravity.CENTER);
        heroSub.setPadding(0, AndroidUtilities.dp(10), 0, 0);
        emptyStateView.addView(heroSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        listWrap.addView(emptyStateView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

        root.addView(listWrap, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Input Dock (polished rounded pill composer; auto-adjusts above floating tabs or keyboard!)
        inputDock = new LinearLayout(context);
        inputDock.setOrientation(LinearLayout.VERTICAL);
        inputDock.setBackgroundColor(AuraUiHelper.cardBg());

        View dockTopDiv = new View(context);
        dockTopDiv.setBackgroundColor(AuraUiHelper.dividerCol());
        inputDock.addView(dockTopDiv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        // Attachment chip (hidden unless photo/file attached)
        attachChip = new TextView(context);
        attachChip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        attachChip.setTextColor(AuraUiHelper.softBlueText());
        attachChip.setBackgroundColor(AuraUiHelper.softBlueBg());
        attachChip.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), AndroidUtilities.dp(6));
        attachChip.setVisibility(View.GONE);
        attachChip.setOnClickListener(v -> clearAttachment());
        inputDock.addView(attachChip, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        composerPill = new LinearLayout(context);
        composerPill.setOrientation(LinearLayout.HORIZONTAL);
        composerPill.setGravity(Gravity.BOTTOM);
        composerPill.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(6), AndroidUtilities.dp(6), AndroidUtilities.dp(6));
        composerPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 24));

        // Smart '+' Context Picker (Attach Photo/File, Last Mini App URL, Mini App Hub, Workspace File, Providers)
        ImageView attachBtn = new ImageView(context);
        attachBtn.setImageResource(R.drawable.msg_add);
        attachBtn.setColorFilter(AuraUiHelper.textSecondary());
        attachBtn.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7));
        attachBtn.setOnClickListener(v -> showSmartContextMenu(context, v));
        composerPill.addView(attachBtn, LayoutHelper.createLinear(36, 36, Gravity.BOTTOM));

        // Borderless clean text input inside rounded composer pill
        inputBox = new EditText(context);
        inputBox.setHint("Ask Aura AI...");
        inputBox.setHintTextColor(AuraUiHelper.textSecondary());
        inputBox.setTextColor(AuraUiHelper.textPrimary());
        inputBox.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        inputBox.setMaxLines(4);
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
        micBtn.setColorFilter(AuraUiHelper.textSecondary());
        micBtn.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7));
        micBtn.setOnClickListener(v -> {
            if (voiceRecording) {
                stopAndTranscribeMic(context);
            } else {
                startVoiceInput(context);
            }
        });
        micBtn.setOnLongClickListener(v -> {
            toggleWhisperMicRecording(context);
            return true;
        });
        composerPill.addView(micBtn, LayoutHelper.createLinear(36, 36, Gravity.BOTTOM, 2, 0, 2, 0));

        // Send / Stop circular button
        sendBtn = new ImageView(context);
        sendBtn.setImageResource(R.drawable.aura_ic_send);
        sendBtn.setColorFilter(0xFFFFFFFF);
        sendBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));
        sendBtn.setOnClickListener(v -> onSendOrStopClicked(context));
        composerPill.addView(sendBtn, LayoutHelper.createLinear(36, 36, Gravity.BOTTOM, 2, 0, 2, 0));

        inputDock.addView(composerPill, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 10, 8, 10, 8));
        root.addView(inputDock, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        applyBottomDockPadding(false, 0);
        refreshTopBarState(context);
        reloadSession(context);
        updateSendButtonState();

        // Smooth keyboard detection -> lifts input bar cleanly above soft keyboard & hides bottom glass tabs while typing!
        keyboardListener = () -> {
            Rect r = new Rect();
            root.getWindowVisibleDisplayFrame(r);
            int screenH = root.getRootView().getHeight();
            int keypadH = Math.max(0, screenH - r.bottom);
            boolean open = keypadH > AndroidUtilities.dp(140);
            if (open != keyboardVisible || (open && keypadH != lastKeypadHeight)) {
                keyboardVisible = open;
                lastKeypadHeight = open ? keypadH : 0;
                applyBottomDockPadding(open, lastKeypadHeight);
                if (hasMainTabs && parentTabsActivity != null) {
                    parentTabsActivity.setTabsVisibleByTab(!open);
                }
                if (open) scrollToBottom();
            }
        };
        root.getViewTreeObserver().addOnGlobalLayoutListener(keyboardListener);

        fragmentView = root;
        if (!TextUtils.isEmpty(initialPrompt)) {
            final String p = initialPrompt;
            initialPrompt = null;
            AndroidUtilities.runOnUIThread(() -> {
                if (inputBox != null) {
                    inputBox.setText(p);
                    inputBox.setSelection(p.length());
                }
            }, 200);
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
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(AndroidUtilities.dp(14));
        if (strokeColor != 0) {
            bg.setStroke(AndroidUtilities.dp(1), strokeColor);
        }
        tv.setBackground(bg);
        tv.setPadding(AndroidUtilities.dp(11), AndroidUtilities.dp(5), AndroidUtilities.dp(11), AndroidUtilities.dp(5));
        tv.setSingleLine(true);
        return tv;
    }

    private void applyBottomDockPadding(boolean kbOpen, int keypadH) {
        if (inputDock == null) return;
        int navH = AndroidUtilities.navigationBarHeight;
        int extraBottom;
        if (kbOpen) {
            extraBottom = Math.max(navH, keypadH);
        } else if (hasMainTabs) {
            extraBottom = navH + AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT + DialogsActivity.MAIN_TABS_MARGIN + 12);
        } else {
            extraBottom = navH;
        }
        inputDock.setPadding(0, 0, 0, extraBottom);
    }

    private void refreshTopBarState(Context ctx) {
        if (ctx == null) return;
        String summary = AuraAiKeyRouter.getActiveSummary(ctx);
        if (actionBar != null) {
            actionBar.setSubtitle(summary);
        }
        if (emptyModelBadge != null) {
            emptyModelBadge.setText(summary + " \u203A");
        }
        if (workspacePill != null) {
            workspacePill.setText(AuraAiWorkspace.getActiveWorkspace(ctx) + " \u25BE");
        }
        if (modePill != null) {
            modePill.setText(AuraAiAgent.MODE_NAMES[AuraAiAgent.getMode(ctx)] + " \u25BE");
        }
    }

    private void reloadSession(Context ctx) {
        currentWorkspace = AuraAiWorkspace.getActiveWorkspace(ctx);
        if (TextUtils.isEmpty(sessionId)) {
            sessionId = AuraAiAgent.getActiveSessionId(ctx);
        }
        messages.clear();
        messages.addAll(AuraAiAgent.loadMessages(ctx, currentWorkspace, sessionId));
        if (adapter != null) adapter.notifyDataSetChanged();
        if (emptyStateView != null) emptyStateView.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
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
        } else {
            boolean hasText = (inputBox != null && !TextUtils.isEmpty(inputBox.getText().toString().trim())) || pendingImageBase64 != null || pendingFileText != null;
            int offCol = AuraUiHelper.isDarkSurface() ? 0xFF334155 : 0xFFCBD5E1;
            bg.setColor(hasText ? AuraUiHelper.accentBlue() : offCol);
        }
        sendBtn.setBackground(bg);
    }

    private void cancelActiveTurnIfAny(Context ctx) {
        activeTurnId++;
        if (activeCancelToken != null) {
            activeCancelToken.set(true);
            activeCancelToken = null;
        }
        isRunning = false;
        if (statusStrip != null) statusStrip.setVisibility(View.GONE);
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
        if (isRunning) {
            cancelActiveTurnIfAny(ctx);
        }
        AuraAiAgent.UiMessage userMsg = new AuraAiAgent.UiMessage();
        userMsg.role = "user";
        userMsg.text = text;
        userMsg.hasImage = !TextUtils.isEmpty(imgB64);
        final String turnWorkspace = AuraAiWorkspace.getActiveWorkspace(ctx);
        messages.add(userMsg);
        AuraAiAgent.saveMessages(ctx, turnWorkspace, sessionId, messages);

        // Placeholder assistant bubble for live streaming
        AuraAiAgent.UiMessage streaming = new AuraAiAgent.UiMessage();
        streaming.role = "assistant";
        streaming.text = "...";
        messages.add(streaming);
        final int replyIdx = messages.size() - 1;

        if (emptyStateView != null) emptyStateView.setVisibility(View.GONE);
        adapter.notifyDataSetChanged();
        scrollToBottom();

        isRunning = true;
        updateSendButtonState();
        statusStrip.setText("Thinking...");
        statusStrip.setVisibility(View.VISIBLE);

        final String turnSessionId = sessionId;
        final String trimmedCmd = text != null ? text.trim() : "";
        final boolean isClearCmd = trimmedCmd.equalsIgnoreCase("/clear") || trimmedCmd.equalsIgnoreCase("/new") || trimmedCmd.equalsIgnoreCase("/reset");
        final long thisTurnId = ++activeTurnId;
        lastStreamUiMs = 0L;
        activeCancelToken = AuraAiAgent.runTurnAsync(ctx, UserConfig.selectedAccount, turnSessionId, text, imgB64, imgMime, new AuraAiAgent.RunCallback() {
            @Override
            public void onStatus(String status) {
                if (thisTurnId != activeTurnId || getParentActivity() == null || !turnSessionId.equals(sessionId)) return;
                if (statusStrip != null) {
                    statusStrip.setText(status);
                    statusStrip.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onStreamText(String partialText) {
                if (!isRunning || thisTurnId != activeTurnId || getParentActivity() == null || !turnSessionId.equals(sessionId)) return;
                if (replyIdx < messages.size()) {
                    messages.get(replyIdx).text = partialText;
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastStreamUiMs >= 140L) {
                        lastStreamUiMs = now;
                        adapter.notifyItemChanged(replyIdx);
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
                // Sync with disk in case Auto-Compress, /compact, /fork, or /clear rewrote session history during this run!
                List<AuraAiAgent.UiMessage> onDisk = AuraAiAgent.loadMessages(ctx, turnWorkspace, turnSessionId);
                boolean wasCompressed = !onDisk.isEmpty() && onDisk.get(0).text != null
                        && onDisk.get(0).text.startsWith("[Compressed Context Checkpoint")
                        && onDisk.size() < messages.size();
                boolean wasCleared = isClearCmd || (onDisk.isEmpty() && messages.size() > 2);
                if (wasCleared) {
                    messages.clear();
                    messages.add(reply);
                } else if (wasCompressed) {
                    messages.clear();
                    messages.addAll(onDisk);
                    messages.add(reply);
                } else if (replyIdx < messages.size()) {
                    messages.set(replyIdx, reply);
                } else {
                    messages.add(reply);
                }
                String saveTargetSid = turnSessionId;
                String postSid = AuraAiAgent.getActiveSessionId(ctx);
                if (!TextUtils.isEmpty(postSid) && !postSid.equals(sessionId) && trimmedCmd.equalsIgnoreCase("/fork")) {
                    sessionId = postSid;
                    saveTargetSid = postSid;
                    messages.clear();
                    messages.addAll(AuraAiAgent.loadMessages(ctx, turnWorkspace, postSid));
                    messages.add(reply);
                }
                AuraAiAgent.saveMessages(ctx, turnWorkspace, saveTargetSid, messages);
                if (getParentActivity() == null) {
                    return;
                }
                if (statusStrip != null) statusStrip.setVisibility(View.GONE);
                if (emptyStateView != null) emptyStateView.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
                if (adapter != null) adapter.notifyDataSetChanged();
                scrollToBottom();
                updateSendButtonState();
                refreshTopBarState(ctx);
            }
        });
    }

    // ---- Pickers & Dialogs ----
    private void showModePicker(Context ctx) {
        String[] items = new String[AuraAiAgent.MODE_NAMES.length];
        int cur = AuraAiAgent.getMode(ctx);
        for (int i = 0; i < items.length; i++) {
            items[i] = (i == cur ? "● " : "   ") + AuraAiAgent.MODE_NAMES[i] + " — " + AuraAiAgent.MODE_DESCRIPTIONS[i];
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Aura AI Mode");
        b.setItems(items, (d, which) -> {
            AuraAiAgent.setMode(ctx, which);
            refreshTopBarState(ctx);
        });
        showDialog(b.create());
    }

    private void showWorkspacePicker(Context ctx) {
        List<String> workspaces = AuraAiWorkspace.listWorkspaces(ctx);
        String active = AuraAiWorkspace.getActiveWorkspace(ctx);
        String[] labels = new String[workspaces.size() + 1];
        for (int i = 0; i < workspaces.size(); i++) {
            String w = workspaces.get(i);
            labels[i] = (w.equals(active) ? "● " : "   ") + w;
        }
        labels[workspaces.size()] = "+ Create New Project Workspace";

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Project Workspaces");
        b.setItems(labels, (d, which) -> {
            if (which == workspaces.size()) {
                promptCreateWorkspace(ctx);
            } else {
                cancelActiveTurnIfAny(ctx);
                AuraAiWorkspace.setActiveWorkspace(ctx, workspaces.get(which));
                sessionId = AuraAiAgent.getActiveSessionId(ctx);
                refreshTopBarState(ctx);
                reloadSession(ctx);
            }
        });
        showDialog(b.create());
    }

    private void promptCreateWorkspace(Context ctx) {
        EditText et = AuraUiHelper.createStyledInput(ctx, "e.g. crypto-miniapp, portfolio-site", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New Project Workspace");
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Create", (d, w) -> {
            String name = et.getText().toString().trim();
            if (!name.isEmpty()) {
                cancelActiveTurnIfAny(ctx);
                AuraAiWorkspace.setActiveWorkspace(ctx, name);
                sessionId = AuraAiAgent.getActiveSessionId(ctx);
                refreshTopBarState(ctx);
                reloadSession(ctx);
            }
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showProjectsPicker(Context ctx) {
        List<File> projs = AuraAiWorkspace.listProjects(ctx);
        if (projs.isEmpty()) {
            Toast.makeText(ctx, "No Mini App or web projects yet. Ask Aura AI to build one!", Toast.LENGTH_LONG).show();
            return;
        }
        String[] names = new String[projs.size()];
        for (int i = 0; i < projs.size(); i++) names[i] = projs.get(i).getName();
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Open in Live Preview Studio");
        b.setItems(names, (d, which) -> {
            File f = projs.get(which);
            String rel = f.isDirectory() ? ("projects/" + f.getName() + "/index.html") : ("projects/" + f.getName());
            openSubFragment(new AuraPreviewActivity(rel, fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)));
        });
        showDialog(b.create());
    }

    private void showSessionsDialog(Context ctx) {
        List<AuraAiAgent.SessionInfo> sessions = AuraAiAgent.listSessions(ctx);
        String[] items = new String[sessions.size() + 4];
        for (int i = 0; i < sessions.size(); i++) {
            AuraAiAgent.SessionInfo s = sessions.get(i);
            items[i] = (s.id.equals(sessionId) ? "● " : "   ") + s.title + " (" + s.messageCount + ")";
        }
        int estTok = AuraAiAgent.estimateSessionTokens(ctx, sessionId);
        items[sessions.size()] = "Compress Context Now (/compact)";
        items[sessions.size() + 1] = "Fork Current Session (/fork)";
        items[sessions.size() + 2] = "Export Current Chat (.md)";
        items[sessions.size() + 3] = "Clear Current Chat";

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Sessions (" + AuraAiWorkspace.getActiveWorkspace(ctx) + " · ~" + estTok + " tok)");
        b.setItems(items, (d, which) -> {
            if (which < sessions.size()) {
                cancelActiveTurnIfAny(ctx);
                sessionId = sessions.get(which).id;
                AuraAiAgent.switchSession(ctx, sessionId);
                reloadSession(ctx);
            } else if (which == sessions.size()) {
                sendUserPrompt(ctx, "/compact", null, null);
            } else if (which == sessions.size() + 1) {
                cancelActiveTurnIfAny(ctx);
                sessionId = AuraAiAgent.forkSession(ctx, sessionId);
                reloadSession(ctx);
                Toast.makeText(ctx, "Forked chat into a new session branch", Toast.LENGTH_SHORT).show();
            } else if (which == sessions.size() + 2) {
                exportChatMarkdown(ctx);
            } else {
                cancelActiveTurnIfAny(ctx);
                AuraAiAgent.clearSession(ctx, sessionId);
                reloadSession(ctx);
            }
        });
        showDialog(b.create());
    }

    private void exportChatMarkdown(Context ctx) {
        try {
            StringBuilder md = new StringBuilder("# Aura AI Chat (" + AuraAiWorkspace.getActiveWorkspace(ctx) + ")\n\n");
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
                Toast.makeText(ctx, "Exported to " + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
            }
        } catch (Throwable e) {
            Toast.makeText(ctx, "Export failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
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
        Activity act = getParentActivity();
        if (act == null && parentTabsActivity != null) act = parentTabsActivity.getParentActivity();
        if (act == null || ctx == null) return;
        if (Build.VERSION.SDK_INT >= 23 && act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            try {
                act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, RC_PERM_AUDIO);
            } catch (Throwable ignore) {
            }
            Toast.makeText(act, "Grant Microphone permission to record voice", Toast.LENGTH_LONG).show();
            return;
        }
        startWhisperRecordingWithPermission(ctx);
    }

    private void startWhisperRecordingWithPermission(Context ctx) {
        Activity act = getParentActivity();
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
                        if (getParentActivity() != null && voiceRecording) {
                            stopAndTranscribeMic(getParentActivity());
                        }
                    });
                }
            });
            mr.prepare();
            mr.start();
            voiceRecorder = mr;
            activeMicFile = f;
            voiceRecording = true;
            if (micBtn != null) micBtn.setColorFilter(0xFFDC2626);
            Toast.makeText(act, "Recording voice... tap Mic to transcribe (Free Whisper)", Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            try { mr.release(); } catch (Throwable ignore) {}
            deleteFileQuietly(f);
            voiceRecorder = null;
            activeMicFile = null;
            voiceRecording = false;
            if (micBtn != null) micBtn.setColorFilter(AuraUiHelper.textSecondary());
            Toast.makeText(act, "Microphone unavailable: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void stopAndTranscribeMic(Context ctx) {
        MediaRecorder mr = voiceRecorder;
        voiceRecorder = null;
        voiceRecording = false;
        File f = activeMicFile;
        activeMicFile = null;
        if (micBtn != null) micBtn.setColorFilter(AuraUiHelper.textSecondary());
        if (mr != null) {
            try { mr.stop(); } catch (Throwable ignore) {}
            try { mr.release(); } catch (Throwable ignore) {}
        }
        if (f == null || !f.exists() || f.length() < 256) {
            deleteFileQuietly(f);
            if (ctx != null) Toast.makeText(ctx, "Voice recording too short", Toast.LENGTH_SHORT).show();
            return;
        }
        final Context appCtx = (ctx != null ? ctx : ApplicationLoader.applicationContext).getApplicationContext();
        Toast.makeText(ctx != null ? ctx : appCtx, "Transcribing with Free Whisper AI...", Toast.LENGTH_SHORT).show();
        ATTACH_EXEC.execute(() -> {
            String out;
            try {
                out = AuraAiKeyRouter.transcribeAudioFile(appCtx, f, "");
            } finally {
                deleteFileQuietly(f);
            }
            AndroidUtilities.runOnUIThread(() -> {
                Activity act = getParentActivity();
                if (act == null || isFinished) return;
                if (TextUtils.isEmpty(out) || out.startsWith("ERROR:")) {
                    Toast.makeText(act, TextUtils.isEmpty(out) ? "Could not transcribe audio" : out, Toast.LENGTH_LONG).show();
                    return;
                }
                String clean = out.replaceFirst("^\\[[^\\]]+\\]\\s*", "").trim();
                if (!clean.isEmpty() && inputBox != null) {
                    String cur = inputBox.getText().toString();
                    inputBox.setText((cur.isEmpty() ? "" : (cur + " ")) + clean);
                    inputBox.setSelection(inputBox.getText().length());
                }
            });
        });
    }

    private void stopMicRecordingQuietly() {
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
        if (requestCode == RC_PERM_AUDIO && grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED && act != null) {
            startWhisperRecordingWithPermission(act);
        }
    }

    private void showSmartContextMenu(Context ctx, View anchor) {
        org.telegram.ui.Components.ItemOptions o = org.telegram.ui.Components.ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_add, "Attach Photo or File", this::openAttachPicker);
        o.add(R.drawable.msg_link2, "Insert Last Mini App URL", () -> {
            String u = AuraWebAppHelper.getLastCapturedUrl();
            if (TextUtils.isEmpty(u)) {
                Toast.makeText(ctx, "No Mini App opened in this session yet", Toast.LENGTH_SHORT).show();
            } else if (inputBox != null) {
                String cur = inputBox.getText().toString();
                inputBox.setText((cur.isEmpty() ? "" : cur + "\n") + u);
                inputBox.setSelection(inputBox.getText().length());
            }
        });
        o.add(R.drawable.aura_ic_preview, "Mini App Hub & Bookmarks", () -> openSubFragment(new AuraMiniAppsActivity()));
        o.add(R.drawable.msg_folders, "Mention Workspace File (@file)", () -> showMentionFilePicker(ctx));
        o.add(R.drawable.aura_ic_sync, "Compress Context (/compact)", () -> sendUserPrompt(ctx, "/compact", null, null));
        o.add(R.drawable.msg_folders, "Browse Workspace Files", () -> openSubFragment(new AuraWorkspaceBrowserActivity()));
        o.add(R.drawable.msg_share, "Export Chat (.md)", () -> exportChatMarkdown(ctx));
        o.add(R.drawable.aura_ic_key, "Providers & API Keys", () -> openSubFragment(new AuraAiKeysActivity()));
        o.add(R.drawable.aura_ic_remote, "Remote AI Control (MCP)", () -> openSubFragment(new AuraRemoteControlActivity()));
        o.setGravity(Gravity.LEFT).show();
    }

    private void showMentionFilePicker(Context ctx) {
        List<String> rels = new ArrayList<>();
        collectWorkspaceFiles(AuraAiWorkspace.getRoot(ctx), "", rels);
        if (rels.isEmpty()) {
            Toast.makeText(ctx, "No workspace files yet", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] arr = rels.toArray(new String[0]);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Insert @file Context Mention");
        b.setItems(arr, (d, which) -> {
            if (inputBox != null) {
                String cur = inputBox.getText().toString();
                String mention = "@" + arr[which] + " ";
                inputBox.setText((cur.isEmpty() || cur.endsWith(" ")) ? (cur + mention) : (cur + " " + mention));
                inputBox.setSelection(inputBox.getText().length());
            }
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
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
                out.add(rel);
                if (out.size() >= 30) return;
            }
        }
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
            if (getParentActivity() != null) {
                Toast.makeText(getParentActivity(), "File picker unavailable", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void clearAttachment() {
        pendingImageBase64 = null;
        pendingImageMime = null;
        pendingFileText = null;
        pendingAttachLabel = null;
        if (attachChip != null) attachChip.setVisibility(View.GONE);
        updateSendButtonState();
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        Context ctx = getParentActivity();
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
                                    if (getParentActivity() != null) {
                                        Toast.makeText(getParentActivity(), "Unable to open selected image", Toast.LENGTH_SHORT).show();
                                    }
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
                                    if (getParentActivity() != null) {
                                        Toast.makeText(getParentActivity(), "Unable to open selected image", Toast.LENGTH_SHORT).show();
                                    }
                                });
                                return;
                            }
                            BitmapFactory.Options opts = new BitmapFactory.Options();
                            opts.inSampleSize = sample;
                            opts.inPreferredConfig = Bitmap.Config.RGB_565;
                            bmp = BitmapFactory.decodeStream(isDecode, null, opts);
                        }
                        if (bmp == null) {
                            AndroidUtilities.runOnUIThread(() -> {
                                if (getParentActivity() != null) {
                                    Toast.makeText(getParentActivity(), "Could not decode image format", Toast.LENGTH_SHORT).show();
                                }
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
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        scaled.compress(Bitmap.CompressFormat.JPEG, 82, bos);
                        scaled.recycle();
                        String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                        AndroidUtilities.runOnUIThread(() -> {
                            if (getParentActivity() == null || attachChip == null) return;
                            pendingImageBase64 = b64;
                            pendingImageMime = "image/jpeg";
                            pendingFileText = null;
                            pendingAttachLabel = "Image (" + reportW + "x" + reportH + ")";
                            attachChip.setText(pendingAttachLabel + " · Tap to remove");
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
                                if (getParentActivity() != null) {
                                    Toast.makeText(getParentActivity(), "Document exceeds 4.5 MB limit", Toast.LENGTH_LONG).show();
                                }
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
                                    if (getParentActivity() != null) {
                                        Toast.makeText(getParentActivity(), "Document exceeds 4.5 MB limit", Toast.LENGTH_LONG).show();
                                    }
                                });
                                return;
                            }
                            final String rawContent;
                            final String chipText;
                            if (isOfficeOrPdf) {
                                AndroidUtilities.runOnUIThread(() -> {
                                    if (getParentActivity() != null) {
                                        Toast.makeText(getParentActivity(), "Reading " + fileName + "...", Toast.LENGTH_SHORT).show();
                                    }
                                });
                                rawContent = AuraAiKeyRouter.extractDocumentMarkdownSync(appCtx, fileName, bos.toByteArray(), mime);
                                if (rawContent.startsWith("ERROR:")) {
                                    AndroidUtilities.runOnUIThread(() -> {
                                        if (getParentActivity() != null) {
                                            Toast.makeText(getParentActivity(), rawContent, Toast.LENGTH_LONG).show();
                                        }
                                    });
                                    return;
                                }
                                chipText = "Doc: " + fileName + " (Markdown) · Tap to remove";
                            } else {
                                String s = bos.toString("UTF-8");
                                rawContent = total > maxRead ? (s + "\n... [file truncated at 32 KB]") : s;
                                chipText = "File attached: " + fileName + " · Tap to remove";
                            }
                            final String content = rawContent.length() > 24_000
                                    ? (rawContent.substring(0, 24_000) + "\n... [truncated to 24,000 chars]")
                                    : rawContent;
                            AndroidUtilities.runOnUIThread(() -> {
                                if (getParentActivity() == null || attachChip == null) return;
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
                        if (getParentActivity() != null) {
                            Toast.makeText(getParentActivity(), "Attach failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
        }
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

    private void abandonSpeechAudioFocus() {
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
    }

    private void speakText(Context ctx, String msgId, String text) {
        boolean wasSpeaking = (tts != null && ttsSpeaking) || aiVoicePlaying;
        String prevId = speakingMessageId;
        if (wasSpeaking && (prevId == null || prevId.equals(msgId))) {
            stopAudioPlayback();
            Toast.makeText(ctx, "Stopped speaking", Toast.LENGTH_SHORT).show();
            return;
        }
        if (wasSpeaking) {
            stopAudioPlayback();
        }
        if (TextUtils.isEmpty(text)) return;
        final String clean = text.length() > 1500 ? text.substring(0, 1500) : text;
        final Context appCtx = ctx.getApplicationContext();
        final long gen = voiceGen.incrementAndGet();
        aiVoicePlaying = true;
        speakingMessageId = msgId;
        if (adapter != null) adapter.notifyDataSetChanged();
        Toast.makeText(ctx, "Synthesizing AI voice...", Toast.LENGTH_SHORT).show();
        TTS_EXEC.execute(() -> {
            byte[] mp3 = AuraAiKeyRouter.synthesizeSpeechSync(appCtx, clean, "en");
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
                        if (gen != voiceGen.get() || !aiVoicePlaying || isFinished || getParentActivity() == null) {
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
                                if (gen != voiceGen.get() || !aiVoicePlaying || isFinished || getParentActivity() == null) {
                                    if (aiVoicePlayer == p) aiVoicePlayer = null;
                                    try { p.release(); } catch (Throwable ignore) {}
                                    deleteActiveVoiceTempFile();
                                    return;
                                }
                                requestSpeechAudioFocus(appCtx);
                                try {
                                    p.start();
                                } catch (Throwable startErr) {
                                    if (aiVoicePlayer == p) aiVoicePlayer = null;
                                    try { p.release(); } catch (Throwable ignore) {}
                                    deleteActiveVoiceTempFile();
                                    aiVoicePlaying = false;
                                    speakViaSystemTts(appCtx, clean, gen, msgId);
                                }
                            });
                            mp.setOnCompletionListener(p -> {
                                if (gen == voiceGen.get()) {
                                    aiVoicePlaying = false;
                                    if (msgId != null && msgId.equals(speakingMessageId)) {
                                        speakingMessageId = null;
                                    }
                                }
                                if (aiVoicePlayer == p) aiVoicePlayer = null;
                                try { p.release(); } catch (Throwable ignore) {}
                                deleteActiveVoiceTempFile();
                                abandonSpeechAudioFocus();
                                if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                            });
                            mp.setOnErrorListener((p, what, extra) -> {
                                if (aiVoicePlayer == p) aiVoicePlayer = null;
                                try { p.release(); } catch (Throwable ignore) {}
                                deleteActiveVoiceTempFile();
                                if (gen == voiceGen.get() && !isFinished && getParentActivity() != null) {
                                    aiVoicePlaying = false;
                                    speakViaSystemTts(appCtx, clean, gen, msgId);
                                } else {
                                    abandonSpeechAudioFocus();
                                }
                                return true;
                            });
                            mp.prepareAsync();
                        } catch (Throwable err) {
                            if (mp != null) {
                                if (aiVoicePlayer == mp) aiVoicePlayer = null;
                                try { mp.release(); } catch (Throwable ignore) {}
                            }
                            deleteActiveVoiceTempFile();
                            if (gen == voiceGen.get() && !isFinished && getParentActivity() != null) {
                                aiVoicePlaying = false;
                                speakViaSystemTts(appCtx, clean, gen, msgId);
                            } else {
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
                if (gen != voiceGen.get() || !aiVoicePlaying || isFinished || getParentActivity() == null) return;
                aiVoicePlaying = false;
                speakViaSystemTts(appCtx, clean, gen, msgId);
            });
        });
    }

    private void speakViaSystemTts(Context ctx, String clean, long gen, String msgId) {
        if (gen != voiceGen.get() || isFinished || getParentActivity() == null) return;
        final Context appCtx = ctx.getApplicationContext();
        final String uttId = "aura_tts_" + gen;
        if (tts == null) {
            ttsReady = false;
            tts = new TextToSpeech(appCtx, status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    tts.setLanguage(Locale.US);
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String utteranceId) { ttsSpeaking = true; }
                        @Override public void onDone(String utteranceId) {
                            ttsSpeaking = false;
                            if (utteranceId != null && utteranceId.equals("aura_tts_" + voiceGen.get())) {
                                speakingMessageId = null;
                                abandonSpeechAudioFocus();
                            }
                            AndroidUtilities.runOnUIThread(() -> {
                                if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                            });
                        }
                        @Override public void onError(String utteranceId) { onDone(utteranceId); }
                        @Override public void onError(String utteranceId, int errorCode) { onDone(utteranceId); }
                    });
                    ttsReady = true;
                    if (gen == voiceGen.get() && !isFinished && getParentActivity() != null) {
                        speakingMessageId = msgId;
                        ttsSpeaking = true;
                        requestSpeechAudioFocus(appCtx);
                        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, uttId);
                        AndroidUtilities.runOnUIThread(() -> {
                            if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                        });
                    }
                } else {
                    ttsReady = false;
                    ttsSpeaking = false;
                    if (gen == voiceGen.get()) {
                        speakingMessageId = null;
                        abandonSpeechAudioFocus();
                    }
                    TextToSpeech dead = tts;
                    tts = null;
                    if (dead != null) {
                        try { dead.shutdown(); } catch (Throwable ignore) {}
                    }
                    AndroidUtilities.runOnUIThread(() -> {
                        if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
                    });
                }
            });
        } else if (!ttsReady) {
            speakingMessageId = null;
            if (adapter != null && !isFinished) adapter.notifyDataSetChanged();
            Toast.makeText(ctx, "Initializing voice engine...", Toast.LENGTH_SHORT).show();
        } else {
            speakingMessageId = msgId;
            ttsSpeaking = true;
            requestSpeechAudioFocus(appCtx);
            tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, uttId);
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
        Context ctx = getParentActivity();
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
        Context ctx = getParentActivity();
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
        super.onPause();
        stopMicRecordingQuietly();
    }

    @Override
    public void onFragmentDestroy() {
        cancelActiveTurnIfAny(getParentActivity());
        stopMicRecordingQuietly();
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
        public void onBindViewHolder(@NonNull Holder h, int position) {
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
                bg.setColor(AuraUiHelper.accentBlue());
                bg.setCornerRadii(new float[]{r18, r18, r18, r18, r5, r5, r18, r18});
                bubble.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
            } else {
                bg.setColor(AuraUiHelper.cardBg());
                bg.setStroke(AndroidUtilities.dp(1), AuraUiHelper.cardBorder());
                bg.setCornerRadii(new float[]{r18, r18, r18, r18, r18, r18, r5, r5});
                bubble.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
                bubble.setElevation(AndroidUtilities.dp(1));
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
                TextView body = new TextView(ctx);
                body.setText(msg.text);
                body.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
                body.setTextColor(0xFFFFFFFF);
                body.setLineSpacing(AndroidUtilities.dp(3), 1.06f);
                body.setTextIsSelectable(true);
                body.setOnLongClickListener(v -> {
                    if (inputBox != null) {
                        inputBox.setText(msg.text);
                        inputBox.setSelection(msg.text.length());
                        Toast.makeText(ctx, "Loaded message into input", Toast.LENGTH_SHORT).show();
                    }
                    return true;
                });
                bubble.addView(body);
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

            View headerSpacer = new View(ctx);
            headerRow.addView(headerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

            boolean isThinking = isRunning && position == messages.size() - 1 && "...".equals(msg.text);
            if (isThinking) {
                ProgressBar spin = new ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall);
                headerRow.addView(spin, LayoutHelper.createLinear(16, 16, Gravity.CENTER_VERTICAL));
            } else if (!TextUtils.isEmpty(msg.meta)) {
                TextView metaTv = new TextView(ctx);
                metaTv.setText(msg.meta);
                metaTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
                metaTv.setTextColor(AuraUiHelper.textSecondary());
                metaTv.setSingleLine(true);
                metaTv.setEllipsize(TextUtils.TruncateAt.END);
                headerRow.addView(metaTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
            }
            bubble.addView(headerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            // Collapsible Team Discussion or Tool Steps & Diffs pill
            if (!TextUtils.isEmpty(msg.trace)) {
                boolean isTeam = msg.trace.startsWith("[1.");
                String showLabel = isTeam ? "Team Discussion \u25BE" : "Tool steps & diffs \u25BE";
                String hideLabel = isTeam ? "Hide team discussion \u25B4" : "Hide tool steps & diffs \u25B4";

                LinearLayout traceCard = new LinearLayout(ctx);
                traceCard.setOrientation(LinearLayout.VERTICAL);
                traceCard.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 10));
                traceCard.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(7), AndroidUtilities.dp(10), AndroidUtilities.dp(7));

                TextView traceToggle = new TextView(ctx);
                traceToggle.setText(showLabel);
                traceToggle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                traceToggle.setTypeface(AndroidUtilities.bold());
                traceToggle.setTextColor(AuraUiHelper.softBlueText());

                TextView traceBody = new TextView(ctx);
                traceBody.setText(msg.trace);
                traceBody.setTypeface(Typeface.MONOSPACE);
                traceBody.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
                traceBody.setTextColor(AuraUiHelper.textSecondary());
                traceBody.setPadding(0, AndroidUtilities.dp(6), 0, 0);
                traceBody.setVisibility(View.GONE);

                traceToggle.setOnClickListener(v -> {
                    boolean show = traceBody.getVisibility() != View.VISIBLE;
                    traceBody.setVisibility(show ? View.VISIBLE : View.GONE);
                    traceToggle.setText(show ? hideLabel : showLabel);
                });
                traceCard.addView(traceToggle);
                traceCard.addView(traceBody, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
                bubble.addView(traceCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }

            // Rich Markdown & Code Cards Body (with inline 1-tap Preview for HTML/SVG snippets)
            LinearLayout bodyWrap = new LinearLayout(ctx);
            bodyWrap.setOrientation(LinearLayout.VERTICAL);
            if (isThinking) {
                TextView thinkingTv = new TextView(ctx);
                thinkingTv.setText("Generating response...");
                thinkingTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
                thinkingTv.setTypeface(null, Typeface.ITALIC);
                thinkingTv.setTextColor(AuraUiHelper.textSecondary());
                bodyWrap.addView(thinkingTv);
            } else {
                AuraAiMarkdown.renderInto(ctx, bodyWrap, msg.text, (lang, code) -> {
                    boolean isSvg = (lang != null && lang.toLowerCase(Locale.US).contains("svg"))
                            || (code != null && code.trim().toLowerCase(Locale.US).startsWith("<svg"));
                    String ext = isSvg ? "index.svg" : "index.html";
                    String rel = ".preview/" + ext;
                    AuraAiWorkspace.writeFileInternal(ctx, rel, code != null ? code : "", false);
                    openSubFragment(new AuraPreviewActivity(rel, fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)));
                });
            }
            bubble.addView(bodyWrap, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            // Inline Image / Chart / QR Thumbnail + Live Mini App / Website Preview Card
            if (!TextUtils.isEmpty(msg.previewRelPath)) {
                final String thumbPath = msg.previewRelPath;
                final File thumbFile = resolvePreviewImageFile(ctx, thumbPath);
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
                        ATTACH_EXEC.execute(() -> {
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
                            thumbPath,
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

                String shortFile = msg.previewRelPath.contains("/")
                        ? msg.previewRelPath.substring(msg.previewRelPath.lastIndexOf('/') + 1)
                        : msg.previewRelPath;
                TextView prevTv = new TextView(ctx);
                prevTv.setText("Open Live Preview (" + shortFile + ")");
                prevTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                prevTv.setTypeface(AndroidUtilities.bold());
                prevTv.setTextColor(0xFFFFFFFF);
                prevTv.setSingleLine(true);
                prevTv.setEllipsize(TextUtils.TruncateAt.END);
                prevBtn.addView(prevTv);

                prevBtn.setOnClickListener(v -> openSubFragment(new AuraPreviewActivity(
                        msg.previewRelPath,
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
                        Toast.makeText(ctx, "Blocked: Active Telegram account changed since this action was drafted.", Toast.LENGTH_LONG).show();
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
                                messages.add(res);
                                AuraAiAgent.saveMessages(ctx, confirmedWorkspace, confirmedSessionId, messages);
                                if (getParentActivity() == null) return;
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

            // Assistant Pill Action Footer: Copy · Retry · Undo · Speak
            if (!isThinking && !TextUtils.isEmpty(msg.text)) {
                LinearLayout footer = new LinearLayout(ctx);
                footer.setOrientation(LinearLayout.HORIZONTAL);
                footer.setGravity(Gravity.CENTER_VERTICAL);
                footer.setPadding(0, AndroidUtilities.dp(10), 0, 0);

                TextView copyBtn = makeFooterChip(ctx, "Copy");
                copyBtn.setOnClickListener(v -> {
                    AuraWebAppHelper.copyToClipboard(ctx, "Aura AI", msg.text);
                    Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show();
                });
                footer.addView(copyBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

                TextView retryBtn = makeFooterChip(ctx, "Retry");
                retryBtn.setOnClickListener(v -> {
                    if (isRunning) {
                        Toast.makeText(ctx, "Wait for current turn or tap Stop first", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int curPos = h.getAdapterPosition();
                    String lastUserText = null;
                    int userIdx = -1;
                    for (int k = Math.min(curPos, messages.size() - 1); k >= 0; k--) {
                        AuraAiAgent.UiMessage m = messages.get(k);
                        if ("user".equals(m.role) && !TextUtils.isEmpty(m.text)) {
                            lastUserText = m.text;
                            userIdx = k;
                            break;
                        }
                    }
                    if (!TextUtils.isEmpty(lastUserText)) {
                        if (curPos == messages.size() - 1 && userIdx == curPos - 1 && !messages.get(userIdx).hasImage) {
                            messages.remove(curPos);
                            messages.remove(userIdx);
                        }
                        sendUserPrompt(ctx, lastUserText, null, null);
                    }
                });
                footer.addView(retryBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

                if (!TextUtils.isEmpty(msg.trace) && msg.trace.contains("--- ")) {
                    TextView undoBtn = makeFooterChip(ctx, "Undo");
                    undoBtn.setOnClickListener(v -> {
                        String res = AuraAiWorkspace.undoLastEdit(ctx);
                        Toast.makeText(ctx, res, Toast.LENGTH_LONG).show();
                    });
                    footer.addView(undoBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));
                }

                boolean isThisSpeaking = !TextUtils.isEmpty(msg.id) && msg.id.equals(speakingMessageId) && (aiVoicePlaying || ttsSpeaking);
                TextView ttsBtn = makeFooterChip(ctx, isThisSpeaking ? "Stop" : "Speak");
                if (isThisSpeaking) {
                    ttsBtn.setTextColor(0xFFDC2626);
                }
                ttsBtn.setOnClickListener(v -> speakText(ctx, msg.id, msg.text));
                footer.addView(ttsBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

                bubble.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = AndroidUtilities.dp(10);
            h.root.addView(bubble, lp);
        }

        private TextView makeFooterChip(Context ctx, String text) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            tv.setTypeface(AndroidUtilities.bold());
            tv.setTextColor(AuraUiHelper.softGrayText());
            tv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 10));
            tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
            return tv;
        }

        @Override
        public int getItemCount() {
            return messages.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final LinearLayout root;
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
