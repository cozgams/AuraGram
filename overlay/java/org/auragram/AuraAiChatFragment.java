package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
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
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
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
    private static final int MENU_SETTINGS = 3;
    private static final int RC_VOICE = 9601;
    private static final int RC_ATTACH = 9602;
    private static final Pattern CODE_BLOCK_RE = Pattern.compile("```(?:[a-zA-Z0-9_-]+)?\\n([\\s\\S]*?)```");

    private final boolean hasMainTabs;
    private MainTabsActivity parentTabsActivity;
    private String initialPrompt;

    private String sessionId;
    private final List<AuraAiAgent.UiMessage> messages = new ArrayList<>();
    private ChatAdapter adapter;
    private RecyclerView recyclerView;
    private TextView emptyHintView;
    private TextView statusStrip;
    private TextView workspacePill;
    private TextView modePill;
    private TextView attachChip;
    private LinearLayout inputDock;
    private EditText inputBox;
    private ImageView sendBtn;

    private String pendingImageBase64 = null;
    private String pendingImageMime = null;
    private String pendingFileText = null;
    private String pendingAttachLabel = null;

    private AtomicBoolean activeCancelToken = null;
    private boolean isRunning = false;
    private boolean keyboardVisible = false;
    private int lastKeypadHeight = 0;
    private ViewTreeObserver.OnGlobalLayoutListener keyboardListener;
    private TextToSpeech tts;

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
        menu.addItem(MENU_SETTINGS, R.drawable.msg_settings);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_SESSIONS) {
                    showSessionsDialog(context);
                } else if (id == MENU_NEW_CHAT) {
                    sessionId = AuraAiAgent.createNewSession(context);
                    reloadSession(context);
                    Toast.makeText(context, "New chat started", Toast.LENGTH_SHORT).show();
                } else if (id == MENU_SETTINGS) {
                    presentFragment(new AuraAiSettingsActivity());
                }
            }
        });

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF3F5F8);
        // Reserve exact clearance below Telegram's ActionBar when hosted inside MainTabsActivity ViewPager
        if (hasMainTabs) {
            int topInset = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight();
            root.setPadding(0, topInset, 0, 0);
        }

        // Compact Antigravity/OpenCode Top Control Bar: Workspace Selector + Unified 6-in-1 Mode Selector
        LinearLayout controlBar = new LinearLayout(context);
        controlBar.setOrientation(LinearLayout.HORIZONTAL);
        controlBar.setGravity(Gravity.CENTER_VERTICAL);
        controlBar.setBackgroundColor(0xFFFFFFFF);
        controlBar.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        workspacePill = createControlPill(context, 0xFFF1F5F9, 0xFF334155);
        workspacePill.setOnClickListener(v -> showWorkspacePicker(context));
        controlBar.addView(workspacePill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        modePill = createControlPill(context, 0xFFE8F4FD, 0xFF1569CF);
        modePill.setOnClickListener(v -> showModePicker(context));
        controlBar.addView(modePill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        View spacer = new View(context);
        controlBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView projectsBtn = createControlPill(context, 0xFFF1F5F9, 0xFF1569CF);
        projectsBtn.setText("Preview");
        projectsBtn.setOnClickListener(v -> showProjectsPicker(context));
        controlBar.addView(projectsBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        root.addView(controlBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Hairline divider
        View div = new View(context);
        div.setBackgroundColor(0xFFE5E7EB);
        root.addView(div, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        // Live Agent Status Strip (shown only while thinking/running tools)
        statusStrip = new TextView(context);
        statusStrip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        statusStrip.setTypeface(AndroidUtilities.bold());
        statusStrip.setTextColor(0xFF1569CF);
        statusStrip.setBackgroundColor(0xFFEBF5FF);
        statusStrip.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(7), AndroidUtilities.dp(14), AndroidUtilities.dp(7));
        statusStrip.setVisibility(View.GONE);
        root.addView(statusStrip, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Main Messages Area (Recycling RecyclerView for 60 FPS on 4 GB RAM)
        FrameLayout listWrap = new FrameLayout(context);
        recyclerView = new RecyclerView(context);
        LinearLayoutManager lm = new LinearLayoutManager(context);
        lm.setStackFromEnd(true);
        recyclerView.setLayoutManager(lm);
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
        adapter = new ChatAdapter(context);
        recyclerView.setAdapter(adapter);
        listWrap.addView(recyclerView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // Subtle clean empty-state welcome (no quick action chips!)
        emptyHintView = new TextView(context);
        emptyHintView.setText("Aura AI\nAsk naturally, build Mini Apps, manage chats, or type /help.");
        emptyHintView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        emptyHintView.setTextColor(0xFF6B7280);
        emptyHintView.setGravity(Gravity.CENTER);
        emptyHintView.setPadding(AndroidUtilities.dp(32), AndroidUtilities.dp(24), AndroidUtilities.dp(32), AndroidUtilities.dp(24));
        listWrap.addView(emptyHintView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

        root.addView(listWrap, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Input Dock (auto-adjusts cleanly above floating glass tabs or keyboard!)
        inputDock = new LinearLayout(context);
        inputDock.setOrientation(LinearLayout.VERTICAL);
        inputDock.setBackgroundColor(0xFFFFFFFF);
        inputDock.setElevation(AndroidUtilities.dp(3));

        // Attachment chip (hidden unless photo/file attached)
        attachChip = new TextView(context);
        attachChip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        attachChip.setTextColor(0xFF1569CF);
        attachChip.setBackgroundColor(0xFFEFF6FF);
        attachChip.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), AndroidUtilities.dp(6));
        attachChip.setVisibility(View.GONE);
        attachChip.setOnClickListener(v -> clearAttachment());
        inputDock.addView(attachChip, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);
        row.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));

        // Smart '+' Context Picker (Attach Photo/File, Last Mini App URL, Telegram Chat, Workspace File)
        ImageView attachBtn = new ImageView(context);
        attachBtn.setImageResource(R.drawable.msg_add);
        attachBtn.setColorFilter(0xFF4B5563);
        attachBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));
        attachBtn.setOnClickListener(v -> showSmartContextMenu(context, v));
        row.addView(attachBtn, LayoutHelper.createLinear(40, 40, Gravity.BOTTOM));

        // Text input
        inputBox = new EditText(context);
        inputBox.setHint("Message Aura AI...");
        inputBox.setHintTextColor(0xFF9CA3AF);
        inputBox.setTextColor(0xFF111827);
        inputBox.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        inputBox.setMaxLines(4);
        inputBox.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(0xFFF3F4F6);
        inputBg.setCornerRadius(AndroidUtilities.dp(20));
        inputBox.setBackground(inputBg);
        inputBox.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(9), AndroidUtilities.dp(14), AndroidUtilities.dp(9));
        inputBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updateSendButtonState(); }
        });
        row.addView(inputBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Voice Mic button
        ImageView micBtn = new ImageView(context);
        micBtn.setImageResource(R.drawable.aura_ic_mic);
        micBtn.setColorFilter(0xFF4B5563);
        micBtn.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));
        micBtn.setOnClickListener(v -> startVoiceInput(context));
        row.addView(micBtn, LayoutHelper.createLinear(40, 40, Gravity.BOTTOM, 2, 0, 2, 0));

        // Send / Stop circular button
        sendBtn = new ImageView(context);
        sendBtn.setImageResource(R.drawable.aura_ic_send);
        sendBtn.setColorFilter(0xFFFFFFFF);
        sendBtn.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(9), AndroidUtilities.dp(9), AndroidUtilities.dp(9));
        sendBtn.setOnClickListener(v -> onSendOrStopClicked(context));
        row.addView(sendBtn, LayoutHelper.createLinear(40, 40, Gravity.BOTTOM, 2, 0, 2, 0));

        inputDock.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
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
        TextView tv = new TextView(ctx);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(textColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(AndroidUtilities.dp(14));
        tv.setBackground(bg);
        tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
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
        if (actionBar != null) {
            actionBar.setSubtitle(AuraAiKeyRouter.getActiveSummary(ctx));
        }
        if (workspacePill != null) {
            workspacePill.setText(AuraAiWorkspace.getActiveWorkspace(ctx) + " ▾");
        }
        if (modePill != null) {
            modePill.setText(AuraAiAgent.MODE_NAMES[AuraAiAgent.getMode(ctx)] + " ▾");
        }
    }

    private void reloadSession(Context ctx) {
        messages.clear();
        messages.addAll(AuraAiAgent.loadMessages(ctx, sessionId));
        if (adapter != null) adapter.notifyDataSetChanged();
        if (emptyHintView != null) emptyHintView.setVisibility(messages.isEmpty() ? View.VISIBLE : View.GONE);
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
            bg.setColor(hasText ? 0xFF1E88E5 : 0xFFCBD5E1);
        }
        sendBtn.setBackground(bg);
    }

    private void onSendOrStopClicked(Context ctx) {
        if (isRunning) {
            if (activeCancelToken != null) activeCancelToken.set(true);
            isRunning = false;
            statusStrip.setVisibility(View.GONE);
            updateSendButtonState();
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
        AuraAiAgent.UiMessage userMsg = new AuraAiAgent.UiMessage();
        userMsg.role = "user";
        userMsg.text = text;
        userMsg.hasImage = !TextUtils.isEmpty(imgB64);
        messages.add(userMsg);
        AuraAiAgent.saveMessages(ctx, sessionId, messages);

        // Placeholder assistant bubble for live streaming
        AuraAiAgent.UiMessage streaming = new AuraAiAgent.UiMessage();
        streaming.role = "assistant";
        streaming.text = "...";
        messages.add(streaming);
        final int replyIdx = messages.size() - 1;

        emptyHintView.setVisibility(View.GONE);
        adapter.notifyDataSetChanged();
        scrollToBottom();

        isRunning = true;
        updateSendButtonState();
        statusStrip.setText("Thinking...");
        statusStrip.setVisibility(View.VISIBLE);

        activeCancelToken = AuraAiAgent.runTurnAsync(ctx, UserConfig.selectedAccount, sessionId, text, imgB64, imgMime, new AuraAiAgent.RunCallback() {
            @Override
            public void onStatus(String status) {
                if (statusStrip != null) {
                    statusStrip.setText(status);
                    statusStrip.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onStreamText(String partialText) {
                if (replyIdx < messages.size()) {
                    messages.get(replyIdx).text = partialText;
                    adapter.notifyItemChanged(replyIdx);
                    scrollToBottom();
                }
            }

            @Override
            public void onFinished(AuraAiAgent.UiMessage reply) {
                isRunning = false;
                activeCancelToken = null;
                if (statusStrip != null) statusStrip.setVisibility(View.GONE);
                // Sync with disk in case Auto-Compress, /compact, or /clear rewrote session history during this run!
                List<AuraAiAgent.UiMessage> onDisk = AuraAiAgent.loadMessages(ctx, sessionId);
                boolean wasCompressed = !onDisk.isEmpty() && onDisk.get(0).text != null
                        && onDisk.get(0).text.startsWith("[Compressed Context Checkpoint")
                        && onDisk.size() < messages.size();
                boolean wasCleared = onDisk.isEmpty() && messages.size() > 2;
                if (wasCompressed || wasCleared) {
                    messages.clear();
                    messages.addAll(onDisk);
                    messages.add(reply);
                } else if (replyIdx < messages.size()) {
                    messages.set(replyIdx, reply);
                } else {
                    messages.add(reply);
                }
                AuraAiAgent.saveMessages(ctx, sessionId, messages);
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
            presentFragment(new AuraPreviewActivity(rel, fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)));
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
                sessionId = sessions.get(which).id;
                AuraAiAgent.switchSession(ctx, sessionId);
                reloadSession(ctx);
            } else if (which == sessions.size()) {
                sendUserPrompt(ctx, "/compact", null, null);
            } else if (which == sessions.size() + 1) {
                sessionId = AuraAiAgent.forkSession(ctx, sessionId);
                reloadSession(ctx);
                Toast.makeText(ctx, "Forked chat into a new session branch", Toast.LENGTH_SHORT).show();
            } else if (which == sessions.size() + 2) {
                exportChatMarkdown(ctx);
            } else {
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
            File dl = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dl == null) dl = ctx.getFilesDir();
            File out = new File(dl, "auragram_ai_" + System.currentTimeMillis() + ".md");
            AuraAiWorkspace.writeTextRaw(out, md.toString());
            Toast.makeText(ctx, "Exported to " + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable e) {
            Toast.makeText(ctx, "Export failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ---- Voice Input & Multimodal Image/File Attachment ----
    private void startVoiceInput(Context ctx) {
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Aura AI...");
            startActivityForResult(i, RC_VOICE);
        } catch (Throwable e) {
            Toast.makeText(ctx, "Voice input unavailable on this device", Toast.LENGTH_SHORT).show();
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
        o.add(R.drawable.aura_ic_preview, "Mini App Bookmarks", () -> showMiniAppBookmarksDialog(ctx));
        o.add(R.drawable.msg_folders, "Mention Workspace File (@file)", () -> showMentionFilePicker(ctx));
        o.add(R.drawable.aura_ic_sync, "Compress Context (/compact)", () -> sendUserPrompt(ctx, "/compact", null, null));
        o.add(R.drawable.msg_folders, "Browse Workspace Files", () -> presentFragment(new AuraWorkspaceBrowserActivity()));
        o.add(R.drawable.aura_ic_remote, "Remote AI Control (MCP)", () -> presentFragment(new AuraRemoteControlActivity()));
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

    private void showMiniAppBookmarksDialog(Context ctx) {
        List<AuraWebAppHelper.BookmarkEntry> list = AuraWebAppHelper.loadBookmarks(ctx);
        if (list.isEmpty()) {
            Toast.makeText(ctx, "No pinned Mini Apps yet. Open any Mini App -> 3-dot menu -> Pin to Bookmarks.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            labels[i] = list.get(i).title;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Global Mini App Bookmarks (" + list.size() + ")");
        b.setItems(labels, (d, which) -> {
            AuraWebAppHelper.BookmarkEntry e = list.get(which);
            if (org.telegram.ui.LaunchActivity.instance != null) {
                org.telegram.messenger.browser.Browser.openUrl(org.telegram.ui.LaunchActivity.instance, e.url);
            }
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void openAttachPicker() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "text/*", "application/json", "application/javascript"});
            startActivityForResult(i, RC_ATTACH);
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
            Executors.newSingleThreadExecutor().execute(() -> {
                try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                    if (is == null) return;
                    if (mime != null && mime.startsWith("image/")) {
                        Bitmap bmp = BitmapFactory.decodeStream(is);
                        if (bmp != null) {
                            int max = 1024;
                            if (bmp.getWidth() > max || bmp.getHeight() > max) {
                                float scale = Math.min((float) max / bmp.getWidth(), (float) max / bmp.getHeight());
                                bmp = Bitmap.createScaledBitmap(bmp, Math.max(1, (int) (bmp.getWidth() * scale)), Math.max(1, (int) (bmp.getHeight() * scale)), true);
                            }
                            ByteArrayOutputStream bos = new ByteArrayOutputStream();
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos);
                            String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                            AndroidUtilities.runOnUIThread(() -> {
                                pendingImageBase64 = b64;
                                pendingImageMime = "image/jpeg";
                                pendingFileText = null;
                                pendingAttachLabel = "Image attached";
                                attachChip.setText("Image attached · Tap to remove");
                                attachChip.setVisibility(View.VISIBLE);
                                updateSendButtonState();
                            });
                        }
                    } else {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n, total = 0;
                        while ((n = is.read(buf)) > 0 && total < 32768) {
                            bos.write(buf, 0, n);
                            total += n;
                        }
                        String content = bos.toString("UTF-8");
                        String name = uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "file.txt";
                        AndroidUtilities.runOnUIThread(() -> {
                            pendingFileText = content;
                            pendingImageBase64 = null;
                            pendingAttachLabel = name;
                            attachChip.setText("File attached: " + name + " · Tap to remove");
                            attachChip.setVisibility(View.VISIBLE);
                            updateSendButtonState();
                        });
                    }
                } catch (Throwable e) {
                    AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx, "Attach failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
                }
            });
        }
    }

    private void speakText(Context ctx, String text) {
        if (TextUtils.isEmpty(text)) return;
        String clean = text.length() > 1500 ? text.substring(0, 1500) : text;
        if (tts == null) {
            tts = new TextToSpeech(ctx.getApplicationContext(), status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    tts.setLanguage(Locale.US);
                    tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "aura_tts");
                }
            });
        } else {
            tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "aura_tts");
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
            String activeId = AuraAiAgent.getActiveSessionId(ctx);
            if (!activeId.equals(sessionId)) {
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
        if (getParentActivity() != null) {
            refreshTopBarState(getParentActivity());
        }
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        if (fragmentView != null && keyboardListener != null) {
            fragmentView.getViewTreeObserver().removeOnGlobalLayoutListener(keyboardListener);
        }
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

            LinearLayout bubble = new LinearLayout(ctx);
            bubble.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(isUser ? 0xFFE3F2FD : 0xFFFFFFFF);
            bg.setCornerRadius(AndroidUtilities.dp(16));
            if (!isUser) bg.setStroke(AndroidUtilities.dp(1), 0xFFE2E8F0);
            bubble.setBackground(bg);
            bubble.setPadding(AndroidUtilities.dp(13), AndroidUtilities.dp(10), AndroidUtilities.dp(13), AndroidUtilities.dp(10));

            if (msg.hasImage) {
                TextView imgTag = new TextView(ctx);
                imgTag.setText("[Attached Image]");
                imgTag.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                imgTag.setTypeface(AndroidUtilities.bold());
                imgTag.setTextColor(0xFF1569CF);
                bubble.addView(imgTag);
            }

            // Collapsible Tool Steps & Diffs Trace
            if (!TextUtils.isEmpty(msg.trace)) {
                TextView traceToggle = new TextView(ctx);
                traceToggle.setText("Tool steps & diffs (tap to view)");
                traceToggle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                traceToggle.setTypeface(AndroidUtilities.bold());
                traceToggle.setTextColor(0xFF1569CF);
                traceToggle.setPadding(0, 0, 0, AndroidUtilities.dp(4));

                TextView traceBody = new TextView(ctx);
                traceBody.setText(msg.trace);
                traceBody.setTypeface(Typeface.MONOSPACE);
                traceBody.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
                traceBody.setTextColor(0xFF334155);
                traceBody.setBackgroundColor(0xFFF8FAFC);
                traceBody.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8), AndroidUtilities.dp(6));
                traceBody.setVisibility(View.GONE);

                traceToggle.setOnClickListener(v -> {
                    boolean show = traceBody.getVisibility() != View.VISIBLE;
                    traceBody.setVisibility(show ? View.VISIBLE : View.GONE);
                    traceToggle.setText(show ? "Hide tool steps & diffs" : "Tool steps & diffs (tap to view)");
                });
                bubble.addView(traceToggle);
                bubble.addView(traceBody, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));
            }

            TextView body = new TextView(ctx);
            body.setText(msg.text);
            body.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
            body.setTextColor(0xFF111827);
            body.setTextIsSelectable(true);
            bubble.addView(body);

            // Live Mini App / Website Preview Card
            if (!TextUtils.isEmpty(msg.previewRelPath)) {
                TextView prevBtn = new TextView(ctx);
                prevBtn.setText("Open Live Preview (" + msg.previewRelPath + ")");
                prevBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                prevBtn.setTypeface(AndroidUtilities.bold());
                prevBtn.setTextColor(0xFFFFFFFF);
                GradientDrawable pBg = new GradientDrawable();
                pBg.setColor(0xFF1E88E5);
                pBg.setCornerRadius(AndroidUtilities.dp(10));
                prevBtn.setBackground(pBg);
                prevBtn.setGravity(Gravity.CENTER);
                prevBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
                prevBtn.setOnClickListener(v -> presentFragment(new AuraPreviewActivity(
                        msg.previewRelPath,
                        fixPrompt -> sendUserPrompt(ctx, fixPrompt, null, null)
                )));
                bubble.addView(prevBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));
            }

            // Confirm / Cancel Guardrail Card (Account-Verified!)
            if (!TextUtils.isEmpty(msg.pendingActionJson)) {
                LinearLayout confirmCard = new LinearLayout(ctx);
                confirmCard.setOrientation(LinearLayout.VERTICAL);
                confirmCard.setBackgroundColor(0xFFFFFBEB);
                confirmCard.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));

                TextView sum = new TextView(ctx);
                sum.setText(msg.pendingActionSummary);
                sum.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
                sum.setTextColor(0xFF92400E);
                confirmCard.addView(sum);

                LinearLayout btnRow = new LinearLayout(ctx);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setPadding(0, AndroidUtilities.dp(8), 0, 0);

                TextView okBtn = createControlPill(ctx, 0xFF16A34A, 0xFFFFFFFF);
                okBtn.setText("Confirm & Run");
                okBtn.setOnClickListener(v -> {
                    long curUid = UserConfig.getInstance(UserConfig.selectedAccount).getClientUserId();
                    if (msg.pendingAccountUserId != 0 && curUid != 0 && msg.pendingAccountUserId != curUid) {
                        Toast.makeText(ctx, "Blocked: Active Telegram account changed since this action was drafted.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    String actJson = msg.pendingActionJson;
                    msg.pendingActionJson = "";
                    AuraAiAgent.saveMessages(ctx, sessionId, messages);
                    notifyItemChanged(position);
                    AuraAiAgent.executeConfirmedActionAsync(ctx, UserConfig.selectedAccount, actJson, new AuraAiAgent.RunCallback() {
                        @Override public void onStatus(String status) {}
                        @Override public void onStreamText(String partialText) {}
                        @Override public void onFinished(AuraAiAgent.UiMessage res) {
                            messages.add(res);
                            AuraAiAgent.saveMessages(ctx, sessionId, messages);
                            notifyDataSetChanged();
                            scrollToBottom();
                        }
                    });
                });
                btnRow.addView(okBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

                TextView cancelBtn = createControlPill(ctx, 0xFFE5E7EB, 0xFF374151);
                cancelBtn.setText("Cancel");
                cancelBtn.setOnClickListener(v -> {
                    msg.pendingActionJson = "";
                    msg.text = msg.text + "\n(Cancelled)";
                    AuraAiAgent.saveMessages(ctx, sessionId, messages);
                    notifyItemChanged(position);
                });
                btnRow.addView(cancelBtn);
                confirmCard.addView(btnRow);
                bubble.addView(confirmCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));
            }

            // Assistant compact footer: metadata + Copy + Copy Code + Undo + Speak
            if (!isUser && !TextUtils.isEmpty(msg.text) && !"...".equals(msg.text)) {
                LinearLayout footer = new LinearLayout(ctx);
                footer.setOrientation(LinearLayout.HORIZONTAL);
                footer.setPadding(0, AndroidUtilities.dp(6), 0, 0);

                if (!TextUtils.isEmpty(msg.meta)) {
                    TextView meta = new TextView(ctx);
                    meta.setText(msg.meta);
                    meta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
                    meta.setTextColor(0xFF9CA3AF);
                    footer.addView(meta, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                }

                TextView copyBtn = makeActionLink(ctx, "Copy");
                copyBtn.setOnClickListener(v -> {
                    AuraWebAppHelper.copyToClipboard(ctx, "Aura AI", msg.text);
                    Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show();
                });
                footer.addView(copyBtn);

                Matcher cm = CODE_BLOCK_RE.matcher(msg.text);
                if (cm.find()) {
                    final String code = cm.group(1);
                    TextView copyCode = makeActionLink(ctx, "Copy Code");
                    copyCode.setOnClickListener(v -> {
                        AuraWebAppHelper.copyToClipboard(ctx, "Aura AI Code", code);
                        Toast.makeText(ctx, "Code copied", Toast.LENGTH_SHORT).show();
                    });
                    footer.addView(copyCode);
                }

                if (!TextUtils.isEmpty(msg.trace) && msg.trace.contains("--- ")) {
                    TextView undoBtn = makeActionLink(ctx, "Undo");
                    undoBtn.setOnClickListener(v -> {
                        String res = AuraAiWorkspace.undoLastEdit(ctx);
                        Toast.makeText(ctx, res, Toast.LENGTH_LONG).show();
                    });
                    footer.addView(undoBtn);
                }

                TextView ttsBtn = makeActionLink(ctx, "Speak");
                ttsBtn.setOnClickListener(v -> speakText(ctx, msg.text));
                footer.addView(ttsBtn);

                bubble.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lp.leftMargin = isUser ? AndroidUtilities.dp(42) : 0;
            lp.rightMargin = isUser ? 0 : AndroidUtilities.dp(24);
            h.root.addView(bubble, lp);
        }

        private TextView makeActionLink(Context ctx, String text) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            tv.setTypeface(AndroidUtilities.bold());
            tv.setTextColor(0xFF1569CF);
            tv.setPadding(AndroidUtilities.dp(8), 0, 0, 0);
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
}
