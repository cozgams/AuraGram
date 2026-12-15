package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Flagship Aura AI Settings Hub (extends AuraBaseFragment for frosted floating glass header).
 */
public class AuraAiSettingsActivity extends AuraBaseFragment {

    private static final int ID_KEYS = 1;
    private static final int ID_MODE = 2;
    private static final int ID_FULL_ACCESS = 3;
    private static final int ID_PROTECT_SECRETS = 4;
    private static final int ID_MAX_STEPS = 5;
    private static final int ID_AUTO_COMPACT = 6;
    private static final int ID_PERSONA = 7;
    private static final int ID_STORE = 8;
    private static final int ID_LOOPS = 9;
    private static final int ID_BRIDGE_URL = 10;
    private static final int ID_BRIDGE_SCRIPT = 11;
    private static final int ID_OPEN_COLAB = 12;
    private static final int ID_OPEN_CLOUDSHELL = 13;
    private static final int ID_PROJECTS = 14;
    private static final int ID_MEMORY = 15;
    private static final int ID_USER_MD = 16;
    private static final int ID_CLOUD_BACKUP = 17;
    private static final int ID_CLOUD_RESTORE = 18;
    private static final int ID_REMOTE_CONTROL = 19;
    private static final int ID_WORKSPACE_BROWSER = 20;
    private static final int ID_TEAM_MODE = 21;

    private boolean cloudBusy = false;

    @Override
    protected CharSequence getTitle() {
        return "Aura AI Settings";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        int keyCount = AuraAiKeyRouter.getEnabledCount(ctx);

        // 0. Status Hero Card
        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.aura_ic_ai,
                0xFF65CAFF,
                0xFF1569CF,
                "Aura AI",
                keyCount > 0 ? (keyCount + " Key(s)") : "Free AI",
                AuraUiHelper.softBlueBg(),
                AuraUiHelper.softBlueText(),
                AuraAiTeam.getModeLabel(ctx) + " · " + AuraAiKeyRouter.PRESETS.length + " live providers"
        )));

        // 1. Models & Remote Access (uniform monochrome icons on every row)
        items.add(UItem.asHeader("Models & Remote Access"));
        items.add(UItem.asButton(ID_KEYS, R.drawable.aura_ic_key, "Providers & API Keys", keyCount > 0 ? (keyCount + " key(s)") : "Free AI"));
        items.add(UItem.asButton(ID_MODE, R.drawable.aura_ic_sparkle, "Default AI Mode", AuraAiAgent.MODE_NAMES[AuraAiAgent.getMode(ctx)]));
        items.add(UItem.asButton(ID_TEAM_MODE, R.drawable.aura_ic_team, "Multi-Model AI Team", AuraAiTeam.getModeLabel(ctx)));
        items.add(UItem.asButton(ID_MAX_STEPS, R.drawable.aura_ic_timer, "Max Autonomous Steps", AuraAiAgent.getMaxSteps(ctx) + " steps"));
        String p = AuraAiAgent.getCustomPersona(ctx);
        items.add(UItem.asButton(ID_PERSONA, R.drawable.msg_edit, "Custom Persona", TextUtils.isEmpty(p) ? "Default" : "Custom"));
        items.add(UItem.asButton(ID_REMOTE_CONTROL, R.drawable.aura_ic_remote, "Remote AI Control", AuraRemoteControl.isRunning() ? "ON" : "Off"));
        items.add(UItem.asShadow("Built-in 3-model free Cloudflare AI works out of the box. Add keys from " + AuraAiKeyRouter.PRESETS.length + " presets or connect Antigravity / OpenCode remotely."));

        // 2. Safety & Context (toggles grouped cleanly in one card)
        items.add(UItem.asHeader("Safety & Context"));
        items.add(UItem.asButtonCheck(ID_FULL_ACCESS, "Full App Access", "Run actions without confirm.").setChecked(AuraAiAgent.isFullAccess(ctx)));
        items.add(UItem.asButtonCheck(ID_PROTECT_SECRETS, "Protect Secret Chats", "Block 777000 & secret chats.").setChecked(AuraAiAgent.isProtectSecrets(ctx)));
        items.add(UItem.asButtonCheck(ID_AUTO_COMPACT, "Auto-Compress AI Context", "Checkpoint context at ~9k tok.").setChecked(AuraAiAgent.isAutoCompact(ctx)));
        items.add(UItem.asShadow(null));

        // 3. Extensions & Compute (uniform monochrome icons on every row)
        items.add(UItem.asHeader("Extensions & Compute"));
        int mcpCount = AuraMcpClient.countEnabledServers(ctx);
        int plugCount = AuraBuiltInPlugins.countEnabled(ctx);
        for (AuraAiWorkspace.CustomPlugin cp : AuraAiWorkspace.loadCustomPlugins(ctx)) {
            if (cp.enabled) plugCount++;
        }
        int skillCount = 0;
        for (File sf : AuraAiWorkspace.listSkillFiles(ctx)) {
            if (AuraAiWorkspace.isSkillEnabled(ctx, sf.getName())) skillCount++;
        }
        items.add(UItem.asButton(ID_STORE, R.drawable.aura_ic_store, "Aura Store · MCP, Plugins & Skills", (mcpCount + plugCount + skillCount) + " active").accent());
        int loopCount = AuraAiWorkspace.loadLoops(ctx).size();
        items.add(UItem.asButton(ID_LOOPS, R.drawable.aura_ic_timer, "Saved Automations (/loop)", loopCount + " saved"));
        String bUrl = AuraAiWorkspace.getRemoteBridgeUrl(ctx);
        items.add(UItem.asButton(ID_BRIDGE_URL, R.drawable.aura_ic_terminal, "Remote Compute Bridge", TextUtils.isEmpty(bUrl) ? "Local sh" : "Connected"));
        items.add(UItem.asButton(ID_BRIDGE_SCRIPT, R.drawable.msg_copy, "Copy Colab Bridge", "Script"));
        items.add(UItem.asButton(ID_OPEN_COLAB, R.drawable.aura_ic_globe, "Open Google Colab", "Browser"));
        items.add(UItem.asButton(ID_OPEN_CLOUDSHELL, R.drawable.aura_ic_cloud, "Open Cloud Shell", "Browser"));
        items.add(UItem.asShadow("Light commands run in local sh at 0 MB idle RAM. Connect a temporary Colab or Cloud Shell bridge for heavy Python/GPU work."));

        // 4. Workspaces & Memory (uniform monochrome icons on every row)
        items.add(UItem.asHeader("Workspaces & Memory"));
        List<File> projs = AuraAiWorkspace.listProjects(ctx);
        items.add(UItem.asButton(ID_PROJECTS, R.drawable.aura_ic_preview, "Mini App Projects", projs.size() + " project(s)"));
        items.add(UItem.asButton(ID_WORKSPACE_BROWSER, R.drawable.msg_folders, "Workspace Files", "Explore"));
        items.add(UItem.asButton(ID_MEMORY, R.drawable.msg_edit, "Workspace MEMORY.md", AuraAiWorkspace.getActiveWorkspace(ctx)));
        items.add(UItem.asButton(ID_USER_MD, R.drawable.aura_ic_sparkle, "Global USER.md", "Preferences"));
        items.add(UItem.asShadow("Auto-Clean never deletes AI projects, sessions, skills, memory, or API keys."));

        // 5. Encrypted AI Cloud Backup
        items.add(UItem.asHeader("Encrypted AI Cloud Backup"));
        items.add(UItem.asButton(ID_CLOUD_BACKUP, R.drawable.aura_ic_cloud_upload, "Backup AI to Cloud", cloudBusy ? "Syncing..." : "AES-256"));
        items.add(UItem.asButton(ID_CLOUD_RESTORE, R.drawable.aura_ic_cloud_download, "Restore AI from Cloud", cloudBusy ? "Restoring..." : "Decrypt"));
        items.add(UItem.asShadow("Encrypts API keys, MCP servers, skills, plugins, loops, and memory locally before uploading to Firebase."));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        switch (item.id) {
            case ID_KEYS:
                presentFragment(new AuraAiKeysActivity());
                break;
            case ID_REMOTE_CONTROL:
                presentFragment(new AuraRemoteControlActivity());
                break;
            case ID_WORKSPACE_BROWSER:
                presentFragment(new AuraWorkspaceBrowserActivity());
                break;
            case ID_MODE: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                int cur = AuraAiAgent.getMode(ctx);
                for (int i = 0; i < AuraAiAgent.MODE_NAMES.length; i++) {
                    final int idx = i;
                    o.addChecked(cur == idx, AuraAiAgent.MODE_NAMES[idx], () -> {
                        AuraAiAgent.setMode(ctx, idx);
                        listView.adapter.update(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_TEAM_MODE: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                int cur = AuraAiTeam.getTeamMode(ctx);
                for (int i = 0; i < AuraAiTeam.TEAM_MODE_LABELS.length; i++) {
                    final int idx = i;
                    o.addChecked(cur == idx, AuraAiTeam.TEAM_MODE_LABELS[idx], () -> {
                        AuraAiTeam.setTeamMode(ctx, idx);
                        listView.adapter.update(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_FULL_ACCESS:
                AuraAiAgent.setFullAccess(ctx, !AuraAiAgent.isFullAccess(ctx));
                listView.adapter.update(true);
                break;
            case ID_PROTECT_SECRETS:
                AuraAiAgent.setProtectSecrets(ctx, !AuraAiAgent.isProtectSecrets(ctx));
                listView.adapter.update(true);
                break;
            case ID_MAX_STEPS: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                int[] choices = new int[]{4, 8, 12, 15};
                int cur = AuraAiAgent.getMaxSteps(ctx);
                for (int c : choices) {
                    o.addChecked(cur == c, c + " steps", () -> {
                        AuraAiAgent.setMaxSteps(ctx, c);
                        listView.adapter.update(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_AUTO_COMPACT:
                AuraAiAgent.setAutoCompact(ctx, !AuraAiAgent.isAutoCompact(ctx));
                listView.adapter.update(true);
                break;
            case ID_PERSONA:
                showEditTextDialog(ctx, "Custom Persona / System Prompt", AuraAiAgent.getCustomPersona(ctx), "e.g. You are a senior Android & Telegram developer...", text -> {
                    AuraAiAgent.setCustomPersona(ctx, text);
                    listView.adapter.update(true);
                });
                break;
            case ID_STORE:
                presentFragment(new AuraAiStoreActivity(AuraAiStoreActivity.TAB_DISCOVER));
                break;
            case ID_LOOPS:
                presentFragment(new AuraAiStoreActivity(AuraAiStoreActivity.TAB_SKILLS));
                break;
            case ID_BRIDGE_URL:
                showBridgeDialog(ctx);
                break;
            case ID_BRIDGE_SCRIPT:
                AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Colab Bridge", AuraAiWorkspace.getColabBridgeScript());
                Toast.makeText(ctx, "Copied Colab / Cloud Shell bridge script to clipboard", Toast.LENGTH_LONG).show();
                break;
            case ID_OPEN_COLAB:
                openExternal(ctx, "https://colab.research.google.com/");
                break;
            case ID_OPEN_CLOUDSHELL:
                openExternal(ctx, "https://shell.cloud.google.com/");
                break;
            case ID_PROJECTS:
                showProjectsDialog(ctx);
                break;
            case ID_MEMORY: {
                String ws = AuraAiWorkspace.getActiveWorkspace(ctx);
                String rel = AuraAiWorkspace.DEFAULT_WORKSPACE.equals(ws) ? "memory/MEMORY.md" : ("projects/" + ws + "/MEMORY.md");
                String cur = AuraAiWorkspace.readFile(ctx, rel);
                if (cur.startsWith("File not found")) cur = "# Project Memory (" + ws + ")\n";
                showEditTextDialog(ctx, "Edit " + rel, cur, "Memory notes...", text -> {
                    AuraAiWorkspace.writeFile(ctx, rel, text);
                    Toast.makeText(ctx, "Saved " + rel, Toast.LENGTH_SHORT).show();
                });
                break;
            }
            case ID_USER_MD: {
                String cur = AuraAiWorkspace.readFile(ctx, "memory/USER.md");
                showEditTextDialog(ctx, "Edit Global USER.md", cur, "Your preferences...", text -> {
                    AuraAiWorkspace.writeFile(ctx, "memory/USER.md", text);
                    Toast.makeText(ctx, "Saved USER.md", Toast.LENGTH_SHORT).show();
                });
                break;
            }
            case ID_CLOUD_BACKUP:
                if (cloudBusy) return;
                cloudBusy = true;
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
                AuraFirebaseCloud.syncAiBackupToCloud(ctx, (ok, msg) -> {
                    cloudBusy = false;
                    Context act = getParentActivity();
                    if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
                break;
            case ID_CLOUD_RESTORE:
                if (cloudBusy) return;
                cloudBusy = true;
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
                AuraFirebaseCloud.restoreAiBackupFromCloud(ctx, (ok, msg) -> {
                    cloudBusy = false;
                    Context act = getParentActivity();
                    if (act != null) Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
                break;
        }
    }

    private void showBridgeDialog(Context ctx) {
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "https://xxxx.trycloudflare.com/exec", AuraAiWorkspace.getRemoteBridgeUrl(ctx), false);
        EditText tokEt = AuraUiHelper.createStyledInput(ctx, "Bridge Bearer Token (optional)", AuraAiWorkspace.getRemoteBridgeToken(ctx), false);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Remote Compute Bridge");
        b.setView(AuraUiHelper.wrapDialogField(ctx, urlEt, tokEt));
        b.setPositiveButton("Save", (d, w) -> {
            AuraAiWorkspace.setRemoteBridge(ctx, urlEt.getText().toString(), tokEt.getText().toString());
            listView.adapter.update(true);
        });
        b.setNeutralButton("Clear", (d, w) -> {
            AuraAiWorkspace.setRemoteBridge(ctx, "", "");
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showProjectsDialog(Context ctx) {
        List<File> projs = AuraAiWorkspace.listProjects(ctx);
        if (projs.isEmpty()) {
            Toast.makeText(ctx, "No projects built yet. Ask Aura AI to build a Mini App or website!", Toast.LENGTH_LONG).show();
            return;
        }
        String[] names = new String[projs.size()];
        for (int i = 0; i < projs.size(); i++) names[i] = projs.get(i).getName();
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Open in Live Preview Studio");
        b.setItems(names, (d, which) -> {
            File f = projs.get(which);
            String rel = f.isDirectory() ? ("projects/" + f.getName() + "/index.html") : ("projects/" + f.getName());
            presentFragment(new AuraPreviewActivity(rel));
        });
        showDialog(b.create());
    }

    private void showEditTextDialog(Context ctx, String title, String initial, String hint, java.util.function.Consumer<String> onSave) {
        EditText et = AuraUiHelper.createStyledInput(ctx, hint, initial, true);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(title);
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Save", (d, w) -> onSave.accept(et.getText().toString()));
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void openExternal(Context ctx, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            ctx.startActivity(i);
        } catch (Throwable e) {
            Toast.makeText(ctx, "Could not open browser", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
