package org.auragram;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;

import java.util.List;

/**
 * AuraGram v40 Flagship Live Terminal Screen.
 *
 * Switches seamlessly between local phone sh (aura_workspace/) and any saved VPS / Instabox SSH server.
 * Streams live command output from both manual typing and Aura AI tool calls.
 */
public class AuraTerminalActivity extends BaseFragment implements AuraVpsManager.TerminalListener {

    private final String initialTargetId;
    private LinearLayout rootLayout;
    private LinearLayout dockLayout;
    private ViewTreeObserver.OnGlobalLayoutListener kbListener;
    private TextView targetTitleTv;
    private TextView targetSubTv;
    private ScrollView outputScroll;
    private TextView outputTv;
    private EditText cmdInput;
    private TextView runBtn;
    private int historyCursor = -1;
    private long lastNodeRefreshMs = 0L;

    public AuraTerminalActivity() {
        this(null);
    }

    public AuraTerminalActivity(String targetId) {
        this.initialTargetId = targetId;
    }

    @Override
    public boolean isLightStatusBar() {
        return false;
    }

    @Override
    public java.util.ArrayList<org.telegram.ui.ActionBar.ThemeDescription> getThemeDescriptions() {
        java.util.ArrayList<org.telegram.ui.ActionBar.ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new java.util.ArrayList<>();
        list.add(new org.telegram.ui.ActionBar.ThemeDescription(null, 0, null, null, null, () -> {
            if (!isFinished && runBtn != null) {
                boolean running = AuraVpsManager.getTerminalSnapshot().running;
                runBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(running ? 0xFFDC2626 : AuraUiHelper.accentBlue(), 0, 22));
            }
        }, org.telegram.ui.ActionBar.Theme.key_featuredStickers_addButton));
        return list;
    }

    @Override
    public void onFragmentDestroy() {
        if (cmdInput != null) {
            try { AndroidUtilities.hideKeyboard(cmdInput); } catch (Throwable ignore) {}
        }
        if (rootLayout != null && kbListener != null) {
            try {
                rootLayout.getViewTreeObserver().removeOnGlobalLayoutListener(kbListener);
            } catch (Throwable ignore) {
            }
            kbListener = null;
        }
        AuraVpsManager.removeListener(this);
        Bulletin.removeDelegate(this);
        super.onFragmentDestroy();
    }

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);

        if (!TextUtils.isEmpty(initialTargetId)) {
            AuraVpsManager.setActiveTarget(context, initialTargetId);
        }

        rootLayout = new LinearLayout(context);
        LinearLayout root = rootLayout;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B1220);

        int topInset = Math.max(AndroidUtilities.statusBarHeight, AndroidUtilities.dp(24));

        // 1. Floating Top Bar: [X]   [Target Switcher Pill]   [...]
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(AndroidUtilities.dp(14), topInset + AndroidUtilities.dp(8), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
        topBar.setBackgroundColor(0xFF0F172A);

        FrameLayout closeBtn = makeDarkCircleBtn(context, R.drawable.msg_close);
        closeBtn.setContentDescription("Close terminal");
        closeBtn.setOnClickListener(v -> finishFragment());
        topBar.addView(closeBtn, LayoutHelper.createLinear(42, 42));

        LinearLayout targetPill = new LinearLayout(context);
        targetPill.setOrientation(LinearLayout.VERTICAL);
        targetPill.setGravity(Gravity.CENTER);
        targetPill.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(6), AndroidUtilities.dp(14), AndroidUtilities.dp(6));
        targetPill.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF1E293B, 0x33FFFFFF, 22));

        targetTitleTv = new TextView(context);
        targetTitleTv.setText("Aura Terminal ▾");
        targetTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        targetTitleTv.setTypeface(AndroidUtilities.bold());
        targetTitleTv.setTextColor(0xFFF8FAFC);
        targetTitleTv.setSingleLine(true);
        targetTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        targetTitleTv.setGravity(Gravity.CENTER);
        targetPill.addView(targetTitleTv);

        targetSubTv = new TextView(context);
        targetSubTv.setText("Phone · sh");
        targetSubTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        targetSubTv.setTextColor(0xFF38BDF8);
        targetSubTv.setSingleLine(true);
        targetSubTv.setEllipsize(TextUtils.TruncateAt.END);
        targetSubTv.setGravity(Gravity.CENTER);
        targetPill.addView(targetSubTv);

        targetPill.setOnClickListener(v -> showTargetPicker(context, v));
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(0, LayoutHelper.WRAP_CONTENT, 1f);
        tpLp.setMargins(AndroidUtilities.dp(10), 0, AndroidUtilities.dp(10), 0);
        topBar.addView(targetPill, tpLp);

        FrameLayout moreBtn = makeDarkCircleBtn(context, R.drawable.ic_ab_other);
        moreBtn.setContentDescription("Terminal options");
        moreBtn.setOnClickListener(v -> showTerminalMenu(context, v));
        topBar.addView(moreBtn, LayoutHelper.createLinear(42, 42));

        root.addView(topBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // 2. Scrollable Dark Slate Monospace Output
        outputScroll = new ScrollView(context);
        outputScroll.setFillViewport(true);
        outputScroll.setBackgroundColor(0xFF0B1220);

        outputTv = new TextView(context);
        outputTv.setTypeface(Typeface.MONOSPACE);
        outputTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        outputTv.setTextColor(0xFFE2E8F0);
        outputTv.setTextIsSelectable(true);
        outputTv.setLineSpacing(AndroidUtilities.dp(3), 1f);
        outputTv.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(16));
        outputScroll.addView(outputTv, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(outputScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        // 3. Quick Keys & Snippets Strip
        HorizontalScrollView keysHsv = new HorizontalScrollView(context);
        keysHsv.setHorizontalScrollBarEnabled(false);
        keysHsv.setBackgroundColor(0xFF0F172A);
        LinearLayout keysRow = new LinearLayout(context);
        keysRow.setOrientation(LinearLayout.HORIZONTAL);
        keysRow.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(6));

        addQuickKey(context, keysRow, "Ctrl+C", true, () -> AuraVpsManager.killActiveCommand());
        addQuickKey(context, keysRow, "↑ Prev", false, this::cycleHistoryPrev);
        addQuickKey(context, keysRow, "↓ Next", false, this::cycleHistoryNext);
        addQuickKey(context, keysRow, "Clear", false, AuraVpsManager::clearTerminal);
        addQuickKey(context, keysRow, "ls -la", false, () -> executeCommand(context, "ls -la"));
        addQuickKey(context, keysRow, "pwd", false, () -> executeCommand(context, "pwd"));
        addQuickKey(context, keysRow, "uname -a", false, () -> executeCommand(context, "uname -a"));
        addQuickKey(context, keysRow, "df -h", false, () -> executeCommand(context, "df -h"));
        addQuickKey(context, keysRow, "free -m", false, () -> executeCommand(context, "free -m"));
        addQuickKey(context, keysRow, "|", false, () -> insertSnippet(" | "));
        addQuickKey(context, keysRow, "/", false, () -> insertSnippet("/"));
        keysHsv.addView(keysRow);
        root.addView(keysHsv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // 4. Bottom Command Composer Pill (lifts cleanly above IME keyboard + navigationBarHeight)
        int navInset = Math.max(AndroidUtilities.navigationBarHeight, AndroidUtilities.dp(10));
        dockLayout = new LinearLayout(context);
        LinearLayout dock = dockLayout;
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setBackgroundColor(0xFF0F172A);
        dock.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), navInset + AndroidUtilities.dp(8));

        kbListener = () -> {
            if (rootLayout == null || dockLayout == null) return;
            Rect r = new Rect();
            rootLayout.getWindowVisibleDisplayFrame(r);
            int screenH = rootLayout.getRootView().getHeight();
            int keypadH = Math.max(0, screenH - r.bottom);
            boolean kb = keypadH > screenH * 0.15f;
            int dockInset = AuraUiHelper.computeDockBottomInsetPx(rootLayout, kb, navInset);
            int padBot = Math.max(0, dockInset + AndroidUtilities.dp(kb ? 6 : 8));
            if (dockLayout.getPaddingBottom() != padBot) {
                dockLayout.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), padBot);
                if (outputScroll != null) outputScroll.post(() -> {
                    if (outputScroll != null && outputTv != null) {
                        outputScroll.scrollTo(0, Math.max(0, outputTv.getBottom() - outputScroll.getHeight()));
                    }
                });
            }
        };
        rootLayout.getViewTreeObserver().addOnGlobalLayoutListener(kbListener);

        cmdInput = new EditText(context);
        cmdInput.setHint("Type Linux command...");
        cmdInput.setHintTextColor(0xFF64748B);
        cmdInput.setTextColor(0xFFF8FAFC);
        cmdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        cmdInput.setTypeface(Typeface.MONOSPACE);
        cmdInput.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        cmdInput.setSingleLine(true);
        cmdInput.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        cmdInput.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
        cmdInput.setBackground(AuraUiHelper.makeRoundedDrawable(0xFF1E293B, 0x33FFFFFF, 22));
        cmdInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitInput(context);
                return true;
            }
            return false;
        });
        dock.addView(cmdInput, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 8, 0));

        runBtn = new TextView(context);
        runBtn.setText("Run");
        runBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        runBtn.setTypeface(AndroidUtilities.bold());
        runBtn.setTextColor(Color.WHITE);
        runBtn.setGravity(Gravity.CENTER);
        runBtn.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(11), AndroidUtilities.dp(18), AndroidUtilities.dp(11));
        runBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 22));
        runBtn.setOnClickListener(v -> {
            AuraUiHelper.hapticTap(v);
            if (AuraVpsManager.getTerminalSnapshot().running) {
                AuraVpsManager.killActiveCommand();
            } else {
                submitInput(context);
            }
        });
        dock.addView(runBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        root.addView(dock, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        AuraVpsManager.addListener(this);
        AuraVpsManager.TerminalSnapshot init = AuraVpsManager.getTerminalSnapshot();
        if (init.lines.isEmpty()) {
            AuraVpsManager.appendTerminalLine("AuraGram Terminal ready · Tap top pill to switch between Phone sh, Colab/Cloud Shell Nodes, and VPS SSH.", 3);
        }
        renderSnapshot(AuraVpsManager.getTerminalSnapshot());
        refreshNodesAsync(context);

        Bulletin.addDelegate(this, new Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                if (dockLayout != null && dockLayout.getHeight() > 0) {
                    return dockLayout.getHeight() + AndroidUtilities.dp(4);
                }
                return AndroidUtilities.navigationBarHeight + AndroidUtilities.dp(64);
            }
        });

        fragmentView = root;
        return fragmentView;
    }

    private void refreshNodesAsync(Context context) {
        if (context == null) return;
        lastNodeRefreshMs = System.currentTimeMillis();
        final Context appCtx = context.getApplicationContext();
        Thread nodesThread = new Thread(() -> {
            AuraComputeNodeManager.fetchNodesSync(appCtx);
            String curTarget = AuraVpsManager.getTerminalSnapshot().targetId;
            if (AuraComputeNodeManager.isNodeTarget(curTarget)) {
                final String expectedTarget = curTarget;
                AndroidUtilities.runOnUIThread(() -> {
                    if (!isFinished && expectedTarget.equals(AuraVpsManager.getTerminalSnapshot().targetId)) {
                        AuraVpsManager.setActiveTarget(appCtx, expectedTarget);
                    }
                });
            }
        }, "AuraTermNodes");
        nodesThread.setDaemon(true);
        nodesThread.start();
    }

    private void submitInput(Context ctx) {
        if (cmdInput == null) return;
        String cmd = cmdInput.getText().toString().trim();
        if (TextUtils.isEmpty(cmd)) return;
        cmdInput.setText("");
        historyCursor = -1;
        executeCommand(ctx, cmd);
    }

    private void executeCommand(Context ctx, String cmd) {
        if (AuraVpsManager.getTerminalSnapshot().running) {
            AuraUiHelper.showInfoBulletin(this, "Command already running · tap Stop first");
            return;
        }
        String target = AuraVpsManager.getTerminalSnapshot().targetId;
        Thread t = new Thread(() -> AuraVpsManager.runInTerminalSync(ctx.getApplicationContext(), target, cmd, 60), "AuraTermExec");
        t.setDaemon(true);
        t.start();
    }

    private void insertSnippet(String s) {
        if (cmdInput == null) return;
        int pos = Math.max(0, cmdInput.getSelectionStart());
        cmdInput.getText().insert(pos, s);
    }

    private void cycleHistoryPrev() {
        List<String> hist = AuraVpsManager.getCommandHistory();
        if (hist.isEmpty() || cmdInput == null) return;
        historyCursor = (historyCursor <= 0 || historyCursor >= hist.size()) ? (hist.size() - 1) : (historyCursor - 1);
        String c = hist.get(historyCursor);
        cmdInput.setText(c);
        cmdInput.setSelection(c.length());
    }

    private void cycleHistoryNext() {
        List<String> hist = AuraVpsManager.getCommandHistory();
        if (hist.isEmpty() || cmdInput == null) return;
        if (historyCursor < 0 || historyCursor >= hist.size() - 1) {
            historyCursor = -1;
            cmdInput.setText("");
            return;
        }
        historyCursor++;
        String c = hist.get(historyCursor);
        cmdInput.setText(c);
        cmdInput.setSelection(c.length());
    }

    @Override
    public void onResume() {
        super.onResume();
        renderSnapshot(AuraVpsManager.getTerminalSnapshot());
        if (System.currentTimeMillis() - lastNodeRefreshMs > 4000L && getParentActivity() != null) {
            refreshNodesAsync(getParentActivity());
        }
    }

    @Override
    public void onTerminalUpdated(AuraVpsManager.TerminalSnapshot snap) {
        if (isFinished) return;
        renderSnapshot(snap);
    }

    private void renderSnapshot(AuraVpsManager.TerminalSnapshot snap) {
        if (isFinished || snap == null || outputTv == null) return;
        String titlePrefix = AuraVpsManager.TARGET_LOCAL.equals(snap.targetId)
                ? "Phone Shell"
                : (AuraComputeNodeManager.isNodeTarget(snap.targetId) ? "Cloud Node" : "SSH Terminal");
        targetTitleTv.setText(titlePrefix + " ▾");
        targetSubTv.setText(snap.running ? ("Running: " + snap.activeCommand) : snap.targetLabel);
        targetSubTv.setTextColor(snap.running ? 0xFFFBBF24 : 0xFF38BDF8);

        runBtn.setText(snap.running ? "Stop" : "Run");
        runBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(snap.running ? 0xFFDC2626 : AuraUiHelper.accentBlue(), 0, 22));

        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < snap.lines.size(); i++) {
            AuraVpsManager.TermLine l = snap.lines.get(i);
            int st = sb.length();
            sb.append(l.text);
            int en = sb.length();
            if (l.kind == 1) {
                sb.setSpan(new ForegroundColorSpan(0xFF38BDF8), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (l.kind == 2) {
                sb.setSpan(new ForegroundColorSpan(0xFFF87171), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (l.kind == 3) {
                sb.setSpan(new ForegroundColorSpan(0xFF94A3B8), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (i < snap.lines.size() - 1) sb.append('\n');
        }
        outputTv.setText(sb);
        outputScroll.post(() -> {
            if (!isFinished && outputScroll != null && outputTv != null) {
                outputScroll.scrollTo(0, Math.max(0, outputTv.getBottom() - outputScroll.getHeight()));
            }
        });
    }

    private void showTargetPicker(Context ctx, View anchor) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        String cur = AuraVpsManager.getTerminalSnapshot().targetId;
        o.addChecked(AuraVpsManager.TARGET_LOCAL.equals(cur), "Phone Local Shell (sh)", () -> {
            AuraVpsManager.setActiveTarget(ctx, AuraVpsManager.TARGET_LOCAL);
            AuraVpsManager.appendTerminalLine("[Switched to Phone · sh]", 3);
        });
        List<AuraComputeNodeManager.NodeInfo> nodes = AuraComputeNodeManager.getCachedNodes();
        for (AuraComputeNodeManager.NodeInfo n : nodes) {
            String tid = AuraComputeNodeManager.makeNodeTarget(n.nodeId);
            String label = n.name + " (" + n.shortKindLabel() + " · " + n.shortSpecBadge() + ")";
            o.addChecked(tid.equals(cur), label, () -> {
                AuraVpsManager.setActiveTarget(ctx, tid);
                AuraVpsManager.appendTerminalLine("[Switched to Cloud Node · " + n.name + " (" + n.shortKindLabel() + ")]", 3);
            });
        }
        List<AuraVpsManager.VpsProfile> servers = AuraVpsManager.loadProfiles(ctx);
        for (AuraVpsManager.VpsProfile p : servers) {
            o.addChecked(p.id.equals(cur), p.name + " (" + p.username + "@" + p.host + ")", () -> {
                AuraVpsManager.setActiveTarget(ctx, p.id);
                AuraVpsManager.appendTerminalLine("[Switched to SSH · " + p.name + "]", 3);
            });
        }
        o.add(R.drawable.msg_add, "Manage VPS & Cloud Nodes", () -> presentFragment(new AuraVpsManagerActivity()));
        o.setGravity(Gravity.CENTER_HORIZONTAL).show();
    }

    private void showTerminalMenu(Context ctx, View anchor) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_copy, "Copy Terminal Output", () -> {
            AndroidUtilities.addToClipboard(AuraVpsManager.getAllTerminalText());
            AuraUiHelper.showCopyBulletin(this, "Terminal output copied");
        });
        o.add(R.drawable.aura_ic_cloud, "Manage VPS & Cloud Nodes", () -> presentFragment(new AuraVpsManagerActivity()));
        o.add(R.drawable.msg_reset, "Clear Screen", AuraVpsManager::clearTerminal);
        o.add(R.drawable.msg_close, "Stop Running Command", true, AuraVpsManager::killActiveCommand);
        o.setGravity(Gravity.RIGHT).show();
    }

    private void addQuickKey(Context ctx, LinearLayout row, String label, boolean danger, Runnable action) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        tv.setTextColor(danger ? 0xFFFCA5A5 : 0xFFCBD5E1);
        tv.setPadding(AndroidUtilities.dp(11), AndroidUtilities.dp(6), AndroidUtilities.dp(11), AndroidUtilities.dp(6));
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(danger ? 0x33EF4444 : 0xFF1E293B, 0x22FFFFFF, 10));
        tv.setOnClickListener(v -> action.run());
        row.addView(tv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));
    }

    private FrameLayout makeDarkCircleBtn(Context ctx, int iconRes) {
        FrameLayout f = new FrameLayout(ctx);
        f.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF1E293B, 0x33FFFFFF, 21));
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(0xFFF8FAFC);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        f.addView(iv, LayoutHelper.createFrame(19, 19, Gravity.CENTER));
        return f;
    }
}
