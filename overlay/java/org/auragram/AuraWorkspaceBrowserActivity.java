package org.auragram;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * OpenCode / Antigravity Project File Explorer & Code Editor inside AuraGram.
 * Browse aura_workspace/, read/edit files, 1-tap Undo last edit, or launch HTML in Live Preview Studio.
 */
public class AuraWorkspaceBrowserActivity extends AuraBaseFragment {

    private static final int ID_UP = 1;
    private static final int ID_UNDO = 2;
    private static final int ID_NEW_FILE = 3;
    private static final int ID_FILE_BASE = 100;

    private String currentRelDir;
    private final List<File> entries = new ArrayList<>();

    public AuraWorkspaceBrowserActivity() {
        this("");
    }

    public AuraWorkspaceBrowserActivity(String relDir) {
        this.currentRelDir = relDir != null ? relDir : "";
    }

    @Override
    protected CharSequence getTitle() {
        return TextUtils.isEmpty(currentRelDir) ? "Workspace Files" : currentRelDir;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        entries.clear();

        items.add(UItem.asHeader("aura_workspace/" + currentRelDir));
        items.add(UItem.asButton(ID_NEW_FILE, R.drawable.msg_add, "New File").accent());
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
                for (File f : kids) {
                    if (f.getName().startsWith(".")) continue;
                    entries.add(f);
                }
            }
        } catch (Throwable ignore) {
        }

        if (entries.isEmpty()) {
            items.add(UItem.asShadow("This folder is empty."));
        } else {
            for (int i = 0; i < entries.size(); i++) {
                File f = entries.get(i);
                int icon = f.isDirectory() ? R.drawable.msg_folders : (f.getName().endsWith(".html") ? R.drawable.aura_ic_preview : R.drawable.msg_edit);
                String right = f.isDirectory() ? "Folder" : AuraCacheManager.formatBytes(f.length());
                items.add(UItem.asButton(ID_FILE_BASE + i, icon, f.getName(), right));
            }
            items.add(UItem.asShadow("Tap a folder to open, or tap any file to edit, preview, or delete."));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id == ID_UP) {
            int slash = currentRelDir.lastIndexOf('/');
            currentRelDir = slash > 0 ? currentRelDir.substring(0, slash) : "";
            if (simpleActionBar != null) simpleActionBar.setTitle(getTitle());
            listView.adapter.update(true);
        } else if (item.id == ID_UNDO) {
            Toast.makeText(ctx, AuraAiWorkspace.undoLastEdit(ctx), Toast.LENGTH_LONG).show();
            listView.adapter.update(true);
        } else if (item.id == ID_NEW_FILE) {
            promptNewFile(ctx);
        } else if (item.id >= ID_FILE_BASE && item.id < ID_FILE_BASE + entries.size()) {
            File f = entries.get(item.id - ID_FILE_BASE);
            String childRel = TextUtils.isEmpty(currentRelDir) ? f.getName() : (currentRelDir + "/" + f.getName());
            if (f.isDirectory()) {
                currentRelDir = childRel;
                if (simpleActionBar != null) simpleActionBar.setTitle(getTitle());
                listView.adapter.update(true);
            } else {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                if (f.getName().endsWith(".html")) {
                    o.add(R.drawable.aura_ic_preview, "Open in Live Preview", () -> presentFragment(new AuraPreviewActivity(childRel)));
                }
                o.add(R.drawable.msg_edit, "View / Edit File", () -> openEditor(ctx, childRel));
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

    private void promptNewFile(Context ctx) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Filename (e.g. notes.md or index.html)", "", false);
        EditText contentEt = AuraUiHelper.createStyledInput(ctx, "Initial file content (optional)...", "", true);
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

    private void openEditor(Context ctx, String relPath) {
        EditText et = AuraUiHelper.createStyledInput(ctx, "File content...", AuraAiWorkspace.readFile(ctx, relPath), true);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(relPath);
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
