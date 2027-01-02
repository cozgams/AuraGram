package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Environment;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeDescription;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * OpenCode / Antigravity Project File Explorer & Code Editor inside AuraGram:
 * - Browse aura_workspace/, filter files by name, create files or folders, rename, delete, share via FileProvider
 * - Monospace code editor with line/byte count, 1-tap Undo last edit, or launch HTML/SVG in Live Preview Studio
 * - Pressing system Back navigates up one folder before closing the fragment
 */
public class AuraWorkspaceBrowserActivity extends AuraBaseFragment {

    private static final int MENU_SEARCH = 20;
    private static final int MENU_ADD = 21;
    private static final int ID_FILE_BASE = 100;
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraWsBrowserIo"));

    private String currentRelDir;
    private String searchQuery = "";
    private boolean searchExpanded = false;
    private LinearLayout wsSearchWrap;
    private LinearLayout wsSearchPill;
    private ImageView wsSearchIcon;
    private EditText wsSearchEdit;
    private TextView wsCloseSearchBtn;
    private View searchSpacerView;
    private View cachedBreadcrumbView;
    private String cachedBreadcrumbRelDir;
    private final List<File> entries = new ArrayList<>();

    public AuraWorkspaceBrowserActivity() {
        this("");
    }

    public AuraWorkspaceBrowserActivity(String relDir) {
        this.currentRelDir = relDir != null ? relDir : "";
    }

    private GradientDrawable makeSearchWrapFadeBg() {
        int pg = AuraUiHelper.pageBg();
        int solid = Color.argb(248, Color.red(pg), Color.green(pg), Color.blue(pg));
        int clear = Color.argb(0, Color.red(pg), Color.green(pg), Color.blue(pg));
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{solid, solid, clear});
    }

    private void setWorkspaceSearchOpen(boolean open) {
        searchExpanded = open;
        if (wsSearchWrap != null) {
            wsSearchWrap.setVisibility(open ? View.VISIBLE : View.GONE);
        }
        if (open) {
            safeUpdateList(false);
            if (listView != null) {
                listView.scrollToPosition(0);
            }
            if (wsSearchEdit != null) {
                wsSearchEdit.requestFocus();
                AndroidUtilities.showKeyboard(wsSearchEdit);
            }
        } else {
            if (wsSearchEdit != null) {
                wsSearchEdit.setText("");
                wsSearchEdit.clearFocus();
                AndroidUtilities.hideKeyboard(wsSearchEdit);
            }
            searchQuery = "";
            safeUpdateList(false);
        }
    }

    private void refreshSearchTheme() {
        if (wsSearchWrap != null) {
            wsSearchWrap.setBackground(makeSearchWrapFadeBg());
        }
        if (wsSearchPill != null) {
            wsSearchPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 22));
        }
        if (wsSearchIcon != null) {
            wsSearchIcon.setColorFilter(AuraUiHelper.textSecondary(), PorterDuff.Mode.SRC_IN);
        }
        if (wsSearchEdit != null) {
            wsSearchEdit.setTextColor(AuraUiHelper.textPrimary());
            wsSearchEdit.setHintTextColor(AuraUiHelper.textSecondary());
        }
        if (wsCloseSearchBtn != null) {
            wsCloseSearchBtn.setTextColor(AuraUiHelper.textSecondary());
        }
        cachedBreadcrumbView = null;
        safeUpdateList(false);
    }

    @Override
    public void onFragmentDestroy() {
        if (wsSearchEdit != null) {
            try { AndroidUtilities.hideKeyboard(wsSearchEdit); } catch (Throwable ignore) {}
        }
        super.onFragmentDestroy();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshSearchTheme();
    }

    @Override
    public ArrayList<ThemeDescription> getThemeDescriptions() {
        ArrayList<ThemeDescription> list = super.getThemeDescriptions();
        if (list == null) list = new ArrayList<>();
        list.add(new ThemeDescription(null, 0, null, null, null,
                this::refreshSearchTheme, Theme.key_windowBackgroundWhite));
        list.add(new ThemeDescription(null, 0, null, null, null,
                this::refreshSearchTheme, Theme.key_windowBackgroundGray));
        return list;
    }

    @Override
    public View createView(Context context) {
        View v = super.createView(context);
        searchSpacerView = new View(context);
        searchSpacerView.setLayoutParams(new androidx.recyclerview.widget.RecyclerView.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(56)));
        if (listView != null) {
            listView.addOnScrollListener(new androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                @Override
                public void onScrollStateChanged(androidx.recyclerview.widget.RecyclerView rv, int newState) {
                    if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING && searchExpanded) {
                        AndroidUtilities.hideKeyboard(rv);
                    }
                }
            });
        }
        if (v instanceof FrameLayout) {
            wsSearchWrap = new LinearLayout(context);
            wsSearchWrap.setOrientation(LinearLayout.VERTICAL);
            wsSearchWrap.setBackground(makeSearchWrapFadeBg());
            wsSearchWrap.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(2), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
            wsSearchWrap.setVisibility(View.GONE);

            wsSearchPill = new LinearLayout(context);
            wsSearchPill.setOrientation(LinearLayout.HORIZONTAL);
            wsSearchPill.setGravity(Gravity.CENTER_VERTICAL);
            wsSearchPill.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.cardBg(), 0, 22));
            wsSearchPill.setElevation(AndroidUtilities.dp(2));
            wsSearchPill.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(2), AndroidUtilities.dp(8), AndroidUtilities.dp(2));

            wsSearchIcon = new ImageView(context);
            wsSearchIcon.setImageResource(R.drawable.msg_search);
            wsSearchIcon.setColorFilter(AuraUiHelper.textSecondary(), PorterDuff.Mode.SRC_IN);
            wsSearchPill.addView(wsSearchIcon, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL));

            wsSearchEdit = new EditText(context);
            wsSearchEdit.setHint("Search workspace files...");
            wsSearchEdit.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
            wsSearchEdit.setTextColor(AuraUiHelper.textPrimary());
            wsSearchEdit.setHintTextColor(AuraUiHelper.textSecondary());
            wsSearchEdit.setBackground(null);
            wsSearchEdit.setSingleLine(true);
            wsSearchEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            wsSearchEdit.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8));
            wsSearchEdit.setOnEditorActionListener((tv, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    AndroidUtilities.hideKeyboard(wsSearchEdit);
                    wsSearchEdit.clearFocus();
                    return true;
                }
                return false;
            });
            wsSearchEdit.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    String next = s != null ? s.toString().trim() : "";
                    if (!TextUtils.equals(next, searchQuery)) {
                        searchQuery = next;
                        safeUpdateList(false);
                    }
                }
            });
            wsSearchPill.addView(wsSearchEdit, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            wsCloseSearchBtn = new TextView(context);
            wsCloseSearchBtn.setText("\u2715");
            wsCloseSearchBtn.setContentDescription("Close search");
            wsCloseSearchBtn.setGravity(Gravity.CENTER);
            wsCloseSearchBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
            wsCloseSearchBtn.setTextColor(AuraUiHelper.textSecondary());
            wsCloseSearchBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 18));
            wsCloseSearchBtn.setOnClickListener(btn -> {
                AuraUiHelper.hapticTap(btn);
                if (!TextUtils.isEmpty(searchQuery) && wsSearchEdit != null) {
                    wsSearchEdit.setText("");
                } else {
                    setWorkspaceSearchOpen(false);
                }
            });
            wsSearchPill.addView(wsCloseSearchBtn, LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL));
            wsSearchWrap.addView(wsSearchPill, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            FrameLayout.LayoutParams swLp = LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP);
            swLp.topMargin = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(4);
            ((FrameLayout) v).addView(wsSearchWrap, swLp);
        }
        if (simpleActionBar != null) {
            View searchBtn = simpleActionBar.createMenu().addItem(MENU_SEARCH, R.drawable.msg_search);
            if (searchBtn != null) searchBtn.setContentDescription("Search files");
            final View addAnchor = simpleActionBar.createMenu().addItem(MENU_ADD, R.drawable.msg_add);
            if (addAnchor != null) addAnchor.setContentDescription("Add file or folder");
            simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
                @Override
                public void onItemClick(int id) {
                    if (id == -1) {
                        if (searchExpanded) {
                            setWorkspaceSearchOpen(false);
                            return;
                        }
                        if (!TextUtils.isEmpty(currentRelDir)) {
                            navigateUp();
                        } else {
                            finishFragment();
                        }
                    } else if (id == MENU_SEARCH) {
                        setWorkspaceSearchOpen(!searchExpanded);
                    } else if (id == MENU_ADD) {
                        showAddMenu(context, addAnchor);
                    }
                }
            });
        }
        return v;
    }

    private void showAddMenu(Context ctx, View anchor) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_add, "New File", () -> promptNewFile(ctx));
        o.add(R.drawable.msg_folders, "New Folder", () -> promptNewFolder(ctx));
        String lastUndo = AuraAiWorkspace.getLastUndoRelPath(ctx);
        if (!TextUtils.isEmpty(lastUndo)) {
            o.add(R.drawable.msg_retry, "Undo Last Edit (" + lastUndo + ")", () -> {
                AuraUiHelper.showInfoBulletin(this, AuraAiWorkspace.undoLastEdit(ctx));
                safeUpdateList(true);
            });
        }
        o.add(R.drawable.msg_share, "Export Workspace ZIP", () -> exportAndShareWorkspaceZip(ctx));
        o.setGravity(Gravity.RIGHT).show();
    }

    @Override
    protected CharSequence getTitle() {
        return TextUtils.isEmpty(currentRelDir) ? "Workspace Files" : currentRelDir;
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (searchExpanded) {
            if (invoked) {
                setWorkspaceSearchOpen(false);
            }
            return false;
        }
        if (!TextUtils.isEmpty(currentRelDir)) {
            if (invoked) navigateUp();
            return false;
        }
        return super.onBackPressed(invoked);
    }

    private void exportAndShareWorkspaceZip(Context ctx) {
        AuraUiHelper.showInfoBulletin(this, "Exporting AI workspace ZIP...");
        Thread exportThread = new Thread(() -> {
            try {
                File zip = AuraAiWorkspace.exportWorkspaceZip(ctx);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished) return;
                    Context act = getParentActivity();
                    if (act == null) return;
                    try {
                        Uri uri = FileProvider.getUriForFile(act, ApplicationLoader.getApplicationId() + ".provider", zip);
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType("application/zip");
                        send.putExtra(Intent.EXTRA_STREAM, uri);
                        send.putExtra(Intent.EXTRA_SUBJECT, zip.getName());
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        act.startActivity(Intent.createChooser(send, "Share AI Workspace ZIP"));
                    } catch (Throwable e) {
                        AuraUiHelper.showSuccessBulletin(AuraWorkspaceBrowserActivity.this, "ZIP ready: " + zip.getName());
                    }
                });
            } catch (Throwable e) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (!isFinished && getParentActivity() != null) {
                        AuraUiHelper.showErrorBulletin(AuraWorkspaceBrowserActivity.this, "Could not export workspace");
                    }
                });
            }
        }, "AuraWsExport");
        exportThread.setDaemon(true);
        exportThread.start();
    }

    private void navigateToRelDir(String nextRel) {
        currentRelDir = nextRel != null ? nextRel : "";
        if (searchExpanded) {
            setWorkspaceSearchOpen(false);
        } else {
            searchQuery = "";
        }
        if (simpleActionBar != null) {
            simpleActionBar.setTitle(getTitle());
        }
        safeUpdateList(true);
    }

    private void navigateUp() {
        int slash = currentRelDir.lastIndexOf('/');
        navigateToRelDir(slash > 0 ? currentRelDir.substring(0, slash) : "");
    }

    private View buildBreadcrumbStrip(Context ctx) {
        final HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(8), AndroidUtilities.dp(14), AndroidUtilities.dp(6));

        boolean atRoot = TextUtils.isEmpty(currentRelDir);
        row.addView(makeCrumbChip(ctx, "workspace", atRoot, () -> {
            if (!atRoot) navigateToRelDir("");
        }));

        if (!atRoot) {
            String[] parts = currentRelDir.split("/");
            StringBuilder acc = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                String seg = parts[i];
                if (TextUtils.isEmpty(seg)) continue;
                if (acc.length() > 0) acc.append('/');
                acc.append(seg);
                final String targetRel = acc.toString();
                final boolean isLast = (i == parts.length - 1);

                TextView sep = new TextView(ctx);
                sep.setText(" \u203A ");
                sep.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                sep.setTextColor(AuraUiHelper.textSecondary());
                row.addView(sep);

                row.addView(makeCrumbChip(ctx, seg, isLast, () -> {
                    if (!isLast) navigateToRelDir(targetRel);
                }));
            }
        }

        hsv.addView(row, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT, HorizontalScrollView.LayoutParams.WRAP_CONTENT));
        hsv.post(() -> hsv.scrollTo(row.getWidth(), 0));
        return hsv;
    }

    private TextView makeCrumbChip(Context ctx, String label, boolean active, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(active ? AuraUiHelper.softBlueText() : AuraUiHelper.textSecondary());
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                active ? AuraUiHelper.softBlueBg() : AuraUiHelper.surfaceAltBg(),
                active ? 0 : AuraUiHelper.cardBorder(), 12));
        tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private static IconBackgroundColors resolveEntryColor(File f) {
        if (f.isDirectory()) return IconBackgroundColors.BLUE;
        String low = f.getName().toLowerCase(Locale.US);
        if (low.endsWith(".html") || low.endsWith(".htm") || low.endsWith(".svg")) return IconBackgroundColors.ORANGE;
        if (low.endsWith(".css")) return IconBackgroundColors.CYAN;
        if (low.endsWith(".js") || low.endsWith(".ts") || low.endsWith(".jsx") || low.endsWith(".tsx")) {
            return IconBackgroundColors.ORANGE_DEEP;
        }
        if (low.endsWith(".json") || low.endsWith(".yaml") || low.endsWith(".yml") || low.endsWith(".xml")) {
            return IconBackgroundColors.PURPLE;
        }
        if (low.endsWith(".md") || low.endsWith(".txt")) return IconBackgroundColors.BLUE_LIGHT;
        if (low.endsWith(".py") || low.endsWith(".sh")) return IconBackgroundColors.GREEN;
        if (isRasterImageFile(low)) return IconBackgroundColors.RED;
        return IconBackgroundColors.GRAY;
    }

    private static int resolveEntryIcon(File f) {
        if (f.isDirectory()) return R.drawable.msg_folders;
        String low = f.getName().toLowerCase(Locale.US);
        if (isPreviewableFile(low)) return R.drawable.aura_ic_preview;
        if (low.endsWith(".js") || low.endsWith(".ts") || low.endsWith(".jsx") || low.endsWith(".tsx")
                || low.endsWith(".py") || low.endsWith(".sh")) {
            return R.drawable.aura_ic_terminal;
        }
        if (low.endsWith(".json") || low.endsWith(".yaml") || low.endsWith(".yml") || low.endsWith(".xml")) {
            return R.drawable.aura_ic_general;
        }
        return R.drawable.msg_edit;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        entries.clear();

        if (searchExpanded && searchSpacerView != null) {
            items.add(UItem.asCustomShadow(searchSpacerView));
        }
        if (cachedBreadcrumbView == null || !TextUtils.equals(cachedBreadcrumbRelDir, currentRelDir)) {
            cachedBreadcrumbView = buildBreadcrumbStrip(ctx);
            cachedBreadcrumbRelDir = currentRelDir;
        }
        items.add(UItem.asCustomShadow(cachedBreadcrumbView));

        try {
            File dir = AuraAiWorkspace.resolveSafe(ctx, currentRelDir);
            String qLow = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.US) : "";
            if (!qLow.isEmpty()) {
                File root = AuraAiWorkspace.getRoot(ctx).getCanonicalFile();
                searchRecursive(root, dir, qLow, entries, 100);
                Collections.sort(entries, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getPath().compareToIgnoreCase(b.getPath());
                });
            } else {
                File[] kids = dir.listFiles();
                if (kids != null) {
                    Arrays.sort(kids, (a, b) -> {
                        if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                        return a.getName().compareToIgnoreCase(b.getName());
                    });
                    for (File f : kids) {
                        if (f.getName().startsWith(".")) continue;
                        entries.add(f);
                    }
                }
            }
        } catch (Throwable ignore) {
        }

        if (entries.isEmpty()) {
            if (TextUtils.isEmpty(searchQuery)) {
                items.add(UItem.asCustomShadow(AuraUiHelper.createEmptyStateCard(
                        ctx,
                        R.drawable.msg_folders,
                        "This folder is empty",
                        "Create a file or folder here, or ask Aura AI to build a Mini App.",
                        "New File", () -> promptNewFile(ctx),
                        "New Folder", () -> promptNewFolder(ctx)
                )));
            } else {
                items.add(UItem.asCustomShadow(AuraUiHelper.createEmptyStateCard(
                        ctx,
                        R.drawable.msg_search,
                        "No files match \"" + searchQuery + "\"",
                        "Try a different name or clear the search filter.",
                        "Clear Search", () -> setWorkspaceSearchOpen(false),
                        null, null
                )));
            }
        } else {
            File rootDir = AuraAiWorkspace.getRoot(ctx);
            boolean searching = !TextUtils.isEmpty(searchQuery);
            for (int i = 0; i < entries.size(); i++) {
                File f = entries.get(i);
                String label = searching ? relToDir(rootDir, f) : f.getName();
                String right = f.isDirectory() ? "Folder" : AuraCacheManager.formatBytes(f.length());
                items.add(AuraUiHelper.colorRow(ID_FILE_BASE + i, resolveEntryColor(f), resolveEntryIcon(f), label, right));
            }
            items.add(UItem.asShadow("Tap a folder to browse (long-press to rename/delete), or tap any file to edit, preview, rename, share, or delete."));
        }
    }

    private static void searchRecursive(File root, File dir, String qLow, List<File> out, int cap) {
        if (dir == null || out.size() >= cap) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (out.size() >= cap) return;
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (n.toLowerCase(Locale.US).contains(qLow)) {
                out.add(f);
            }
            if (f.isDirectory()) {
                searchRecursive(root, f, qLow, out, cap);
            }
        }
    }

    private static String relToDir(File base, File f) {
        try {
            String b = base.getCanonicalPath();
            String p = f.getCanonicalPath();
            if (p.startsWith(b + File.separator)) return p.substring(b.length() + 1).replace('\\', '/');
        } catch (Throwable ignore) {
        }
        return f.getName();
    }

    private static boolean isProtectedRootDir(String rel) {
        if (TextUtils.isEmpty(rel)) return true;
        String clean = rel.replace('\\', '/');
        while (clean.startsWith("/")) clean = clean.substring(1);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        return "projects".equals(clean) || "skills".equals(clean) || "memory".equals(clean)
                || "knowledge".equals(clean) || "sessions".equals(clean);
    }

    private static boolean isRasterImageFile(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String low = name.toLowerCase(Locale.US);
        return low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg")
                || low.endsWith(".webp") || low.endsWith(".gif");
    }

    private static boolean isPreviewableFile(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String low = name.toLowerCase(Locale.US);
        return low.endsWith(".html") || low.endsWith(".htm") || low.endsWith(".svg") || isRasterImageFile(low);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id >= ID_FILE_BASE && item.id < ID_FILE_BASE + entries.size()) {
            File f = entries.get(item.id - ID_FILE_BASE);
            String childRel = !TextUtils.isEmpty(searchQuery)
                    ? relToDir(AuraAiWorkspace.getRoot(ctx), f)
                    : (TextUtils.isEmpty(currentRelDir) ? f.getName() : (currentRelDir + "/" + f.getName()));
            if (f.isDirectory()) {
                navigateToRelDir(childRel);
            } else {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                if (isPreviewableFile(f.getName())) {
                    o.add(R.drawable.aura_ic_preview, "Open in Live Preview", () -> presentFragment(new AuraPreviewActivity(childRel)));
                }
                if (!isRasterImageFile(f.getName())) {
                    o.add(R.drawable.msg_edit, "View / Edit File", () -> openEditor(ctx, childRel));
                }
                o.add(R.drawable.aura_ic_general, "Rename File", () -> promptRenameFile(ctx, childRel, f.getName()));
                o.add(R.drawable.msg_openin, "Share File", () -> shareWorkspaceFile(ctx, childRel, f.getName()));
                o.add(R.drawable.msg_copy, "Copy Path", () -> {
                    AuraWebAppHelper.copyToClipboard(ctx, "Path", childRel);
                    AuraUiHelper.showCopyBulletin(this, "Copied " + childRel);
                });
                o.add(R.drawable.msg_delete, "Delete File", true, () -> {
                    AlertDialog.Builder db = new AlertDialog.Builder(ctx);
                    db.setTitle("Delete File");
                    db.setMessage("Delete \"" + f.getName() + "\"?");
                    db.setPositiveButton("Delete", (d, w) -> {
                        String delRes = AuraAiWorkspace.deleteFile(ctx, childRel);
                        if (delRes == null || !delRes.startsWith("Deleted")) {
                            AuraUiHelper.showErrorBulletin(this, !TextUtils.isEmpty(delRes) ? delRes : "Delete failed");
                        } else {
                            AuraUiHelper.showDeleteBulletin(this, "Deleted " + f.getName());
                        }
                        safeUpdateList(true);
                    });
                    db.setNegativeButton("Cancel", null);
                    AlertDialog delDlg = db.create();
                    showDialog(delDlg);
                    delDlg.makeRed(AlertDialog.BUTTON_POSITIVE);
                });
                o.setGravity(Gravity.RIGHT).show();
            }
        }
    }

    private void promptNewFile(Context ctx) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Filename (e.g. index.html)", "", false);
        EditText contentEt = AuraUiHelper.createStyledInput(ctx, "Initial file content (optional)...", "", true);
        contentEt.setTypeface(Typeface.MONOSPACE);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New Workspace File");
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt, contentEt));
        b.setPositiveButton("Create", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog nfDlg = b.create();
        showDialog(nfDlg);
        View nfPos = nfDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (nfPos != null) {
            nfPos.setOnClickListener(pv -> {
                String rawName = nameEt.getText().toString().trim().replace('\\', '/');
                while (rawName.startsWith("/")) rawName = rawName.substring(1);
                if (rawName.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(this, "Filename cannot be empty");
                    return;
                }
                String rel = TextUtils.isEmpty(currentRelDir) ? rawName : (currentRelDir + "/" + rawName);
                AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, rel, contentEt.getText().toString());
                if (er.ok) {
                    nfDlg.dismiss();
                    AuraUiHelper.showSuccessBulletin(this, er.message);
                    safeUpdateList(true);
                } else {
                    AuraUiHelper.showErrorBulletin(this, er.message);
                }
            });
        }
    }

    private void promptNewFolder(Context ctx) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Folder name (e.g. assets)", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New Folder");
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt));
        b.setPositiveButton("Create", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog ndDlg = b.create();
        showDialog(ndDlg);
        View ndPos = ndDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (ndPos != null) {
            ndPos.setOnClickListener(pv -> {
                String rawName = nameEt.getText().toString().trim().replace('\\', '/').replace("..", "");
                while (rawName.startsWith("/") || rawName.startsWith(".")) rawName = rawName.substring(1);
                if (rawName.isEmpty() || rawName.contains("/.")) {
                    AuraUiHelper.showErrorBulletin(this, "Folder name cannot be empty or start with '.'");
                    return;
                }
                try {
                    String rel = TextUtils.isEmpty(currentRelDir) ? rawName : (currentRelDir + "/" + rawName);
                    File dir = AuraAiWorkspace.resolveSafe(ctx, rel);
                    if (dir.exists()) {
                        if (dir.isDirectory()) {
                            ndDlg.dismiss();
                            AuraUiHelper.showInfoBulletin(this, "Folder already exists");
                        } else {
                            AuraUiHelper.showErrorBulletin(this, "A file with that name already exists");
                        }
                        return;
                    }
                    if (dir.mkdirs()) {
                        ndDlg.dismiss();
                        AuraUiHelper.showSuccessBulletin(this, "Created folder " + rawName);
                        safeUpdateList(true);
                    } else {
                        AuraUiHelper.showErrorBulletin(this, "Could not create folder");
                    }
                } catch (Throwable e) {
                    AuraUiHelper.showErrorBulletin(this, "Could not create folder");
                }
            });
        }
    }

    private void promptRenameFile(Context ctx, String relPath, String oldName) {
        boolean isDirInit = false;
        try {
            File target = AuraAiWorkspace.resolveSafe(ctx, relPath);
            isDirInit = target != null && target.isDirectory();
        } catch (Throwable ignore) {
        }
        final boolean isDir = isDirInit;
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, isDir ? "New folder name" : "New filename", oldName, false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isDir ? "Rename Folder" : "Rename File");
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt));
        b.setPositiveButton("Rename", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog rnDlg = b.create();
        showDialog(rnDlg);
        View rnPos = rnDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (rnPos != null) {
            rnPos.setOnClickListener(pv -> {
                String nextName = nameEt.getText().toString().trim().replace('/', '_').replace('\\', '_');
                while (nextName.startsWith(".")) nextName = nextName.substring(1);
                if (TextUtils.isEmpty(nextName)) {
                    AuraUiHelper.showErrorBulletin(this, "Name cannot be empty");
                    return;
                }
                if (nextName.equals(oldName)) {
                    rnDlg.dismiss();
                    return;
                }
                try {
                    int slash = relPath != null ? relPath.lastIndexOf('/') : -1;
                    String parentRel = slash > 0 ? relPath.substring(0, slash) : "";
                    String nextRel = TextUtils.isEmpty(parentRel) ? nextName : (parentRel + "/" + nextName);
                    File src = AuraAiWorkspace.resolveSafe(ctx, relPath);
                    File dst = AuraAiWorkspace.resolveSafe(ctx, nextRel);
                    if (dst.exists()) {
                        AuraUiHelper.showErrorBulletin(this, isDir ? "Target folder already exists" : "Target file already exists");
                        return;
                    }
                    if (src.renameTo(dst)) {
                        rnDlg.dismiss();
                        AuraUiHelper.showSuccessBulletin(this, "Renamed to " + nextName);
                        safeUpdateList(true);
                    } else {
                        AuraUiHelper.showErrorBulletin(this, "Rename failed");
                    }
                } catch (Throwable e) {
                    AuraUiHelper.showErrorBulletin(this, "Could not rename item");
                }
            });
        }
    }

    private static String mimeTypeForFileName(String name) {
        String lower = name != null ? name.toLowerCase(Locale.US) : "";
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".md")) return "text/markdown";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".pdf")) return "application/pdf";
        return "application/octet-stream";
    }

    private static boolean isNonTextBinary(String name) {
        String lower = name != null ? name.toLowerCase(Locale.US) : "";
        return lower.endsWith(".gif") || lower.endsWith(".mp4") || lower.endsWith(".mp3")
                || lower.endsWith(".ogg") || lower.endsWith(".wav") || lower.endsWith(".pdf")
                || lower.endsWith(".zip") || lower.endsWith(".apk") || lower.endsWith(".bin")
                || lower.endsWith(".so") || lower.endsWith(".ico") || lower.endsWith(".db")
                || lower.endsWith(".sqlite") || lower.endsWith(".webp") || lower.endsWith(".png")
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".docx") || lower.endsWith(".xlsx") || lower.endsWith(".pptx")
                || lower.endsWith(".m4a") || lower.endsWith(".flac") || lower.endsWith(".webm")
                || lower.endsWith(".gz") || lower.endsWith(".wasm") || lower.endsWith(".ttf")
                || lower.endsWith(".otf") || lower.endsWith(".woff") || lower.endsWith(".woff2");
    }

    private void shareWorkspaceFile(Context ctx, String relPath, String fileName) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Preparing " + fileName + "...");
        IO_EXEC.execute(() -> {
            File tmp = null;
            String err = null;
            try {
                File src = AuraAiWorkspace.resolveSafe(app, relPath);
                if (!src.exists() || !src.isFile()) {
                    err = "File not found";
                } else {
                    File dl = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dl == null) dl = new File(app.getFilesDir(), "cache");
                    if (!dl.exists()) dl.mkdirs();
                    tmp = new File(dl, fileName);
                    try (FileInputStream fis = new FileInputStream(src);
                         FileOutputStream fos = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = fis.read(buf)) > 0) {
                            fos.write(buf, 0, n);
                        }
                    }
                }
            } catch (Throwable e) {
                err = "Could not prepare file for sharing";
            }
            final File shareTarget = tmp;
            final String finalErr = err;
            AndroidUtilities.runOnUIThread(() -> {
                android.app.Activity act = getParentActivity();
                if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (finalErr != null || shareTarget == null) {
                    AuraUiHelper.showErrorBulletin(AuraWorkspaceBrowserActivity.this,
                            "Share failed: " + (finalErr != null ? finalErr : "Unknown error"));
                    return;
                }
                try {
                    Uri uri = FileProvider.getUriForFile(act, ApplicationLoader.getApplicationId() + ".provider", shareTarget);
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType(mimeTypeForFileName(fileName));
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.putExtra(Intent.EXTRA_SUBJECT, fileName);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    act.startActivity(Intent.createChooser(i, "Share " + fileName));
                } catch (Throwable e) {
                    AuraUiHelper.showErrorBulletin(AuraWorkspaceBrowserActivity.this, "Could not share file");
                }
            });
        });
    }

    private void openEditor(Context ctx, String relPath) {
        final File targetFile;
        try {
            targetFile = AuraAiWorkspace.resolveSafe(ctx, relPath);
            if (!targetFile.exists() || !targetFile.isFile()) {
                AuraUiHelper.showErrorBulletin(this, "File not found");
                return;
            }
            if (isNonTextBinary(targetFile.getName()) || targetFile.length() > 262_144L) {
                AuraUiHelper.showInfoBulletin(this, "Binary or large (>256 KB) files cannot be edited inline");
                return;
            }
            try (FileInputStream probe = new FileInputStream(targetFile)) {
                byte[] head = new byte[512];
                int n = probe.read(head);
                for (int i = 0; i < n; i++) {
                    if (head[i] == 0) {
                        AuraUiHelper.showInfoBulletin(this, "Binary file cannot be edited inline");
                        return;
                    }
                }
            }
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(this, "Could not open file");
            return;
        }
        String content = AuraAiWorkspace.readFile(ctx, relPath);
        int lines = content.isEmpty() ? 0 : content.split("\n", -1).length;

        AuraUiHelper.SheetRootLayout container = AuraUiHelper.createBottomSheetRoot(ctx,
                targetFile.getName(),
                relPath + " \u00B7 " + lines + " lines \u00B7 " + AuraCacheManager.formatBytes(targetFile.length()));

        final EditText et = new EditText(ctx);
        et.setText(content);
        et.setHint("Write file contents...");
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        et.setTextColor(0xFFE2E8F0);
        et.setHintTextColor(0xFF64748B);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setHorizontallyScrolling(false);
        et.setVerticalScrollBarEnabled(true);
        et.setMinHeight(AndroidUtilities.dp(180));
        et.setBackground(AuraUiHelper.makeRoundedDrawable(0xFF0F172A, 0xFF334155, 12));
        et.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        int displayH = ctx.getResources().getDisplayMetrics().heightPixels;
        int editorH = Math.min(AndroidUtilities.dp(360), (int) (displayH * 0.48f));
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, editorH);
        eLp.topMargin = AndroidUtilities.dp(8);
        container.addView(et, eLp);
        container.setFlexChild(et, editorH);

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, et, true);

        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(0, AndroidUtilities.dp(12), 0, AndroidUtilities.dp(2));

        if (isPreviewableFile(targetFile.getName()) && !isRasterImageFile(targetFile.getName())) {
            TextView prevBtn = new TextView(ctx);
            prevBtn.setText("Preview");
            prevBtn.setSingleLine(true);
            prevBtn.setEllipsize(TextUtils.TruncateAt.END);
            prevBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            prevBtn.setTypeface(AndroidUtilities.bold());
            prevBtn.setTextColor(AuraUiHelper.softBlueText());
            prevBtn.setGravity(Gravity.CENTER);
            prevBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 11));
            prevBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));
            prevBtn.setOnClickListener(v -> {
                AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, relPath, et.getText().toString());
                if (!er.ok) {
                    AuraUiHelper.showErrorBulletin(AuraWorkspaceBrowserActivity.this, er.message);
                    return;
                }
                sheet.dismiss();
                safeUpdateList(true);
                presentFragment(new AuraPreviewActivity(relPath));
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
            pLp.rightMargin = AndroidUtilities.dp(8);
            footer.addView(prevBtn, pLp);
        }

        TextView closeBtn = new TextView(ctx);
        closeBtn.setText("Close");
        closeBtn.setSingleLine(true);
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        closeBtn.setTypeface(AndroidUtilities.bold());
        closeBtn.setTextColor(AuraUiHelper.softGrayText());
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 11));
        closeBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));
        closeBtn.setOnClickListener(v -> sheet.dismiss());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f);
        cLp.rightMargin = AndroidUtilities.dp(8);
        footer.addView(closeBtn, cLp);

        TextView saveBtn = new TextView(ctx);
        saveBtn.setText("Save");
        saveBtn.setSingleLine(true);
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        saveBtn.setTypeface(AndroidUtilities.bold());
        saveBtn.setTextColor(Color.WHITE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 11));
        saveBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        saveBtn.setOnClickListener(v -> {
            AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, relPath, et.getText().toString());
            if (!er.ok) {
                AuraUiHelper.showErrorBulletin(AuraWorkspaceBrowserActivity.this, er.message);
                return;
            }
            sheet.dismiss();
            AuraUiHelper.showSuccessBulletin(AuraWorkspaceBrowserActivity.this, "Saved " + targetFile.getName());
            safeUpdateList(true);
        });
        footer.addView(saveBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        container.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        showDialog(sheet);
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null || item.id < ID_FILE_BASE || item.id >= ID_FILE_BASE + entries.size()) {
            return false;
        }
        File f = entries.get(item.id - ID_FILE_BASE);
        if (!f.isDirectory()) return false;
        String childRel = !TextUtils.isEmpty(searchQuery)
                ? relToDir(AuraAiWorkspace.getRoot(ctx), f)
                : (TextUtils.isEmpty(currentRelDir) ? f.getName() : (currentRelDir + "/" + f.getName()));
        if (isProtectedRootDir(childRel)) {
            AuraUiHelper.showInfoBulletin(this, "Protected workspace root folder");
            return true;
        }
        ItemOptions o = ItemOptions.makeOptions(this, view);
        o.add(R.drawable.msg_edit, "Rename Folder", () -> promptRenameFile(ctx, childRel, f.getName()));
        o.add(R.drawable.msg_delete, "Delete Folder", true, () -> {
            AlertDialog.Builder db = new AlertDialog.Builder(ctx);
            db.setTitle("Delete Folder");
            db.setMessage("Delete folder \"" + f.getName() + "\" and all files inside it?");
            db.setPositiveButton("Delete", (d, w) -> {
                String res = AuraAiWorkspace.deleteFile(ctx, childRel);
                AuraUiHelper.showInfoBulletin(this, res);
                safeUpdateList(true);
            });
            db.setNegativeButton("Cancel", null);
            showDialog(db.create());
        });
        o.setGravity(Gravity.RIGHT).show();
        return true;
    }
}
