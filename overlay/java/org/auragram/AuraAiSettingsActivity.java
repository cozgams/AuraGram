package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.io.InputStream;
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
    private static final int ID_WS_CLOUD_BACKUP = 22;
    private static final int ID_WS_CLOUD_RESTORE = 23;
    private static final int ID_WS_EXPORT_ZIP = 24;
    private static final int ID_WS_IMPORT_ZIP = 25;
    private static final int ID_NTFY_PUSH = 26;
    private static final int ID_CLOUD_SANDBOX = 27;
    private static final int ID_CLOUD_CRONS = 28;
    private static final int ID_PUBLISHED_SITES = 29;
    private static final int ID_CLOUD_BROWSER = 30;
    private static final int ID_LIVE_TERMINAL = 31;
    private static final int ID_VPS_SSH = 32;
    private static final int ID_PHONE_CONTROL = 33;
    private static final int ID_MCP_CONNECTORS = 34;
    private static final int ID_WORKFLOWS = 35;
    private static final int ID_TRIGGERS = 36;
    private static final int RC_WS_IMPORT_ZIP = 9442;

    private int busyCloudRowId = 0;
    private String pendingAutoOpenSheet;
    private volatile long cachedWorkspaceSize = -1L;

    public AuraAiSettingsActivity() {
        this(null);
    }

    public AuraAiSettingsActivity(String autoOpenSheet) {
        super();
        this.pendingAutoOpenSheet = autoOpenSheet;
    }
    private volatile boolean loadingWorkspaceSize = false;
    private static volatile boolean loadingCrons = false;
    private static volatile boolean loadingSites = false;
    private static final java.util.concurrent.ExecutorService IO_EXEC =
            java.util.concurrent.Executors.newFixedThreadPool(3, r -> {
                Thread t = new Thread(r, "AuraAiSettingsIo");
                t.setDaemon(true);
                return t;
            });

    private static Activity activeParent(BaseFragment frag) {
        if (frag == null) return null;
        Activity act = frag.getParentActivity();
        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return null;
        }
        return act;
    }

    private void safeUpdateList() {
        if (!isFinished && getParentActivity() != null && listView != null && listView.adapter != null) {
            safeUpdateList(true);
        }
    }

    @Override
    protected CharSequence getTitle() {
        return "Aura AI Settings";
    }

    @Override
    public View createView(Context context) {
        View v = super.createView(context);
        refreshWorkspaceSizeAsync();
        return v;
    }

    private void tryOpenAutoSheet(int attempt) {
        if (TextUtils.isEmpty(pendingAutoOpenSheet)) return;
        Activity act = activeParent(this);
        if (act == null || isFinished) return;
        final String target = pendingAutoOpenSheet;
        openAutoSheet(act, target);
        boolean isAsyncTarget = "cloud_crons".equals(target) || "published_sites".equals(target);
        if (isAsyncTarget || getVisibleDialog() != null) {
            pendingAutoOpenSheet = null;
        } else if (attempt < 6) {
            AndroidUtilities.runOnUIThread(() -> tryOpenAutoSheet(attempt + 1), 160);
        } else {
            pendingAutoOpenSheet = null;
        }
    }

    private void openAutoSheet(Activity act, String target) {
        if (act == null || isFinished || TextUtils.isEmpty(target)) return;
        switch (target) {
            case "triggers":
                AuraTriggerEngine.showTriggersSheet(this, act, () -> safeUpdateList(true));
                break;
            case "workflows":
                AuraWorkflowManager.showWorkflowsSheet(this, act, null, () -> safeUpdateList(true));
                break;
            case "loops":
                showLoopsManagerDialog(act);
                break;
            case "cloud_crons":
                showCloudCronsManagerDialog(this, act);
                break;
            case "published_sites":
                showPublishedSitesManagerDialog(this, act);
                break;
        }
    }

    private void refreshWorkspaceSizeAsync() {
        if (loadingWorkspaceSize) return;
        Activity act = getParentActivity();
        Context app = act != null ? act.getApplicationContext() : ApplicationLoader.applicationContext;
        if (app == null) return;
        loadingWorkspaceSize = true;
        IO_EXEC.execute(() -> {
            long sz = 0L;
            try {
                sz = AuraAiWorkspace.computeWorkspaceSize(app);
            } catch (Throwable ignore) {
            }
            final long finalSz = sz;
            loadingWorkspaceSize = false;
            AndroidUtilities.runOnUIThread(() -> {
                cachedWorkspaceSize = finalSz;
                if (activeParent(this) != null && listView != null && listView.adapter != null) {
                    safeUpdateList(false);
                }
            });
        });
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
                0xFF8B5CF6,
                0xFF6366F1,
                "Aura AI",
                keyCount > 0 ? (keyCount + " Key(s)") : "Free AI",
                AuraUiHelper.softBlueBg(),
                AuraUiHelper.softBlueText(),
                AuraAiTeam.getModeLabel(ctx) + " · " + AuraAiKeyRouter.PRESETS.length + " live providers"
        )));

        // 1. Models & Remote Access (native Telegram gradient squircles)
        items.add(UItem.asHeader("Models & Remote Access"));
        items.add(AuraUiHelper.colorRow(ID_KEYS, IconBackgroundColors.ORANGE, R.drawable.aura_ic_key, "Providers & API Keys", keyCount > 0 ? (keyCount + " key(s)") : "Free AI"));
        items.add(AuraUiHelper.colorRow(ID_MODE, IconBackgroundColors.PURPLE, R.drawable.aura_ic_sparkle, "Default AI Mode", AuraAiAgent.MODE_NAMES[AuraAiAgent.getMode(ctx)]));
        items.add(AuraUiHelper.colorRow(ID_TEAM_MODE, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_team, "Multi-Model AI Team", AuraAiTeam.getModeLabel(ctx)));
        items.add(AuraUiHelper.colorRow(ID_MAX_STEPS, IconBackgroundColors.BLUE_LIGHT, R.drawable.aura_ic_timer, "Max Autonomous Steps", AuraAiAgent.getMaxSteps(ctx) + " steps"));
        String p = AuraAiAgent.getCustomPersona(ctx);
        items.add(AuraUiHelper.colorRow(ID_PERSONA, IconBackgroundColors.CYAN, R.drawable.msg_edit, "Custom Persona", TextUtils.isEmpty(p) ? "Default" : "Custom"));
        items.add(AuraUiHelper.colorRow(ID_REMOTE_CONTROL, AuraRemoteControl.isRunning() ? IconBackgroundColors.GREEN : IconBackgroundColors.BLUE, R.drawable.aura_ic_remote, "Remote AI Control", AuraRemoteControl.isRunning() ? "ON" : "Off"));
        items.add(UItem.asShadow("Built-in 16-model free Cloudflare AI works out of the box. Add keys from " + AuraAiKeyRouter.PRESETS.length + " presets or connect Antigravity / OpenCode remotely."));

        // 2. Safety & Context (toggles grouped cleanly in one card)
        items.add(UItem.asHeader("Safety & Context"));
        items.add(UItem.asButtonCheck(ID_FULL_ACCESS, "Full App Access", "Run actions without confirm.").setChecked(AuraAiAgent.isFullAccess(ctx)));
        items.add(UItem.asButtonCheck(ID_PROTECT_SECRETS, "Protect Secret Chats", "Block 777000 & secret chats.").setChecked(AuraAiAgent.isProtectSecrets(ctx)));
        items.add(UItem.asButtonCheck(ID_AUTO_COMPACT, "Auto-Compress AI Context", "Keeps long chats fast and focused.").setChecked(AuraAiAgent.isAutoCompact(ctx)));
        items.add(UItem.asShadow(null));

        // 3. Extensions & Compute
        items.add(UItem.asHeader("Extensions & Compute"));
        int mcpCount = AuraMcpClient.countEnabledServers(ctx);
        int mcpTools = AuraMcpClient.countActiveTools(ctx);
        int plugCount = AuraBuiltInPlugins.countEnabled(ctx);
        for (AuraAiWorkspace.CustomPlugin cp : AuraAiWorkspace.loadCustomPlugins(ctx)) {
            if (cp.enabled) plugCount++;
        }
        int skillCount = 0;
        for (File sf : AuraAiWorkspace.listSkillFiles(ctx)) {
            if (AuraAiWorkspace.isSkillEnabled(ctx, sf.getName())) skillCount++;
        }
        String mcpBadge = mcpCount > 0 ? (mcpCount + " · " + mcpTools + " tools") : "48+ ready";
        items.add(AuraUiHelper.colorRow(ID_MCP_CONNECTORS, IconBackgroundColors.BLUE_ALT, R.drawable.aura_ic_mcp, "MCP Connectors", mcpBadge).accent());
        items.add(AuraUiHelper.colorRow(ID_STORE, IconBackgroundColors.PURPLE, R.drawable.aura_ic_store, "Aura Store · Plugins", (plugCount + skillCount) + " active"));
        items.add(AuraUiHelper.colorRow(ID_CLOUD_BROWSER, IconBackgroundColors.BLUE, R.drawable.aura_ic_globe, "Cloud Browser", AuraCloudBrowserEngine.getEngineShortLabel(ctx)));
        items.add(AuraUiHelper.colorRow(ID_LIVE_TERMINAL, IconBackgroundColors.GRAY, R.drawable.aura_ic_terminal, "Live Terminal", "Local + Cloud"));
        int vpsCount = AuraVpsManager.loadProfiles(ctx).size();
        int liveNodeCount = AuraComputeNodeManager.getCachedNodes().size();
        String vpsVal = liveNodeCount > 0 ? (liveNodeCount + " Live") : (vpsCount > 0 ? (vpsCount + " SSH") : "Colab · VPS");
        items.add(AuraUiHelper.colorRow(ID_VPS_SSH, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_cloud, "VPS & Cloud Nodes", vpsVal));
        items.add(AuraUiHelper.colorRow(ID_PHONE_CONTROL, AuraAccessibilityService.isReady(ctx) ? IconBackgroundColors.GREEN : IconBackgroundColors.ORANGE_DEEP, R.drawable.aura_ic_shield, "Phone Control", AuraAccessibilityService.getStatusSummary(ctx)));
        int loopCount = AuraAiWorkspace.loadLoops(ctx).size();
        items.add(AuraUiHelper.colorRow(ID_LOOPS, IconBackgroundColors.BLUE, R.drawable.aura_ic_timer, "Automations (/loop)", loopCount + " saved"));
        int wfCount = AuraWorkflowManager.loadRecipes(ctx).size();
        items.add(AuraUiHelper.colorRow(ID_WORKFLOWS, IconBackgroundColors.PURPLE, R.drawable.aura_ic_sparkle, "AI Workflows", wfCount + " recipes"));
        int trCount = AuraTriggerEngine.countEnabled(ctx);
        items.add(AuraUiHelper.colorRow(ID_TRIGGERS, trCount > 0 ? IconBackgroundColors.GREEN : IconBackgroundColors.ORANGE_DEEP, R.drawable.aura_ic_remote, "Message Triggers", trCount > 0 ? (trCount + " active") : "Off"));
        items.add(AuraUiHelper.colorRow(ID_CLOUD_CRONS, IconBackgroundColors.CYAN, R.drawable.aura_ic_cloud, "Cloud Automations", "24/7"));
        items.add(AuraUiHelper.colorRow(ID_PUBLISHED_SITES, IconBackgroundColors.GREEN, R.drawable.aura_ic_globe, "Published Live Sites", "HTTPS"));
        String bUrl = AuraAiWorkspace.getRemoteBridgeUrl(ctx);
        if (!TextUtils.isEmpty(bUrl)) {
            items.add(AuraUiHelper.colorRow(ID_BRIDGE_URL, IconBackgroundColors.GRAY, R.drawable.aura_ic_terminal, "Legacy Bridge", "Connected"));
        }
        String ntfyTopic = AuraBuiltInPlugins.getNtfyTopic(ctx);
        String ntfyShort = TextUtils.isEmpty(ntfyTopic) ? "Off" : (ntfyTopic.length() > 14 ? ntfyTopic.substring(0, 13) + "\u2026" : ntfyTopic);
        items.add(AuraUiHelper.colorRow(ID_NTFY_PUSH, IconBackgroundColors.ORANGE_DEEP, R.drawable.aura_ic_remote, "Push Alerts", ntfyShort));
        boolean hasSandbox = !TextUtils.isEmpty(AuraAiWorkspace.getModalSandboxUrl(ctx))
                || !TextUtils.isEmpty(AuraAiWorkspace.getE2bApiKey(ctx))
                || !TextUtils.isEmpty(AuraBuiltInPlugins.getOnlineCompilerApiKey(ctx));
        items.add(AuraUiHelper.colorRow(ID_CLOUD_SANDBOX, IconBackgroundColors.ORANGE, R.drawable.aura_ic_terminal, "Cloud Sandboxes", hasSandbox ? "Configured" : "Modal \u00B7 E2B"));
        items.add(UItem.asShadow("Connect Google Colab GPU, Cloud Shell, Kaggle, or SSH VPS inside VPS & Cloud Nodes, or configure Modal / E2B sandboxes and ntfy.sh alerts."));

        // 4. Workspaces & Memory
        items.add(UItem.asHeader("Workspaces & Memory"));
        List<File> projs = AuraAiWorkspace.listProjects(ctx);
        items.add(AuraUiHelper.colorRow(ID_PROJECTS, IconBackgroundColors.BLUE, R.drawable.aura_ic_preview, "Mini App Projects", projs.size() + " project(s)"));
        items.add(AuraUiHelper.colorRow(ID_WORKSPACE_BROWSER, IconBackgroundColors.CYAN, R.drawable.msg_folders, "Workspace Files", "Explore"));
        String wsName = AuraAiWorkspace.getActiveWorkspace(ctx);
        String wsLabel = AuraAiWorkspace.DEFAULT_WORKSPACE.equals(wsName) ? "General" : wsName;
        String wsShort = wsLabel.length() > 11 ? wsLabel.substring(0, 10) + "\u2026" : wsLabel;
        items.add(AuraUiHelper.colorRow(ID_MEMORY, IconBackgroundColors.PURPLE, R.drawable.msg_edit, "Workspace Memory", wsShort));
        items.add(AuraUiHelper.colorRow(ID_USER_MD, IconBackgroundColors.ORANGE, R.drawable.aura_ic_sparkle, "Global USER.md", "Preferences"));
        items.add(AuraUiHelper.colorRow(ID_WS_EXPORT_ZIP, IconBackgroundColors.GREEN, R.drawable.msg_share, "Export Workspace",
                cachedWorkspaceSize >= 0 ? AuraCacheManager.formatBytes(cachedWorkspaceSize) : "Scanning"));
        items.add(AuraUiHelper.colorRow(ID_WS_IMPORT_ZIP, IconBackgroundColors.BLUE_ALT, R.drawable.msg_add, "Import Workspace", "Restore"));
        items.add(UItem.asShadow("Auto-Clean never deletes AI projects, sessions, skills, memory, or API keys."));

        // 5. Encrypted AI Cloud Backup
        items.add(UItem.asHeader("Encrypted AI Cloud Backup"));
        items.add(AuraUiHelper.colorRow(ID_CLOUD_BACKUP, IconBackgroundColors.BLUE, R.drawable.aura_ic_cloud_upload, "Backup AI Cloud", busyCloudRowId == ID_CLOUD_BACKUP ? "Loading..." : "Encrypted"));
        items.add(AuraUiHelper.colorRow(ID_CLOUD_RESTORE, IconBackgroundColors.GREEN, R.drawable.aura_ic_cloud_download, "Restore AI Cloud", busyCloudRowId == ID_CLOUD_RESTORE ? "Loading..." : "Restore"));
        items.add(AuraUiHelper.colorRow(ID_WS_CLOUD_BACKUP, IconBackgroundColors.CYAN, R.drawable.aura_ic_cloud_upload, "Backup Workspace", busyCloudRowId == ID_WS_CLOUD_BACKUP ? "Loading..." : "Encrypted"));
        items.add(AuraUiHelper.colorRow(ID_WS_CLOUD_RESTORE, IconBackgroundColors.PURPLE, R.drawable.aura_ic_cloud_download, "Restore Workspace", busyCloudRowId == ID_WS_CLOUD_RESTORE ? "Loading..." : "Restore"));
        items.add(UItem.asShadow("Encrypts API keys, MCP servers, skills, plugins, loops, memory, and workspace files locally before uploading to Firebase."));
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
                        safeUpdateList(true);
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
                        safeUpdateList(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_FULL_ACCESS:
                AuraAiAgent.setFullAccess(ctx, !AuraAiAgent.isFullAccess(ctx));
                safeUpdateList(true);
                break;
            case ID_PROTECT_SECRETS:
                AuraAiAgent.setProtectSecrets(ctx, !AuraAiAgent.isProtectSecrets(ctx));
                safeUpdateList(true);
                break;
            case ID_MAX_STEPS: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                int[] choices = new int[]{4, 8, 12, 15};
                int cur = AuraAiAgent.getMaxSteps(ctx);
                for (int c : choices) {
                    o.addChecked(cur == c, c + " steps", () -> {
                        AuraAiAgent.setMaxSteps(ctx, c);
                        safeUpdateList(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_AUTO_COMPACT:
                AuraAiAgent.setAutoCompact(ctx, !AuraAiAgent.isAutoCompact(ctx));
                safeUpdateList(true);
                break;
            case ID_PERSONA:
                showEditTextDialog(ctx, "Custom Persona / System Prompt", AuraAiAgent.getCustomPersona(ctx), "e.g. You are a senior Android & Telegram developer...", text -> {
                    AuraAiAgent.setCustomPersona(ctx, text);
                    safeUpdateList(true);
                });
                break;
            case ID_MCP_CONNECTORS:
                presentFragment(new AuraAiStoreActivity(AuraAiStoreActivity.TAB_CONNECTORS));
                break;
            case ID_STORE:
                presentFragment(new AuraAiStoreActivity(AuraAiStoreActivity.TAB_DISCOVER));
                break;
            case ID_LOOPS:
                showLoopsManagerDialog(ctx);
                break;
            case ID_WORKFLOWS:
                AuraWorkflowManager.showWorkflowsSheet(this, ctx, null, () -> safeUpdateList(true));
                break;
            case ID_TRIGGERS:
                AuraTriggerEngine.showTriggersSheet(this, ctx, () -> safeUpdateList(true));
                break;
            case ID_CLOUD_CRONS:
                showCloudCronsManagerDialog(this, ctx);
                break;
            case ID_PUBLISHED_SITES:
                showPublishedSitesManagerDialog(this, ctx);
                break;
            case ID_BRIDGE_URL:
                showBridgeDialog(ctx);
                break;
            case ID_BRIDGE_SCRIPT:
                AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Colab Bridge", AuraAiWorkspace.getColabBridgeScript());
                AuraUiHelper.showCopyBulletin(this, "Copied Colab / Cloud Shell bridge script");
                break;
            case ID_NTFY_PUSH:
                showNtfyDialog(ctx);
                break;
            case ID_CLOUD_SANDBOX:
                showCloudSandboxDialog(ctx);
                break;
            case ID_CLOUD_BROWSER:
                AuraCloudBrowserActivity.showProvidersSheet(this, ctx, this::safeUpdateList);
                break;
            case ID_LIVE_TERMINAL:
                presentFragment(new AuraTerminalActivity());
                break;
            case ID_VPS_SSH:
                presentFragment(new AuraVpsManagerActivity());
                break;
            case ID_PHONE_CONTROL:
                presentFragment(new AuraPhoneControlActivity());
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
                    AuraAiWorkspace.writeFileInternal(ctx, rel, text, false);
                    AuraUiHelper.showSuccessBulletin(this, "Saved " + rel);
                });
                break;
            }
            case ID_USER_MD: {
                String cur = AuraAiWorkspace.readFile(ctx, "memory/USER.md");
                showEditTextDialog(ctx, "Edit Global USER.md", cur, "Your preferences...", text -> {
                    AuraAiWorkspace.writeFileInternal(ctx, "memory/USER.md", text, false);
                    AuraUiHelper.showSuccessBulletin(this, "Saved USER.md");
                });
                break;
            }
            case ID_CLOUD_BACKUP:
                if (busyCloudRowId != 0) return;
                busyCloudRowId = ID_CLOUD_BACKUP;
                safeUpdateList();
                AuraFirebaseCloud.syncAiBackupToCloud(ctx, (ok, msg) -> {
                    busyCloudRowId = 0;
                    if (activeParent(this) != null) {
                        if (ok) AuraUiHelper.showSuccessBulletin(this, msg);
                        else AuraUiHelper.showErrorBulletin(this, msg);
                    }
                    safeUpdateList();
                });
                break;
            case ID_CLOUD_RESTORE:
                if (busyCloudRowId != 0) return;
                busyCloudRowId = ID_CLOUD_RESTORE;
                safeUpdateList();
                AuraFirebaseCloud.restoreAiBackupFromCloud(ctx, (ok, msg) -> {
                    busyCloudRowId = 0;
                    if (activeParent(this) != null) {
                        if (ok) AuraUiHelper.showSuccessBulletin(this, msg);
                        else AuraUiHelper.showErrorBulletin(this, msg);
                    }
                    safeUpdateList();
                });
                break;
            case ID_WS_CLOUD_BACKUP:
                if (busyCloudRowId != 0) return;
                busyCloudRowId = ID_WS_CLOUD_BACKUP;
                safeUpdateList();
                AuraFirebaseCloud.syncWorkspaceFilesToCloud(ctx, (ok, msg) -> {
                    busyCloudRowId = 0;
                    if (activeParent(this) != null) {
                        if (ok) AuraUiHelper.showSuccessBulletin(this, msg);
                        else AuraUiHelper.showErrorBulletin(this, msg);
                    }
                    safeUpdateList();
                });
                break;
            case ID_WS_CLOUD_RESTORE:
                if (busyCloudRowId != 0) return;
                busyCloudRowId = ID_WS_CLOUD_RESTORE;
                safeUpdateList();
                AuraFirebaseCloud.restoreWorkspaceFilesFromCloud(ctx, (ok, msg) -> {
                    busyCloudRowId = 0;
                    if (activeParent(this) != null) {
                        if (ok) AuraUiHelper.showSuccessBulletin(this, msg);
                        else AuraUiHelper.showErrorBulletin(this, msg);
                    }
                    if (ok) refreshWorkspaceSizeAsync();
                    safeUpdateList();
                });
                break;
            case ID_WS_EXPORT_ZIP:
                exportWorkspaceZipAsync(ctx);
                break;
            case ID_WS_IMPORT_ZIP:
                try {
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    picker.addCategory(Intent.CATEGORY_OPENABLE);
                    picker.setType("*/*");
                    picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
                    startActivityForResult(picker, RC_WS_IMPORT_ZIP);
                } catch (Throwable e) {
                    AuraUiHelper.showErrorBulletin(this, "File picker unavailable on this device");
                }
                break;
        }
    }

    private void showLoopsManagerDialog(Context ctx) {
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Saved Automations (/loop)");
        if (loops.isEmpty()) {
            b.setMessage("No scheduled /loop automations yet.\nBackground jobs run via Android JobScheduler every 15+ min at 0 MB idle RAM.");
        } else {
            CharSequence[] rows = new CharSequence[loops.size()];
            for (int i = 0; i < loops.size(); i++) {
                AuraAiWorkspace.LoopTask t = loops.get(i);
                String state = t.enabled ? "[ON] " : "[OFF] ";
                String prompt = t.prompt != null ? t.prompt.replace('\n', ' ').trim() : "";
                if (prompt.length() > 42) prompt = prompt.substring(0, 42) + "...";
                String stat = !TextUtils.isEmpty(t.lastRunStatus) ? (" · " + t.lastRunStatus) : "";
                String runs = t.runCount > 0 ? (" (" + t.runCount + "x)") : "";
                String last = t.lastRunMs > 0 ? (" · " + AuraVaultMonitor.formatRelativeTime(t.lastRunMs)) : "";
                rows[i] = state + "every " + t.intervalMinutes + "m" + runs + stat + last + " · " + prompt;
            }
            b.setItems(rows, (d, which) -> {
                final String selId = loops.get(which).id;
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeParent(this);
                    if (a != null) showLoopItemActionsDialog(a, selId);
                });
            });
        }
        b.setPositiveButton("+ New Automation", (d, w) -> AndroidUtilities.runOnUIThread(() -> {
            Activity a = activeParent(this);
            if (a != null) promptCreateLoopDialog(a);
        }));
        b.setNegativeButton("Close", null);
        showDialog(b.create());
    }

    private void showLoopItemActionsDialog(Context ctx, String loopId) {
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
        AuraAiWorkspace.LoopTask found = null;
        int foundIdx = -1;
        for (int i = 0; i < loops.size(); i++) {
            if (loopId.equals(loops.get(i).id)) {
                found = loops.get(i);
                foundIdx = i;
                break;
            }
        }
        if (found == null) return;
        final int idx = foundIdx;
        final AuraAiWorkspace.LoopTask task = found;
        CharSequence[] opts = new CharSequence[]{
                task.enabled ? "Pause (Turn OFF)" : "Resume (Turn ON)",
                "Run Now",
                "Edit Automation",
                "View Last Result",
                "Delete Automation"
        };
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("every " + task.intervalMinutes + "m · " + (!TextUtils.isEmpty(task.name) ? task.name : task.id));
        b.setItems(opts, (d, which) -> {
            if (which == 0) {
                AuraAiWorkspace.LoopTask toggled = AuraAiWorkspace.toggleLoopEnabled(ctx, loopId);
                boolean nextEnabled = toggled != null && toggled.enabled;
                AuraUiHelper.showInfoBulletin(this, nextEnabled ? "Automation resumed (runs in background)" : "Automation paused");
                safeUpdateList(true);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeParent(this);
                    if (a != null) showLoopsManagerDialog(a);
                });
            } else if (which == 1) {
                AuraUiHelper.showInfoBulletin(this, "Running automation " + task.id + "...");
                IO_EXEC.execute(() -> {
                    String runRes = AuraAiAgent.runSpecificLoopSync(ctx.getApplicationContext(), task.id);
                    AndroidUtilities.runOnUIThread(() -> {
                        Context act = activeParent(AuraAiSettingsActivity.this);
                        if (act != null) {
                            AlertDialog.Builder rb = new AlertDialog.Builder(act);
                            rb.setTitle("Automation Result · " + task.id);
                            rb.setMessage(runRes);
                            rb.setPositiveButton("OK", null);
                            showDialog(rb.create());
                        }
                        safeUpdateList(true);
                    });
                });
            } else if (which == 2) {
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeParent(this);
                    if (a != null) promptEditLoopDialog(a, task.id);
                });
            } else if (which == 3) {
                final String msg = "Status: " + (TextUtils.isEmpty(task.lastRunStatus) ? "Not run yet" : task.lastRunStatus)
                        + "\nRuns: " + task.runCount
                        + (task.lastRunMs > 0 ? ("\nLast run: " + AuraVaultMonitor.formatRelativeTime(task.lastRunMs)) : "")
                        + "\n\nLast Output:\n" + (TextUtils.isEmpty(task.lastRunOutput) ? "(none)" : task.lastRunOutput);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeParent(this);
                    if (a == null) return;
                    AlertDialog.Builder rb = new AlertDialog.Builder(a);
                    rb.setTitle("Last Run · " + task.id);
                    rb.setMessage(msg);
                    rb.setPositiveButton("Close", null);
                    showDialog(rb.create());
                });
            } else if (which == 4) {
                AuraAiWorkspace.deleteLoop(ctx, loopId);
                AuraUiHelper.showDeleteBulletin(this, "Deleted automation");
                safeUpdateList(true);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeParent(this);
                    if (a != null) showLoopsManagerDialog(a);
                });
            }
        });
        b.setNegativeButton("Back", (d, w) -> AndroidUtilities.runOnUIThread(() -> {
            Activity a = activeParent(this);
            if (a != null) showLoopsManagerDialog(a);
        }));
        showDialog(b.create());
    }

    private void promptEditLoopDialog(Context ctx, String loopId) {
        List<AuraAiWorkspace.LoopTask> loops = AuraAiWorkspace.loadLoops(ctx);
        AuraAiWorkspace.LoopTask found = null;
        for (AuraAiWorkspace.LoopTask t : loops) {
            if (loopId.equals(t.id)) {
                found = t;
                break;
            }
        }
        if (found == null) return;
        final AuraAiWorkspace.LoopTask task = found;
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Name (optional)", task.name != null ? task.name : "", false);
        EditText promptEt = AuraUiHelper.createStyledInput(ctx, "Task prompt", task.prompt != null ? task.prompt : "", true);
        EditText intervalEt = AuraUiHelper.createStyledInput(ctx, "Interval minutes (min 5)", String.valueOf(Math.max(5, task.intervalMinutes)), false);
        intervalEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        android.widget.CheckBox notifyCb = new android.widget.CheckBox(ctx);
        notifyCb.setText("Notify on completion");
        notifyCb.setChecked(task.notifyOnComplete);
        notifyCb.setTextColor(AuraUiHelper.textPrimary());
        LinearLayout body = AuraUiHelper.wrapDialogField(ctx, nameEt, promptEt, intervalEt);
        body.addView(notifyCb);
        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(body);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Edit Automation");
        b.setView(sv);
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog dlg = b.create();
        showDialog(dlg);
        View posBtn = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(v -> {
                String p = promptEt.getText().toString().trim();
                if (TextUtils.isEmpty(p)) {
                    AuraUiHelper.showErrorBulletin(this, "Prompt cannot be empty");
                    return;
                }
                int mins = Math.max(5, task.intervalMinutes);
                try {
                    mins = Math.max(5, Integer.parseInt(intervalEt.getText().toString().trim()));
                } catch (Throwable ignore) {
                }
                List<AuraAiWorkspace.LoopTask> latest = AuraAiWorkspace.loadLoops(ctx);
                for (AuraAiWorkspace.LoopTask t : latest) {
                    if (loopId.equals(t.id)) {
                        t.name = nameEt.getText().toString().trim();
                        t.prompt = p;
                        t.intervalMinutes = mins;
                        t.notifyOnComplete = notifyCb.isChecked();
                        break;
                    }
                }
                AuraAiWorkspace.saveLoops(ctx, latest);
                dlg.dismiss();
                AuraUiHelper.showSuccessBulletin(this, "Updated automation");
                safeUpdateList(true);
                AndroidUtilities.runOnUIThread(() -> {
                    Activity a = activeParent(this);
                    if (a != null) showLoopsManagerDialog(a);
                });
            });
        }
    }

    private void promptCreateLoopDialog(Context ctx) {
        EditText promptEt = AuraUiHelper.createStyledInput(ctx, "Prompt (e.g. Summarize unread)", "", true);
        promptEt.setMinLines(3);
        promptEt.setMaxLines(6);
        EditText intervalEt = AuraUiHelper.createStyledInput(ctx, "Interval minutes (min 5)", "60", false);
        intervalEt.setInputType(InputType.TYPE_CLASS_NUMBER);

        android.widget.ScrollView lpSv = new android.widget.ScrollView(ctx);
        lpSv.addView(AuraUiHelper.wrapDialogField(ctx, promptEt, intervalEt));
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New Scheduled Automation (/loop)");
        b.setView(lpSv);
        b.setPositiveButton("Create", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog lpDlg = b.create();
        showDialog(lpDlg);
        android.view.View lpPos = lpDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (lpPos != null) {
            lpPos.setOnClickListener(v -> {
                String p = promptEt.getText().toString().trim();
                if (TextUtils.isEmpty(p)) {
                    AuraUiHelper.showErrorBulletin(this, "Enter an automation prompt");
                    return;
                }
                int mins = 60;
                try {
                    mins = Math.max(5, Integer.parseInt(intervalEt.getText().toString().trim()));
                } catch (Throwable ignore) {
                }
                lpDlg.dismiss();
                AuraAiWorkspace.addLoop(ctx, p, mins, AuraAiWorkspace.getActiveWorkspace(ctx), true);
                AuraUiHelper.showSuccessBulletin(this, "Scheduled every " + mins + "m");
                safeUpdateList(true);
            });
        }
    }

    private void exportWorkspaceZipAsync(Context ctx) {
        final Context app = ctx.getApplicationContext();
        AuraUiHelper.showInfoBulletin(this, "Exporting AI workspace ZIP...");
        IO_EXEC.execute(() -> {
            try {
                File zip = AuraAiWorkspace.exportWorkspaceZip(app);
                AndroidUtilities.runOnUIThread(() -> {
                    Context act = activeParent(AuraAiSettingsActivity.this);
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
                        AuraUiHelper.showSuccessBulletin(AuraAiSettingsActivity.this, "ZIP saved: " + zip.getName());
                    }
                });
            } catch (Throwable e) {
                AndroidUtilities.runOnUIThread(() -> {
                    Context act = activeParent(AuraAiSettingsActivity.this);
                    if (act != null) AuraUiHelper.showErrorBulletin(AuraAiSettingsActivity.this, "Export failed: " + AuraUiHelper.friendlyNetworkError(e, "Please try again."));
                });
            }
        });
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        if (requestCode == RC_WS_IMPORT_ZIP && resultCode == Activity.RESULT_OK && data != null && data.getData() != null && getParentActivity() != null) {
            Context ctx = getParentActivity();
            final Context app = ctx.getApplicationContext();
            final Uri uri = data.getData();
            AuraUiHelper.showInfoBulletin(this, "Importing workspace ZIP...");
            IO_EXEC.execute(() -> {
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    int count = AuraAiWorkspace.importWorkspaceZip(app, in);
                    AndroidUtilities.runOnUIThread(() -> {
                        Context act = activeParent(AuraAiSettingsActivity.this);
                        if (act != null) {
                            if (count > 0) AuraUiHelper.showSuccessBulletin(AuraAiSettingsActivity.this, "Imported " + count + " workspace file(s)");
                            else AuraUiHelper.showErrorBulletin(AuraAiSettingsActivity.this, "No valid workspace files found in ZIP");
                        }
                        if (count > 0 && !isFinished) refreshWorkspaceSizeAsync();
                        safeUpdateList(true);
                    });
                } catch (Throwable e) {
                    AndroidUtilities.runOnUIThread(() -> {
                        Context act = activeParent(AuraAiSettingsActivity.this);
                        if (act != null) AuraUiHelper.showErrorBulletin(AuraAiSettingsActivity.this, "Import failed: " + AuraUiHelper.friendlyNetworkError(e, "Please try again."));
                    });
                }
            });
        }
    }

    private void showBridgeDialog(Context ctx) {
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "https://xxxx.trycloudflare.com/exec", AuraAiWorkspace.getRemoteBridgeUrl(ctx), false);
        EditText tokEt = AuraUiHelper.createStyledInput(ctx, "Bridge Bearer Token (optional)", AuraAiWorkspace.getRemoteBridgeToken(ctx), false);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Remote Compute Bridge");
        b.setView(AuraUiHelper.wrapDialogField(ctx, urlEt, tokEt));
        b.setPositiveButton("Save", null);
        b.setNeutralButton("Clear", (d, w) -> {
            AuraAiWorkspace.setRemoteBridge(ctx, "", "");
            safeUpdateList(true);
        });
        b.setNegativeButton("Cancel", null);
        AlertDialog brDlg = b.create();
        showDialog(brDlg);
        android.view.View brPos = brDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (brPos != null) {
            brPos.setOnClickListener(v -> {
                String rawUrl = urlEt.getText() != null ? urlEt.getText().toString().trim() : "";
                String tok = tokEt.getText() != null ? tokEt.getText().toString().trim() : "";
                if (!rawUrl.isEmpty() && (!AuraCloudBrowserEngine.isSafePublicUrl(rawUrl) || AuraMcpClient.isBlockedSelfMcpUrl(rawUrl))) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid public https:// Bridge URL (or leave blank)");
                    return;
                }
                brDlg.dismiss();
                AuraAiWorkspace.setRemoteBridge(ctx, rawUrl, tok);
                safeUpdateList(true);
                AuraUiHelper.showSuccessBulletin(this, rawUrl.isEmpty() ? "Cleared Remote Bridge" : "Saved Remote Compute Bridge");
            });
        }
    }

    private void showNtfyDialog(Context ctx) {
        showNtfyDialog(this, ctx, () -> {
            safeUpdateList(true);
        });
    }

    public static void showNtfyDialog(BaseFragment frag, Context ctx, Runnable onUpdated) {
        EditText srvEt = AuraUiHelper.createStyledInput(ctx, "Server URL (https://ntfy.sh)", AuraBuiltInPlugins.getNtfyServerUrl(ctx), false);
        srvEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText topEt = AuraUiHelper.createStyledInput(ctx, "Topic (blank = off, e.g. alerts)", AuraBuiltInPlugins.getNtfyTopic(ctx), false);
        topEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Push Alerts (ntfy.sh)");
        b.setView(AuraUiHelper.wrapDialogField(ctx, srvEt, topEt));
        b.setPositiveButton("Save", null);
        b.setNeutralButton("Test Push", null);
        b.setNegativeButton("Cancel", null);
        if (frag != null) {
            AlertDialog nDlg = b.create();
            frag.showDialog(nDlg);
            android.view.View nPos = nDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
            if (nPos != null) {
                nPos.setOnClickListener(v -> {
                    String srv = srvEt.getText() != null ? srvEt.getText().toString().trim() : "";
                    String top = topEt.getText() != null ? topEt.getText().toString().trim() : "";
                    if (!srv.isEmpty() && !AuraBuiltInPlugins.isValidNtfyServerUrl(srv)) {
                        AuraUiHelper.showErrorBulletin(frag, "Invalid server URL (use http:// or https:// without query/auth)");
                        return;
                    }
                    if (!top.isEmpty() && !AuraBuiltInPlugins.isValidNtfyTopic(top)) {
                        AuraUiHelper.showErrorBulletin(frag, "Topic must be 2-64 letters/numbers/._- (no '..')");
                        return;
                    }
                    nDlg.dismiss();
                    AuraBuiltInPlugins.setNtfyConfig(ctx, srv.isEmpty() ? AuraBuiltInPlugins.DEFAULT_NTFY_SERVER : srv, top);
                    AuraUiHelper.showSuccessBulletin(frag, top.isEmpty() ? "Push alerts turned off" : ("Saved ntfy topic: " + top));
                    if (onUpdated != null) onUpdated.run();
                });
            }
            android.view.View nNeu = nDlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
            if (nNeu != null) {
                nNeu.setOnClickListener(v -> {
                    String srv = srvEt.getText() != null ? srvEt.getText().toString().trim() : "";
                    String top = topEt.getText() != null ? topEt.getText().toString().trim() : "";
                    if (!srv.isEmpty() && !AuraBuiltInPlugins.isValidNtfyServerUrl(srv)) {
                        AuraUiHelper.showErrorBulletin(frag, "Invalid server URL (use http:// or https://)");
                        return;
                    }
                    if (!AuraBuiltInPlugins.isValidNtfyTopic(top)) {
                        AuraUiHelper.showErrorBulletin(frag, "Enter a valid ntfy topic (2-64 chars) before testing");
                        return;
                    }
                    nDlg.dismiss();
                    AuraBuiltInPlugins.setNtfyConfig(ctx, srv.isEmpty() ? AuraBuiltInPlugins.DEFAULT_NTFY_SERVER : srv, top);
                    if (onUpdated != null) onUpdated.run();
                    AuraUiHelper.showInfoBulletin(frag, "Sending test push...");
                    final Context app = ctx.getApplicationContext();
                    IO_EXEC.execute(() -> {
                        String res = AuraBuiltInPlugins.sendNtfyPush(app, top, "AuraGram AI Test", "Cross-device ntfy push alerts active!", "default");
                        AndroidUtilities.runOnUIThread(() -> {
                            Activity act = activeParent(frag);
                            if (act != null) {
                                if (res.startsWith("ERROR") || res.startsWith("Push failed")) AuraUiHelper.showErrorBulletin(frag, res);
                                else AuraUiHelper.showSuccessBulletin(frag, res);
                            }
                        });
                    });
                });
            }
        }
    }

    private void showCloudSandboxDialog(Context ctx) {
        showCloudSandboxDialog(this, ctx, () -> {
            safeUpdateList(true);
        });
    }

    public static void showCloudSandboxDialog(BaseFragment frag, Context ctx, Runnable onUpdated) {
        EditText modalUrlEt = AuraUiHelper.createStyledInput(ctx, "Modal endpoint URL ($30/mo free)", AuraAiWorkspace.getModalSandboxUrl(ctx), false);
        modalUrlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText modalTokEt = AuraUiHelper.createStyledInput(ctx, "Modal Bearer token (optional)", AuraAiWorkspace.getModalSandboxToken(ctx), false);
        modalTokEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText e2bKeyEt = AuraUiHelper.createStyledInput(ctx, "E2B API key (e2b_...)", AuraAiWorkspace.getE2bApiKey(ctx), false);
        e2bKeyEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText ocKeyEt = AuraUiHelper.createStyledInput(ctx, "OnlineCompiler API key (optional)", AuraBuiltInPlugins.getOnlineCompilerApiKey(ctx), false);
        ocKeyEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(AuraUiHelper.wrapDialogField(ctx, modalUrlEt, modalTokEt, e2bKeyEt, ocKeyEt));

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Cloud Sandboxes (Modal / E2B / OC)");
        b.setView(scroll);
        b.setPositiveButton("Save", null);
        b.setNeutralButton("Copy Modal Script", (d, w) -> {
            AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Modal Sandbox", AuraAiWorkspace.getModalBridgeScript());
            AuraUiHelper.showCopyBulletin(frag, "Copied aura_modal_bridge.py ($30/mo free)");
        });
        b.setNegativeButton("Cancel", null);
        if (frag != null) {
            AlertDialog sbDlg = b.create();
            frag.showDialog(sbDlg);
            android.view.View sbPos = sbDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
            if (sbPos != null) {
                sbPos.setOnClickListener(v -> {
                    String mUrl = modalUrlEt.getText() != null ? modalUrlEt.getText().toString().trim() : "";
                    String mTok = modalTokEt.getText() != null ? modalTokEt.getText().toString().trim() : "";
                    String eKey = e2bKeyEt.getText() != null ? e2bKeyEt.getText().toString().trim() : "";
                    String ocKey = ocKeyEt.getText() != null ? ocKeyEt.getText().toString().trim() : "";
                    if (!mUrl.isEmpty() && ((!mUrl.startsWith("http://") && !mUrl.startsWith("https://"))
                            || AuraMcpClient.isBlockedSelfMcpUrl(mUrl)
                            || !AuraCloudBrowserEngine.isSafePublicUrl(mUrl))) {
                        AuraUiHelper.showErrorBulletin(frag, "Enter a valid public http(s):// Modal URL (or leave blank)");
                        return;
                    }
                    sbDlg.dismiss();
                    AuraAiWorkspace.setModalSandbox(ctx, mUrl, mTok);
                    AuraAiWorkspace.setE2bApiKey(ctx, eKey);
                    AuraBuiltInPlugins.setOnlineCompilerApiKey(ctx, ocKey);
                    AuraUiHelper.showSuccessBulletin(frag, (mUrl.isEmpty() && eKey.isEmpty() && ocKey.isEmpty()) ? "Cleared cloud sandbox credentials" : "Saved cloud sandbox settings");
                    if (onUpdated != null) onUpdated.run();
                });
            }
        }
    }

    private static String optJsonStr(org.json.JSONObject o, String key, String fallback) {
        if (o == null || o.isNull(key)) return fallback;
        String v = o.optString(key, fallback);
        return v != null ? v : fallback;
    }

    public static void showCloudCronsManagerDialog(final BaseFragment frag, final Context ctx) {
        if (frag == null || ctx == null || loadingCrons) return;
        loadingCrons = true;
        AuraUiHelper.showInfoBulletin(frag, "Loading 24/7 Cloud Automations...");
        final Context app = ctx.getApplicationContext();
        IO_EXEC.execute(() -> {
            boolean posted = false;
            try {
            org.json.JSONArray arr = null;
            String err = "";
            try {
                arr = AuraAiKeyRouter.listCloudCronsJsonSync(app);
            } catch (Throwable e) {
                err = AuraUiHelper.friendlyNetworkError(e, "Could not load cloud automations");
            }
            final org.json.JSONArray fArr = arr;
            final String fErr = err;
            AndroidUtilities.runOnUIThread(() -> {
                loadingCrons = false;
                Activity act = activeParent(frag);
                if (act == null) return;
                final List<org.json.JSONObject> validItems = new ArrayList<>();
                if (fArr != null) {
                    for (int i = 0; i < fArr.length(); i++) {
                        org.json.JSONObject c = fArr.optJSONObject(i);
                        if (c != null) validItems.add(c);
                    }
                }
                AlertDialog.Builder b = new AlertDialog.Builder(act);
                b.setTitle("24/7 Cloud Automations");
                if (!TextUtils.isEmpty(fErr)) {
                    b.setMessage("Could not load cloud automations: " + fErr);
                } else if (validItems.isEmpty()) {
                    b.setMessage("No 24/7 cloud triggers yet.\nThese run in Cloudflare every 15+ min even when your phone is OFF, pushing alerts via ntfy.sh.");
                } else {
                    CharSequence[] rows = new CharSequence[validItems.size()];
                    for (int i = 0; i < validItems.size(); i++) {
                        org.json.JSONObject c = validItems.get(i);
                        String cId = optJsonStr(c, "id", "");
                        String cName = optJsonStr(c, "name", cId);
                        if (TextUtils.isEmpty(cName)) cName = cId;
                        String cType = optJsonStr(c, "job_type", "");
                        String cStatus = optJsonStr(c, "last_status", "Scheduled");
                        if (TextUtils.isEmpty(cStatus)) cStatus = "Scheduled";
                        rows[i] = cName
                                + " (" + cType + " · " + c.optInt("interval_minutes") + "m)\n"
                                + cStatus;
                    }
                    b.setItems(rows, (d, which) -> {
                        if (which < 0 || which >= validItems.size()) return;
                        org.json.JSONObject item = validItems.get(which);
                        final String cid = optJsonStr(item, "id", "");
                        final String cname = optJsonStr(item, "name", cid);
                        AndroidUtilities.runOnUIThread(() -> {
                            Activity a1 = activeParent(frag);
                            if (a1 == null) return;
                            CharSequence[] acts = new CharSequence[]{"Run Now", "Delete Trigger"};
                            AlertDialog.Builder ab = new AlertDialog.Builder(a1);
                            ab.setTitle(cname);
                            ab.setItems(acts, (d2, w2) -> {
                                if (w2 == 0) {
                                    AuraUiHelper.showInfoBulletin(frag, "Running " + cname + "...");
                                    IO_EXEC.execute(() -> {
                                        String res = AuraAiKeyRouter.runCloudCronSync(app, cid);
                                        AndroidUtilities.runOnUIThread(() -> {
                                            Activity a2 = activeParent(frag);
                                            if (a2 == null) return;
                                            AlertDialog.Builder rb = new AlertDialog.Builder(a2);
                                            rb.setTitle(cname + " Result");
                                            rb.setMessage(res);
                                            rb.setPositiveButton("OK", null);
                                            frag.showDialog(rb.create());
                                        });
                                    });
                                } else {
                                    AndroidUtilities.runOnUIThread(() -> {
                                        Activity a2 = activeParent(frag);
                                        if (a2 == null) return;
                                        AlertDialog.Builder cb = new AlertDialog.Builder(a2);
                                        cb.setTitle("Delete Trigger?");
                                        cb.setMessage("Remove 24/7 cloud automation \"" + cname + "\"?");
                                        cb.setPositiveButton("Delete", (d3, w3) -> {
                                            IO_EXEC.execute(() -> {
                                                String res = AuraAiKeyRouter.deleteCloudCronSync(app, cid);
                                                AndroidUtilities.runOnUIThread(() -> {
                                                    Activity a3 = activeParent(frag);
                                                    if (a3 == null) return;
                                                    if (res.startsWith("ERROR:")) AuraUiHelper.showErrorBulletin(frag, res);
                                                    else AuraUiHelper.showDeleteBulletin(frag, res);
                                                    if (!res.startsWith("ERROR:")) {
                                                        showCloudCronsManagerDialog(frag, a3);
                                                    }
                                                });
                                            });
                                        });
                                        cb.setNegativeButton("Cancel", null);
                                        cb.makeRed(AlertDialog.BUTTON_POSITIVE);
                                        frag.showDialog(cb.create());
                                    });
                                }
                            });
                            ab.setNegativeButton("Close", null);
                            frag.showDialog(ab.create());
                        });
                    });
                }
                b.setPositiveButton("+ New Trigger", (d, w) -> AndroidUtilities.runOnUIThread(() -> {
                    Activity a1 = activeParent(frag);
                    if (a1 != null) promptCreateCloudCronDialog(frag, a1);
                }));
                b.setNegativeButton("Close", null);
                frag.showDialog(b.create());
            });
            posted = true;
            } finally {
                if (!posted) loadingCrons = false;
            }
        });
    }

    private static void promptCreateCloudCronDialog(final BaseFragment frag, final Context ctx) {
        final String[] types = new String[]{"crypto_alert", "url_watch", "ai_digest"};
        final int[] typeIdx = new int[]{0};
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Trigger Name (e.g. TON Alert)", "", false);
        EditText targetEt = AuraUiHelper.createStyledInput(ctx, "Target (e.g. ton OR https://...)", "", false);
        EditText condEt = AuraUiHelper.createStyledInput(ctx, "Condition (above:1 / contains:)", "", false);
        EditText topicEt = AuraUiHelper.createStyledInput(ctx, "ntfy.sh Topic (for alerts)", AuraBuiltInPlugins.getNtfyTopic(ctx), false);
        EditText minEt = AuraUiHelper.createStyledInput(ctx, "Interval min (15..1440)", "60", false);
        minEt.setInputType(InputType.TYPE_CLASS_NUMBER);

        final android.widget.TextView typeBtn = new android.widget.TextView(ctx);
        typeBtn.setText("Type: " + types[0] + " (tap to switch)");
        typeBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13);
        typeBtn.setTypeface(AndroidUtilities.bold());
        typeBtn.setTextColor(AuraUiHelper.softBlueText());
        typeBtn.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
        typeBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(12), AndroidUtilities.dp(9));
        typeBtn.setOnClickListener(v -> {
            typeIdx[0] = (typeIdx[0] + 1) % types.length;
            typeBtn.setText("Type: " + types[typeIdx[0]] + " (tap to switch)");
        });

        LinearLayout box = AuraUiHelper.wrapDialogField(ctx, nameEt, targetEt, condEt, topicEt, minEt);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = AndroidUtilities.dp(10);
        box.addView(typeBtn, lp);
        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("New 24/7 Cloud Automation");
        b.setView(sv);
        b.setPositiveButton("Create", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog crDlg = b.create();
        frag.showDialog(crDlg);
        android.view.View crPos = crDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (crPos != null) {
            crPos.setOnClickListener(v -> {
                String n = nameEt.getText() != null ? nameEt.getText().toString().trim() : "";
                String tg = targetEt.getText() != null ? targetEt.getText().toString().trim() : "";
                String cd = condEt.getText() != null ? condEt.getText().toString().trim() : "";
                String tp = topicEt.getText() != null ? topicEt.getText().toString().trim() : "";
                String jType = types[typeIdx[0]];

                if (n.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(frag, "Enter a trigger name");
                    return;
                }
                if (tg.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(frag, "Enter a target (coin ID for crypto_alert, or https:// URL for url_watch / ai_digest)");
                    return;
                }
                if (("url_watch".equals(jType) || "ai_digest".equals(jType))
                        && !tg.startsWith("http://") && !tg.startsWith("https://")) {
                    AuraUiHelper.showErrorBulletin(frag, jType + " target must start with http:// or https://");
                    return;
                }
                if ("url_watch".equals(jType) && !cd.isEmpty() && cd.toLowerCase(java.util.Locale.US).startsWith("contains:")
                        && cd.substring(9).trim().isEmpty()) {
                    AuraUiHelper.showErrorBulletin(frag, "Enter search text after 'contains:' (or leave condition blank)");
                    return;
                }
                if ("crypto_alert".equals(jType) && !cd.isEmpty()) {
                    String lowerCd = cd.toLowerCase(java.util.Locale.US);
                    if (!lowerCd.startsWith("above:") && !lowerCd.startsWith("below:")) {
                        AuraUiHelper.showErrorBulletin(frag, "Condition must be empty or 'above:<price>' / 'below:<price>'");
                        return;
                    }
                    String numPart = lowerCd.substring(6).trim();
                    try {
                        double vNum = Double.parseDouble(numPart);
                        if (Double.isNaN(vNum) || Double.isInfinite(vNum) || vNum <= 0d) throw new NumberFormatException();
                    } catch (Throwable ex) {
                        AuraUiHelper.showErrorBulletin(frag, "Enter a valid positive number after above:/below:");
                        return;
                    }
                }
                if (!tp.isEmpty() && !AuraBuiltInPlugins.isValidNtfyTopic(tp)) {
                    AuraUiHelper.showErrorBulletin(frag, "ntfy topic must be 2-64 letters/numbers/._- (no '..')");
                    return;
                }
                crDlg.dismiss();
                int mins = 60;
                try {
                    mins = Math.min(1440, Math.max(15, Integer.parseInt(minEt.getText().toString().trim())));
                } catch (Throwable ignore) {
                }
                final Context app = ctx.getApplicationContext();
                final int fMins = mins;
                IO_EXEC.execute(() -> {
                    String res = AuraAiKeyRouter.createCloudCronSync(app, n, jType, tg, cd, tp, fMins);
                    AndroidUtilities.runOnUIThread(() -> {
                        Activity act = activeParent(frag);
                        if (act == null) return;
                        if (res.startsWith("ERROR:")) AuraUiHelper.showErrorBulletin(frag, res);
                        else AuraUiHelper.showSuccessBulletin(frag, res);
                        if (!res.startsWith("ERROR:")) {
                            showCloudCronsManagerDialog(frag, act);
                        }
                    });
                });
            });
        }
    }

    public static void showPublishedSitesManagerDialog(final BaseFragment frag, final Context ctx) {
        if (frag == null || ctx == null || loadingSites) return;
        loadingSites = true;
        AuraUiHelper.showInfoBulletin(frag, "Loading Published Sites...");
        final Context app = ctx.getApplicationContext();
        IO_EXEC.execute(() -> {
            boolean posted = false;
            try {
            org.json.JSONArray arr = null;
            String err = "";
            try {
                arr = AuraAiKeyRouter.listSitesJsonSync(app);
            } catch (Throwable e) {
                err = AuraUiHelper.friendlyNetworkError(e, "Could not load published sites");
            }
            final org.json.JSONArray fArr = arr;
            final String fErr = err;
            AndroidUtilities.runOnUIThread(() -> {
                loadingSites = false;
                Activity act = activeParent(frag);
                if (act == null) return;
                final List<org.json.JSONObject> validSites = new ArrayList<>();
                if (fArr != null) {
                    for (int i = 0; i < fArr.length(); i++) {
                        org.json.JSONObject s = fArr.optJSONObject(i);
                        if (s != null) validSites.add(s);
                    }
                }
                AlertDialog.Builder b = new AlertDialog.Builder(act);
                b.setTitle("Live Published Sites");
                if (!TextUtils.isEmpty(fErr)) {
                    b.setMessage("Could not load sites: " + fErr);
                } else if (validSites.isEmpty()) {
                    b.setMessage("No published sites yet.\nOpen any Mini App in Live Preview Studio and tap the Cloud Upload button to publish it live to HTTPS!");
                } else {
                    CharSequence[] rows = new CharSequence[validSites.size()];
                    for (int i = 0; i < validSites.size(); i++) {
                        org.json.JSONObject s = validSites.get(i);
                        String slug = optJsonStr(s, "slug", "");
                        String title = optJsonStr(s, "title", slug);
                        if (TextUtils.isEmpty(title)) title = slug;
                        rows[i] = title + "\n" + optJsonStr(s, "url", "");
                    }
                    b.setItems(rows, (d, which) -> {
                        if (which < 0 || which >= validSites.size()) return;
                        org.json.JSONObject s = validSites.get(which);
                        final String siteUrl = optJsonStr(s, "url", "");
                        final String slug = optJsonStr(s, "slug", "");
                        final String title = optJsonStr(s, "title", slug);
                        AndroidUtilities.runOnUIThread(() -> {
                            Activity a1 = activeParent(frag);
                            if (a1 == null) return;
                            CharSequence[] acts = new CharSequence[]{"Open in Browser", "Copy Live URL", "Delete Site"};
                            AlertDialog.Builder ab = new AlertDialog.Builder(a1);
                            ab.setTitle(title);
                            ab.setItems(acts, (d2, w2) -> {
                                if (w2 == 0) {
                                    try {
                                        a1.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(siteUrl)));
                                    } catch (Throwable ignore) {
                                        AuraUiHelper.showErrorBulletin(frag, "No browser available to open URL");
                                    }
                                } else if (w2 == 1) {
                                    AuraWebAppHelper.copyToClipboard(a1, "Published URL", siteUrl);
                                    AuraUiHelper.showCopyBulletin(frag, "Copied live site URL");
                                } else {
                                    AndroidUtilities.runOnUIThread(() -> {
                                        Activity a2 = activeParent(frag);
                                        if (a2 == null) return;
                                        AlertDialog.Builder cb = new AlertDialog.Builder(a2);
                                        cb.setTitle("Delete Published Site?");
                                        cb.setMessage("Unpublish \"" + title + "\" (" + slug + ") from Cloudflare Hub?");
                                        cb.setPositiveButton("Delete", (d3, w3) -> {
                                            IO_EXEC.execute(() -> {
                                                String res = AuraAiKeyRouter.deleteSiteSync(app, slug);
                                                AndroidUtilities.runOnUIThread(() -> {
                                                    Activity a3 = activeParent(frag);
                                                    if (a3 == null) return;
                                                    if (res.startsWith("ERROR:")) AuraUiHelper.showErrorBulletin(frag, res);
                                                    else AuraUiHelper.showDeleteBulletin(frag, res);
                                                    if (!res.startsWith("ERROR:")) {
                                                        showPublishedSitesManagerDialog(frag, a3);
                                                    }
                                                });
                                            });
                                        });
                                        cb.setNegativeButton("Cancel", null);
                                        cb.makeRed(AlertDialog.BUTTON_POSITIVE);
                                        frag.showDialog(cb.create());
                                    });
                                }
                            });
                            ab.setNegativeButton("Close", null);
                            frag.showDialog(ab.create());
                        });
                    });
                }
                b.setPositiveButton("Close", null);
                frag.showDialog(b.create());
            });
            posted = true;
            } finally {
                if (!posted) loadingSites = false;
            }
        });
    }

    private void showProjectsDialog(Context ctx) {
        List<File> projs = AuraAiWorkspace.listProjects(ctx);
        if (projs.isEmpty()) {
            AuraUiHelper.showInfoBulletin(this, "No projects built yet — ask Aura AI to build a Mini App or site!");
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

    private void showEditTextDialog(Context ctx, String title, String initial, String hint, org.telegram.messenger.Utilities.Callback<String> onSave) {
        EditText et = AuraUiHelper.createStyledInput(ctx, hint, initial, true);
        et.setMaxLines(10);
        android.widget.ScrollView sv = new android.widget.ScrollView(ctx);
        sv.addView(AuraUiHelper.wrapDialogField(ctx, et));
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(title);
        b.setView(sv);
        b.setPositiveButton("Save", (d, w) -> onSave.run(et.getText().toString()));
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void openExternal(Context ctx, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            ctx.startActivity(i);
        } catch (Throwable e) {
            AuraUiHelper.showErrorBulletin(this, "Could not open browser");
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        safeUpdateList(true);
        refreshWorkspaceSizeAsync();
        if (!TextUtils.isEmpty(pendingAutoOpenSheet)) {
            AndroidUtilities.runOnUIThread(() -> tryOpenAutoSheet(0), 380);
        }
    }

    @Override
    public void onFragmentDestroy() {
        pendingAutoOpenSheet = null;
        super.onFragmentDestroy();
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
