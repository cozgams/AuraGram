package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * OpenCode / Antigravity Project File Explorer & Code Editor inside AuraGram:
 * - Browse aura_workspace/, filter files by name, create files or folders, rename, delete, share via FileProvider
 * - Monospace code editor with line/byte count, 1-tap Undo last edit, or launch HTML/SVG in Live Preview Studio
 * - Pressing system Back navigates up one folder before closing the fragment
 */
public class AuraWorkspaceBrowserActivity extends AuraBaseFragment {

    private static final int MENU_SEARCH = 20;
    private static final int MENU_EXPORT_ZIP = 21;
    private static final int ID_UP = 1;
    private static final int ID_UNDO = 2;
    private static final int ID_NEW_FILE = 3;
    private static final int ID_NEW_FOLDER = 4;
    private static final int ID_CLEAR_FILTER = 5;
    private static final int ID_FILE_BASE = 100;

    private String currentRelDir;
    private String searchQuery = "";
    private final List<File> entries = new ArrayList<>();

    public AuraWorkspaceBrowserActivity() {
        this("");
    }

    public AuraWorkspaceBrowserActivity(String relDir) {
        this.currentRelDir = relDir != null ? relDir : "";
    }

    @Override
    public View createView(Context context) {
        View v = super.createView(context);
        if (simpleActionBar != null) {
            simpleActionBar.createMenu().addItem(MENU_EXPORT_ZIP, R.drawable.msg_share);
            simpleActionBar.createMenu().addItem(MENU_SEARCH, R.drawable.msg_search);
            simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
                @Override
                public void onItemClick(int id) {
                    if (id == -1) {
                        if (!TextUtils.isEmpty(currentRelDir)) {
                            navigateUp();
                        } else {
                            finishFragment();
                        }
                    } else if (id == MENU_SEARCH) {
                        promptFilter(context);
                    } else if (id == MENU_EXPORT_ZIP) {
                        exportAndShareWorkspaceZip(context);
                    }
                }
            });
        }
        return v;
    }

    @Override
    protected CharSequence getTitle() {
        return TextUtils.isEmpty(currentRelDir) ? "Workspace Files" : currentRelDir;
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (!TextUtils.isEmpty(currentRelDir)) {
            if (invoked) navigateUp();
            return false;
        }
        return super.onBackPressed(invoked);
    }

    private void exportAndShareWorkspaceZip(Context ctx) {
        Toast.makeText(ctx, "Exporting AI workspace ZIP...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File zip = AuraAiWorkspace.exportWorkspaceZip(ctx);
                AndroidUtilities.runOnUIThread(() -> {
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
                        Toast.makeText(act, "ZIP ready: " + zip.getAbsolutePath(), Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Throwable e) {
                AndroidUtilities.runOnUIThread(() -> {
                    Context act = getParentActivity();
                    if (act != null) Toast.makeText(act, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private void navigateUp() {
        int slash = currentRelDir.lastIndexOf('/');
        currentRelDir = slash > 0 ? currentRelDir.substring(0, slash) : "";
        searchQuery = "";
        if (simpleActionBar != null) simpleActionBar.setTitle(getTitle());
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        entries.clear();

        items.add(UItem.asHeader("aura_workspace/" + currentRelDir));
        items.add(UItem.asButton(ID_NEW_FILE, R.drawable.msg_add, "New File").accent());
        items.add(UItem.asButton(ID_NEW_FOLDER, R.drawable.msg_folders, "New Folder"));
        if (!TextUtils.isEmpty(searchQuery)) {
            items.add(UItem.asButton(ID_CLEAR_FILTER, R.drawable.msg_clear, "Clear Filter: \"" + searchQuery + "\""));
        }
        if (!TextUtils.isEmpty(currentRelDir)) {
            items.add(UItem.asButton(ID_UP, R.drawable.ic_ab_back, "Up one folder"));
        }
        String lastUndo = AuraAiWorkspace.getLastUndoRelPath(ctx);
        if (!TextUtils.isEmpty(lastUndo)) {
            items.add(UItem.asButton(ID_UNDO, R.drawable.msg_retry, "Undo Last Edit", lastUndo));
        }

        try {
            File dir = AuraAiWorkspace.resolveSafe(ctx, currentRelDir);
            File[] kids = dir.listFiles();
            if (kids != null) {
                Arrays.sort(kids, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                String qLow = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.US) : "";
                for (File f : kids) {
                    if (f.getName().startsWith(".")) continue;
                    if (!qLow.isEmpty() && !f.getName().toLowerCase(Locale.US).contains(qLow)) continue;
                    entries.add(f);
                }
            }
        } catch (Throwable ignore) {
        }

        if (entries.isEmpty()) {
            items.add(UItem.asShadow(TextUtils.isEmpty(searchQuery) ? "This folder is empty." : ("No files matching \"" + searchQuery + "\".")));
        } else {
            for (int i = 0; i < entries.size(); i++) {
                File f = entries.get(i);
                int icon = f.isDirectory() ? R.drawable.msg_folders : (isPreviewableFile(f.getName()) ? R.drawable.aura_ic_preview : R.drawable.msg_edit);
                String right = f.isDirectory() ? "Folder" : AuraCacheManager.formatBytes(f.length());
                items.add(UItem.asButton(ID_FILE_BASE + i, icon, f.getName(), right));
            }
            items.add(UItem.asShadow("Tap a folder to open, or tap any file to edit, preview, rename, share, or delete."));
        }
    }

    private static boolean isPreviewableFile(String name) {
        if (TextUtils.isEmpty(name)) return false;
        String low = name.toLowerCase(Locale.US);
        return low.endsWith(".html") || low.endsWith(".htm") || low.endsWith(".svg");
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id == ID_UP) {
            navigateUp();
        } else if (item.id == ID_UNDO) {
            Toast.makeText(ctx, AuraAiWorkspace.undoLastEdit(ctx), Toast.LENGTH_LONG).show();
            listView.adapter.update(true);
        } else if (item.id == ID_NEW_FILE) {
            promptNewFile(ctx);
        } else if (item.id == ID_NEW_FOLDER) {
            promptNewFolder(ctx);
        } else if (item.id == ID_CLEAR_FILTER) {
            searchQuery = "";
            listView.adapter.update(true);
        } else if (item.id >= ID_FILE_BASE && item.id < ID_FILE_BASE + entries.size()) {
            File f = entries.get(item.id - ID_FILE_BASE);
            String childRel = TextUtils.isEmpty(currentRelDir) ? f.getName() : (currentRelDir + "/" + f.getName());
            if (f.isDirectory()) {
                currentRelDir = childRel;
                searchQuery = "";
                if (simpleActionBar != null) simpleActionBar.setTitle(getTitle());
                listView.adapter.update(true);
            } else {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                if (isPreviewableFile(f.getName())) {
                    o.add(R.drawable.aura_ic_preview, "Open in Live Preview", () -> presentFragment(new AuraPreviewActivity(childRel)));
                }
                o.add(R.drawable.msg_edit, "View / Edit File", () -> openEditor(ctx, childRel));
                o.add(R.drawable.aura_ic_general, "Rename File", () -> promptRenameFile(ctx, childRel, f.getName()));
                o.add(R.drawable.msg_openin, "Share File", () -> shareWorkspaceFile(ctx, childRel, f.getName()));
                o.add(R.drawable.msg_copy, "Copy Path", () -> {
                    AuraWebAppHelper.copyToClipboard(ctx, "Path", childRel);
                    Toast.makeText(ctx, "Copied " + childRel, Toast.LENGTH_SHORT).show();
                });
                o.add(R.drawable.msg_delete, "Delete File", true, () -> {
                    AuraAiWorkspace.deleteFile(ctx, childRel);
                    listView.adapter.update(true);
                });
                o.setGravity(Gravity.RIGHT).show();
            }
        }
    }

    private void promptFilter(Context ctx) {
        EditText et = AuraUiHelper.createStyledInput(ctx, "Filter by filename...", searchQuery, false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Search Folder");
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Filter", (d, w) -> {
            searchQuery = et.getText().toString().trim();
            listView.adapter.update(true);
        });
        b.setNeutralButton("Reset", (d, w) -> {
            searchQuery = "";
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void promptNewFile(Context ctx) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Filename (e.g. notes.md or index.html)", "", false);
        EditText contentEt = AuraUiHelper.createStyledInput(ctx, "Initial file content (optional)...", "", true);
        contentEt.setTypeface(Typeface.MONOSPACE);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New Workspace File");
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt, contentEt));
        b.setPositiveButton("Create", (d, w) -> {
            String rawName = nameEt.getText().toString().trim().replace('\\', '/');
            while (rawName.startsWith("/")) rawName = rawName.substring(1);
            if (rawName.isEmpty()) return;
            String rel = TextUtils.isEmpty(currentRelDir) ? rawName : (currentRelDir + "/" + rawName);
            AuraAiWorkspace.EditResult er = AuraAiWorkspace.writeFile(ctx, rel, contentEt.getText().toString());
            Toast.makeText(ctx, er.message, Toast.LENGTH_SHORT).show();
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void promptNewFolder(Context ctx) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Folder name (e.g. assets or scripts)", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New Folder");
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt));
        b.setPositiveButton("Create", (d, w) -> {
            String rawName = nameEt.getText().toString().trim().replace('\\', '/').replace("..", "");
            while (rawName.startsWith("/")) rawName = rawName.substring(1);
            if (rawName.isEmpty()) return;
            try {
                String rel = TextUtils.isEmpty(currentRelDir) ? rawName : (currentRelDir + "/" + rawName);
                File dir = AuraAiWorkspace.resolveSafe(ctx, rel);
                if (!dir.exists() && dir.mkdirs()) {
                    Toast.makeText(ctx, "Created folder " + rawName, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(ctx, "Folder ready", Toast.LENGTH_SHORT).show();
                }
                listView.adapter.update(true);
            } catch (Throwable e) {
                Toast.makeText(ctx, "Create failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void promptRenameFile(Context ctx, String relPath, String oldName) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "New filename", oldName, false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Rename File");
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt));
        b.setPositiveButton("Rename", (d, w) -> {
            String nextName = nameEt.getText().toString().trim().replace('/', '_').replace('\\', '_');
            if (TextUtils.isEmpty(nextName) || nextName.equals(oldName)) return;
            try {
                String nextRel = TextUtils.isEmpty(currentRelDir) ? nextName : (currentRelDir + "/" + nextName);
                File src = AuraAiWorkspace.resolveSafe(ctx, relPath);
                File dst = AuraAiWorkspace.resolveSafe(ctx, nextRel);
                if (src.renameTo(dst)) {
                    Toast.makeText(ctx, "Renamed to " + nextName, Toast.LENGTH_SHORT).show();
                    listView.adapter.update(true);
                } else {
                    Toast.makeText(ctx, "Rename failed", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable e) {
                Toast.makeText(ctx, "Rename error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void shareWorkspaceFile(Context ctx, String relPath, String fileName) {
        try {
            String content = AuraAiWorkspace.readFile(ctx, relPath);
            File dl = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dl == null) dl = new File(ctx.getFilesDir(), "cache");
            if (!dl.exists()) dl.mkdirs();
            File tmp = new File(dl, fileName);
            AuraAiWorkspace.writeTextRaw(tmp, content);
            Uri uri = FileProvider.getUriForFile(ctx, ApplicationLoader.getApplicationId() + ".provider", tmp);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.putExtra(Intent.EXTRA_SUBJECT, fileName);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(Intent.createChooser(i, "Share " + fileName));
        } catch (Throwable e) {
            Toast.makeText(ctx, "Share failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void openEditor(Context ctx, String relPath) {
        String content = AuraAiWorkspace.readFile(ctx, relPath);
        int lines = content.isEmpty() ? 0 : content.split("\n", -1).length;
        EditText et = AuraUiHelper.createStyledInput(ctx, "File content...", content, true);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(relPath + " (" + lines + " lines · " + AuraCacheManager.formatBytes(content.length()) + ")");
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Save", (d, w) -> {
            AuraAiWorkspace.writeFile(ctx, relPath, et.getText().toString());
            Toast.makeText(ctx, "Saved " + relPath, Toast.LENGTH_SHORT).show();
            listView.adapter.update(true);
        });
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
