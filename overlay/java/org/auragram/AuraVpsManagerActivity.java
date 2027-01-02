package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.List;

/**
 * AuraGram v41 Flagship VPS & Cloud Compute Nodes Screen (native Telegram 13.4.6 AuraBaseFragment).
 *
 * Unifies:
 * 1. Live 1-Line Cloud Compute Nodes (Google Colab GPU, Google Cloud Shell, Kaggle, Codespaces, VPS)
 *    — zero SSH ports, zero public IP, zero pip install.
 * 2. Saved Encrypted SSH2 + SFTP Servers (Instabox, Cloud VPS, Linux PC).
 */
public class AuraVpsManagerActivity extends AuraBaseFragment {

    private static final int ID_ONE_LINE_CONNECT = 1;
    private static final int ID_REFRESH_NODES = 2;
    private static final int ID_ADD_SERVER = 3;
    private static final int ID_OPEN_TERMINAL = 4;
    private static final int ID_NODE_BASE = 200;
    private static final int ID_SERVER_BASE = 400;

    private List<AuraComputeNodeManager.NodeInfo> liveNodes = new ArrayList<>();
    private List<AuraVpsManager.VpsProfile> cachedServers = new ArrayList<>();
    private volatile boolean refreshingNodes = false;
    private volatile boolean hasFetchedNodes = false;

    @Override
    protected CharSequence getTitle() {
        return "VPS & Cloud Nodes";
    }

    @Override
    public View createView(Context context) {
        View v = super.createView(context);
        refreshLiveNodesAsync(context, false);
        return v;
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshLiveNodesAsync(getParentActivity(), false);
    }

    private void refreshLiveNodesAsync(Context ctx, boolean showToast) {
        if (refreshingNodes || ctx == null) return;
        refreshingNodes = true;
        safeUpdateList(true);
        final Context app = ctx.getApplicationContext();
        Thread refreshThread = new Thread(() -> {
            List<AuraComputeNodeManager.NodeInfo> fetched = AuraComputeNodeManager.fetchNodesSync(app);
            boolean ok = AuraComputeNodeManager.wasLastFetchOk();
            refreshingNodes = false;
            hasFetchedNodes = true;
            AndroidUtilities.runOnUIThread(() -> {
                if (ok) {
                    liveNodes = fetched != null ? fetched : new ArrayList<>();
                }
                safeUpdateList(true);
                if (showToast && !isFinished && getParentActivity() != null) {
                    if (!ok) {
                        AuraUiHelper.showErrorBulletin(this, "Could not reach Cloud Hub · check internet");
                    } else {
                        AuraUiHelper.showInfoBulletin(this, liveNodes.isEmpty()
                                ? "No Cloud Nodes online yet · tap 1-Line Connect"
                                : (liveNodes.size() + " Cloud Node(s) online"));
                    }
                }
            });
        }, "AuraNodesRefresh");
        refreshThread.setDaemon(true);
        refreshThread.start();
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        cachedServers = AuraVpsManager.loadProfiles(ctx);
        if (!hasFetchedNodes && liveNodes.isEmpty()) {
            liveNodes = AuraComputeNodeManager.getCachedNodes();
        }
        String defId = AuraVpsManager.getDefaultProfileId(ctx);
        int total = liveNodes.size() + cachedServers.size();
        String badge = !liveNodes.isEmpty()
                ? (liveNodes.size() + " Live")
                : (cachedServers.size() + " SSH");

        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.aura_ic_terminal,
                0xFF0EA5E9,
                0xFF2563EB,
                "Cloud Nodes & VPS",
                badge,
                !liveNodes.isEmpty() ? AuraUiHelper.softGreenBg() : (total > 0 ? AuraUiHelper.softBlueBg() : AuraUiHelper.softGrayBg()),
                !liveNodes.isEmpty() ? AuraUiHelper.softGreenText() : (total > 0 ? AuraUiHelper.softBlueText() : AuraUiHelper.softGrayText()),
                "Connect Colab GPU, Cloud Shell, or SSH VPS for AI & Linux."
        )));

        // Section 1: 1-Line Cloud Compute Nodes (No SSH ports / No public IP)
        items.add(UItem.asHeader("Cloud Compute Nodes (Colab · Shell)"));
        items.add(AuraUiHelper.colorRow(ID_ONE_LINE_CONNECT, IconBackgroundColors.GREEN, R.drawable.aura_ic_cloud, "1-Line Connect", "Colab · Shell").accent());
        items.add(AuraUiHelper.colorRow(ID_REFRESH_NODES, IconBackgroundColors.CYAN, R.drawable.aura_ic_remote,
                "Online Nodes", refreshingNodes ? "Checking..." : (liveNodes.size() + " online")));
        for (int i = 0; i < liveNodes.size(); i++) {
            AuraComputeNodeManager.NodeInfo n = liveNodes.get(i);
            String label = n.name;
            if (label.length() > 15) label = label.substring(0, 14) + "\u2026";
            String right;
            if (!TextUtils.isEmpty(n.liveBrowserUrl)) right = "Chrome";
            else if (n.capabilities.contains("lightpanda")) right = "Lightpanda";
            else {
                right = n.shortSpecBadge();
                if (right.length() > 11) right = right.substring(0, 10) + "\u2026";
            }
            items.add(AuraUiHelper.colorRow(
                    ID_NODE_BASE + i,
                    !TextUtils.isEmpty(n.gpu) ? IconBackgroundColors.PURPLE : IconBackgroundColors.GREEN,
                    R.drawable.aura_ic_terminal,
                    label,
                    right
            ));
        }
        items.add(UItem.asShadow("Paste 1 line in Google Colab, Cloud Shell, Kaggle, Codespaces, or any Linux VPS. Zero SSH ports or pip installs needed."));

        // Section 2: Quick Actions & Saved SSH Servers
        items.add(UItem.asHeader("SSH Servers & Terminal"));
        items.add(AuraUiHelper.colorRow(ID_OPEN_TERMINAL, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_terminal, "Live Terminal", "Local · Cloud"));
        items.add(AuraUiHelper.colorRow(ID_ADD_SERVER, IconBackgroundColors.BLUE, R.drawable.msg_add, "Add VPS / Instabox", "SSH2"));

        if (!cachedServers.isEmpty()) {
            for (int i = 0; i < cachedServers.size(); i++) {
                AuraVpsManager.VpsProfile p = cachedServers.get(i);
                boolean isDef = p.id.equals(defId);
                boolean ok = p.lastConnectedMs > 0 && (TextUtils.isEmpty(p.lastStatus) || !p.lastStatus.startsWith("Error"));
                String label = (isDef ? "\u2605 " : "") + p.name;
                if (label.length() > 15) label = label.substring(0, 14) + "\u2026";
                String val = p.host;
                if (val.length() > 12) val = val.substring(0, 11) + "\u2026";
                items.add(AuraUiHelper.colorRow(
                        ID_SERVER_BASE + i,
                        ok ? IconBackgroundColors.GREEN : IconBackgroundColors.BLUE_LIGHT,
                        R.drawable.aura_ic_terminal,
                        label,
                        val
                ));
            }
        }
        items.add(UItem.asShadow("SSH passwords and private keys are securely encrypted on your device. Node tokens can be rotated anytime in 1-Line Connect."));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id == ID_ONE_LINE_CONNECT) {
            showOneLineConnectSheet(ctx);
        } else if (item.id == ID_REFRESH_NODES) {
            refreshLiveNodesAsync(ctx, true);
        } else if (item.id == ID_ADD_SERVER) {
            showEditServerSheet(ctx, null);
        } else if (item.id == ID_OPEN_TERMINAL) {
            presentFragment(new AuraTerminalActivity());
        } else if (item.id >= ID_NODE_BASE && item.id < ID_SERVER_BASE) {
            int idx = item.id - ID_NODE_BASE;
            if (idx >= 0 && idx < liveNodes.size()) {
                showLiveNodeOptions(ctx, view, liveNodes.get(idx));
            }
        } else if (item.id >= ID_SERVER_BASE) {
            int idx = item.id - ID_SERVER_BASE;
            if (idx >= 0 && idx < cachedServers.size()) {
                showServerOptions(ctx, view, cachedServers.get(idx));
            }
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    private void showLiveNodeOptions(Context ctx, View anchor, AuraComputeNodeManager.NodeInfo n) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_globe, TextUtils.isEmpty(n.liveBrowserUrl) ? "Launch Live Cloud Chrome" : "Open Live Cloud Chrome", () -> {
            AuraUiHelper.showInfoBulletin(this, "Starting Live Cloud Chrome on " + n.name + "...");
            final Context app = ctx.getApplicationContext();
            Thread lbThread = new Thread(() -> {
                String res = AuraCloudBrowserEngine.startRemoteSession(app, "node:" + n.nodeId);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished || getParentActivity() == null) return;
                    if (!res.startsWith("CLOUD_CHROME_STARTED")) {
                        AuraUiHelper.showErrorBulletin(this, res);
                        return;
                    }
                    AuraUiHelper.showSuccessBulletin(this, "Cloud Chrome live on " + n.name);
                    AuraCloudBrowserEngine.openOrReuseBrowserOnMain(app, org.telegram.ui.LaunchActivity.instance, "", true);
                });
            }, "AuraNodeChrome");
            lbThread.setDaemon(true);
            lbThread.start();
        });
        if (!TextUtils.isEmpty(n.liveBrowserUrl)) {
            o.add(R.drawable.msg_close, "Stop Live Cloud Chrome", true, () -> {
                AuraUiHelper.showInfoBulletin(this, "Stopping Live Cloud Chrome on " + n.name + "...");
                final Context app = ctx.getApplicationContext();
                Thread stopLbT = new Thread(() -> {
                    String res = AuraComputeNodeManager.stopLiveBrowserOnNodeSync(app, n.nodeId);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (isFinished || getParentActivity() == null) return;
                        if (res.startsWith("ERROR:")) AuraUiHelper.showErrorBulletin(this, res);
                        else AuraUiHelper.showSuccessBulletin(this, res);
                        refreshLiveNodesAsync(ctx, false);
                    });
                }, "AuraNodeChromeStop");
                stopLbT.setDaemon(true);
                stopLbT.start();
            });
        }
        o.add(R.drawable.aura_ic_sparkle, "Install Lightpanda (Fast Scraper)", () -> {
            AuraUiHelper.showInfoBulletin(this, "Installing Lightpanda on " + n.name + "...");
            final Context app = ctx.getApplicationContext();
            Thread lpThread = new Thread(() -> {
                String res = AuraComputeNodeManager.installLightpandaOnNodeSync(app, n.nodeId);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished || getParentActivity() == null) return;
                    if (res.startsWith("ERROR:")) AuraUiHelper.showErrorBulletin(this, res);
                    else AuraUiHelper.showSuccessBulletin(this, res);
                    refreshLiveNodesAsync(ctx, false);
                });
            }, "AuraNodeLp");
            lpThread.setDaemon(true);
            lpThread.start();
        });
        o.add(R.drawable.aura_ic_terminal, "Open in Live Terminal", () -> {
            String tid = AuraComputeNodeManager.makeNodeTarget(n.nodeId);
            AuraVpsManager.setActiveTarget(ctx, tid);
            presentFragment(new AuraTerminalActivity(tid));
        });
        o.add(R.drawable.aura_ic_sparkle, "Run Quick Test (uname + python)", () -> {
            AuraUiHelper.showInfoBulletin(this, "Testing " + n.name + "...");
            Thread testThread = new Thread(() -> {
                String res = AuraComputeNodeManager.execCommandSync(ctx.getApplicationContext(), n.nodeId, "uname -srm && python3 --version", 20);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished || getParentActivity() == null) return;
                    if (res.startsWith("ERROR:")) {
                        AuraUiHelper.showErrorBulletin(this, res);
                    } else {
                        AuraUiHelper.showSuccessBulletin(this, res.replace('\n', ' '));
                    }
                });
            }, "AuraNodeTest");
            testThread.setDaemon(true);
            testThread.start();
        });
        o.add(R.drawable.msg_copy, "Copy Node Hardware Info", () -> {
            String info = n.name + " (" + n.shortKindLabel() + ")\n"
                    + "CPU: " + n.cpu + " · RAM: " + n.ramGb + " GB"
                    + (TextUtils.isEmpty(n.gpu) ? "" : ("\nGPU: " + n.gpu))
                    + "\nOS: " + n.os + " · Python: " + n.python
                    + "\nCaps: " + TextUtils.join(", ", n.capabilities);
            AndroidUtilities.addToClipboard(info);
            AuraUiHelper.showCopyBulletin(this, "Copied " + n.name + " info");
        });
        o.add(R.drawable.aura_ic_monitor, "Node Details & Disconnect", () -> {
            AlertDialog.Builder db = new AlertDialog.Builder(ctx);
            db.setTitle(n.name + " (" + n.shortKindLabel() + ")");
            db.setMessage("ID: " + n.nodeId
                    + "\nHost: " + n.hostname
                    + "\nOS: " + n.os + " (" + n.arch + ")"
                    + "\nCPU: " + n.cpu + " core(s) · RAM: " + n.ramGb + " GB"
                    + (TextUtils.isEmpty(n.gpu) ? "" : ("\nGPU: " + n.gpu))
                    + "\nPython: " + n.python
                    + "\nCWD: " + n.cwd
                    + "\nStatus: " + (n.busy ? ("Busy: " + n.activeTask) : "Idle")
                    + "\nHeartbeat age: " + n.ageSec + "s");
            db.setPositiveButton("Close", null);
            db.setNegativeButton("Disconnect Node", (dd, dw) -> {
                AuraUiHelper.showInfoBulletin(this, "Disconnecting " + n.name + "...");
                Thread discThread = new Thread(() -> {
                    String res = AuraComputeNodeManager.disconnectNodeSync(ctx.getApplicationContext(), n.nodeId);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (isFinished || getParentActivity() == null) return;
                        if (res.startsWith("ERROR:")) AuraUiHelper.showErrorBulletin(this, res);
                        else {
                            AuraUiHelper.showSuccessBulletin(this, res);
                            if (AuraComputeNodeManager.isNodeTarget(AuraVpsManager.getTerminalSnapshot().targetId)
                                    && AuraVpsManager.getTerminalSnapshot().targetId.endsWith(n.nodeId)) {
                                AuraVpsManager.setActiveTarget(ctx, AuraVpsManager.TARGET_LOCAL);
                            }
                            refreshLiveNodesAsync(ctx, false);
                        }
                    });
                }, "AuraNodeDisc");
                discThread.setDaemon(true);
                discThread.start();
            });
            showDialog(db.create());
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showOneLineConnectSheet(Context ctx) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
        b.setApplyTopPadding(false).setApplyBottomPadding(false);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx,
                "Connect Free Cloud Compute",
                "Run 1 line in Google Colab, Cloud Shell, Kaggle, or any VPS — zero SSH ports or pip install."
        );

        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(sv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 10));
        root.setFlexChild(sv, AndroidUtilities.dp(370));

        final boolean[] includeLiveChrome = new boolean[]{true};
        String colabCmd = AuraComputeNodeManager.buildConnectCommand(ctx, "colab", includeLiveChrome[0]);
        String shellCmd = AuraComputeNodeManager.buildConnectCommand(ctx, "cloud_shell", includeLiveChrome[0]);
        String kaggleCmd = AuraComputeNodeManager.buildConnectCommand(ctx, "kaggle", includeLiveChrome[0]);
        if (TextUtils.isEmpty(colabCmd) || TextUtils.isEmpty(shellCmd) || TextUtils.isEmpty(kaggleCmd)) {
            AuraUiHelper.showErrorBulletin(this, "Secure storage temporarily locked — please retry in a moment.");
            return;
        }
        TextView liveToggle = new TextView(ctx);
        liveToggle.setText("Live Cloud Chrome (--live-browser): ON");
        liveToggle.setSingleLine(true);
        liveToggle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        liveToggle.setTypeface(AndroidUtilities.bold());
        liveToggle.setTextColor(AuraUiHelper.softBlueText());
        liveToggle.setGravity(Gravity.CENTER);
        liveToggle.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(9), AndroidUtilities.dp(10), AndroidUtilities.dp(9));
        liveToggle.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
        body.addView(liveToggle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        TextView colabCodeTv = addCommandCard(ctx, body, "1. Google Colab (Free GPU · 12 GB)",
                colabCmd,
                "Copy Command", "Open Colab", "https://colab.research.google.com/#create=true");

        TextView nbBtn = makePresetPill(ctx, "Open Colab Notebook (.ipynb)", () -> {
            try {
                ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(AuraComputeNodeManager.getColabNotebookUrl(ctx))));
            } catch (Throwable ignore) {
            }
        });
        body.addView(nbBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, -4, 0, 10));

        TextView shellCodeTv = addCommandCard(ctx, body, "2. Cloud Shell / Linux VPS / Instabox",
                shellCmd,
                "Copy Command", "Open Shell", "https://shell.cloud.google.com");

        TextView kaggleCodeTv = addCommandCard(ctx, body, "3. Kaggle Notebook (30h/wk GPU)",
                kaggleCmd,
                "Copy Command", "Open Kaggle", "https://www.kaggle.com/code");

        liveToggle.setOnClickListener(v -> {
            boolean nextOn = !includeLiveChrome[0];
            String cNext = AuraComputeNodeManager.buildConnectCommand(ctx, "colab", nextOn);
            String sNext = AuraComputeNodeManager.buildConnectCommand(ctx, "cloud_shell", nextOn);
            String kNext = AuraComputeNodeManager.buildConnectCommand(ctx, "kaggle", nextOn);
            if (TextUtils.isEmpty(cNext) || TextUtils.isEmpty(sNext) || TextUtils.isEmpty(kNext)) {
                AuraUiHelper.showErrorBulletin(this, "Secure storage temporarily locked — retry shortly.");
                return;
            }
            includeLiveChrome[0] = nextOn;
            liveToggle.setText("Live Cloud Chrome (--live-browser): " + (nextOn ? "ON" : "OFF"));
            liveToggle.setTextColor(nextOn ? AuraUiHelper.softBlueText() : AuraUiHelper.softGrayText());
            liveToggle.setBackground(AuraUiHelper.makeRippleRoundedDrawable(
                    nextOn ? AuraUiHelper.softBlueBg() : AuraUiHelper.softGrayBg(), 0, 12));
            colabCodeTv.setText(cNext);
            shellCodeTv.setText(sNext);
            kaggleCodeTv.setText(kNext);
        });

        LinearLayout footerRow = new LinearLayout(ctx);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView rotateBtn = new TextView(ctx);
        rotateBtn.setText("Rotate Token");
        rotateBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        rotateBtn.setTypeface(AndroidUtilities.bold());
        rotateBtn.setTextColor(AuraUiHelper.softRedText());
        rotateBtn.setGravity(Gravity.CENTER);
        rotateBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(11), AndroidUtilities.dp(12), AndroidUtilities.dp(11));
        rotateBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softRedBg(), 0, 12));
        final AlertDialog[] childDlgRef = new AlertDialog[1];
        rotateBtn.setOnClickListener(v -> {
            android.app.Activity act = getParentActivity();
            if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
            AlertDialog.Builder cb = new AlertDialog.Builder(act);
            cb.setTitle("Rotate Compute Node Token?");
            cb.setMessage("This immediately disconnects all currently linked Colab, Cloud Shell, and VPS nodes until you paste the new command.");
            cb.setPositiveButton("Rotate", (d, w) -> {
                String newTok = AuraComputeNodeManager.rotateNodeToken(ctx);
                if (TextUtils.isEmpty(newTok)) {
                    AuraUiHelper.showErrorBulletin(this, "Secure storage temporarily locked — token was NOT rotated.");
                    return;
                }
                if (AuraComputeNodeManager.isNodeTarget(AuraVpsManager.getTerminalSnapshot().targetId)) {
                    AuraVpsManager.setActiveTarget(ctx, AuraVpsManager.TARGET_LOCAL);
                }
                colabCodeTv.setText(AuraComputeNodeManager.buildConnectCommand(ctx, "colab", includeLiveChrome[0]));
                shellCodeTv.setText(AuraComputeNodeManager.buildConnectCommand(ctx, "cloud_shell", includeLiveChrome[0]));
                kaggleCodeTv.setText(AuraComputeNodeManager.buildConnectCommand(ctx, "kaggle", includeLiveChrome[0]));
                liveNodes = new ArrayList<>();
                safeUpdateList(true);
                AuraUiHelper.showSuccessBulletin(this, "Node token rotated · old links revoked");
            });
            cb.setNegativeButton("Cancel", null);
            if (childDlgRef[0] != null) {
                try { if (childDlgRef[0].isShowing()) childDlgRef[0].dismiss(); } catch (Throwable ignore) {}
            }
            AlertDialog confirmDlg = cb.create();
            childDlgRef[0] = confirmDlg;
            confirmDlg.setOnDismissListener(d -> {
                if (childDlgRef[0] == confirmDlg) childDlgRef[0] = null;
            });
            confirmDlg.show();
        });
        footerRow.addView(rotateBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));

        TextView refreshBtn = new TextView(ctx);
        refreshBtn.setText("Check Online");
        refreshBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        refreshBtn.setTypeface(AndroidUtilities.bold());
        refreshBtn.setTextColor(Color.WHITE);
        refreshBtn.setGravity(Gravity.CENTER);
        refreshBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(11), AndroidUtilities.dp(12), AndroidUtilities.dp(11));
        refreshBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
        footerRow.addView(refreshBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 6, 0, 0, 0));

        root.addView(footerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        b.setCustomView(root);
        BottomSheet sheet = b.create();
        sheet.setOnDismissListener(d -> {
            AlertDialog cd = childDlgRef[0];
            childDlgRef[0] = null;
            if (cd != null) {
                try { if (cd.isShowing()) cd.dismiss(); } catch (Throwable ignore) {}
            }
        });
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);

        refreshBtn.setOnClickListener(v -> {
            sheet.dismiss();
            refreshLiveNodesAsync(ctx, true);
        });
        showDialog(sheet);
    }

    private TextView addCommandCard(Context ctx, LinearLayout parent, String heading, String command,
                                    String copyLabel, String openLabel, String openUrl) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        card.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 14));

        TextView h = new TextView(ctx);
        h.setText(heading);
        h.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        h.setTypeface(AndroidUtilities.bold());
        h.setTextColor(AuraUiHelper.textPrimary());
        h.setSingleLine(true);
        h.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(h, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));

        TextView codeTv = new TextView(ctx);
        codeTv.setText(command);
        codeTv.setTypeface(Typeface.MONOSPACE);
        codeTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        codeTv.setTextColor(0xFFE2E8F0);
        codeTv.setMaxLines(6);
        codeTv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
        codeTv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(0xFF0F172A, 0x33FFFFFF, 10));
        codeTv.setOnClickListener(v -> {
            AndroidUtilities.addToClipboard(codeTv.getText().toString());
            AuraUiHelper.showCopyBulletin(this, "Copied command");
        });
        card.addView(codeTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView copyBtn = makePresetPill(ctx, copyLabel, () -> {
            AndroidUtilities.addToClipboard(codeTv.getText().toString());
            AuraUiHelper.showCopyBulletin(this, "Copied command");
        });
        btnRow.addView(copyBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));

        TextView openBtn = makePresetPill(ctx, openLabel, () -> {
            try {
                ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(openUrl)));
            } catch (Throwable ignore) {
            }
        });
        btnRow.addView(openBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 6, 0, 0, 0));

        card.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        parent.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        return codeTv;
    }

    private void showServerOptions(Context ctx, View anchor, AuraVpsManager.VpsProfile p) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_globe, "Install Free Cloud Chrome on VPS", () -> {
            AuraUiHelper.showInfoBulletin(this, "Setting up Cloud Chrome on " + p.name + " (Steel or zero-Docker)...");
            final Context app = ctx.getApplicationContext();
            Thread vpsChromeT = new Thread(() -> {
                String res = AuraCloudBrowserEngine.installCloudChromeOnVpsSync(app, p.id);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished || getParentActivity() == null) return;
                    if (res.startsWith("ERROR:")) {
                        AuraUiHelper.showErrorBulletin(this, res);
                    } else {
                        AuraUiHelper.showSuccessBulletin(this, res.split("\n")[0]);
                        String live = AuraCloudBrowserEngine.getState().remoteLiveUrl;
                        if (!TextUtils.isEmpty(live)) {
                            AuraCloudBrowserEngine.openOrReuseBrowserOnMain(app, org.telegram.ui.LaunchActivity.instance, "", true);
                        }
                    }
                });
            }, "AuraVpsChrome");
            vpsChromeT.setDaemon(true);
            vpsChromeT.start();
        });
        o.add(R.drawable.aura_ic_terminal, "Open in Live Terminal", () -> {
            AuraVpsManager.setActiveTarget(ctx, p.id);
            presentFragment(new AuraTerminalActivity(p.id));
        });
        o.add(R.drawable.aura_ic_remote, "Test SSH Connection", () -> {
            AuraUiHelper.showInfoBulletin(this, "Testing SSH to " + p.name + "...");
            final Context app = ctx.getApplicationContext();
            Thread sshThread = new Thread(() -> {
                String res = AuraVpsManager.testConnection(app, p.id);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished || getParentActivity() == null) return;
                    safeUpdateList(true);
                    if (res.startsWith("CONNECTED")) {
                        AuraUiHelper.showSuccessBulletin(this, res.split("\n")[0]);
                    } else {
                        AuraUiHelper.showErrorBulletin(this, res);
                    }
                });
            }, "AuraSshTest");
            sshThread.setDaemon(true);
            sshThread.start();
        });
        o.add(R.drawable.aura_ic_sparkle, "Set as Default AI VM", () -> {
            AuraVpsManager.setDefaultProfileId(ctx, p.id);
            safeUpdateList(true);
            AuraUiHelper.showSuccessBulletin(this, p.name + " set as default AI VM");
        });
        if (!TextUtils.isEmpty(p.hostKeyFingerprint)) {
            o.add(R.drawable.aura_ic_shield, "Reset Pinned Host Key", () -> {
                AuraVpsManager.resetHostKey(ctx, p.id);
                p.hostKeyFingerprint = "";
                safeUpdateList(true);
                AuraUiHelper.showInfoBulletin(this, "Cleared pinned SSH host key for " + p.name);
            });
        }
        o.add(R.drawable.msg_edit, "Edit Server", () -> showEditServerSheet(ctx, p));
        o.add(R.drawable.msg_delete, "Delete Server", true, () -> {
            AuraVpsManager.deleteProfile(ctx, p.id);
            safeUpdateList(true);
            AuraUiHelper.showDeleteBulletin(this, "Removed " + p.name);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showEditServerSheet(Context ctx, AuraVpsManager.VpsProfile existing) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
        b.setApplyTopPadding(false).setApplyBottomPadding(false);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx,
                existing == null ? "Add VPS / Instabox" : "Edit " + existing.name,
                "Supports SSH2 passwords and Ed25519 / RSA private keys."
        );

        ScrollView sv = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(sv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 12));
        root.setFlexChild(sv, AndroidUtilities.dp(360));

        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Server Name (e.g. Instabox Dev)", existing != null ? existing.name : "", false);
        EditText hostEt = AuraUiHelper.createStyledInput(ctx, "Host / IP (e.g. 1.2.3.4)", existing != null ? existing.host : "", false);
        EditText portEt = AuraUiHelper.createStyledInput(ctx, "SSH Port (default 22)", existing != null ? String.valueOf(existing.port) : "22", false);
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText userEt = AuraUiHelper.createStyledInput(ctx, "Username (e.g. root or user)", existing != null ? existing.username : "root", false);

        boolean[] useKey = new boolean[]{existing != null && "key".equalsIgnoreCase(existing.authType)};
        LinearLayout authRow = new LinearLayout(ctx);
        authRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView passTab = new TextView(ctx);
        TextView keyTab = new TextView(ctx);
        EditText secretEt = AuraUiHelper.createStyledInput(ctx, "SSH Password or Private Key PEM", existing != null ? existing.secret : "", true);
        secretEt.setMinLines(2);
        secretEt.setMaxLines(5);
        EditText passEt = AuraUiHelper.createStyledInput(ctx, "Key Passphrase (optional)", existing != null ? existing.passphrase : "", false);
        passEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText dirEt = AuraUiHelper.createStyledInput(ctx, "Working dir (optional, /root)", existing != null ? existing.defaultDir : "", false);

        Runnable syncAuthUi = () -> {
            passTab.setText("Password");
            passTab.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            passTab.setTypeface(AndroidUtilities.bold());
            passTab.setGravity(Gravity.CENTER);
            passTab.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
            passTab.setTextColor(!useKey[0] ? Color.WHITE : AuraUiHelper.textPrimary());
            passTab.setBackground(AuraUiHelper.makeRippleRoundedDrawable(!useKey[0] ? AuraUiHelper.accentBlue() : AuraUiHelper.surfaceAltBg(), !useKey[0] ? 0 : AuraUiHelper.cardBorder(), 12));

            keyTab.setText("SSH Private Key");
            keyTab.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            keyTab.setTypeface(AndroidUtilities.bold());
            keyTab.setGravity(Gravity.CENTER);
            keyTab.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
            keyTab.setTextColor(useKey[0] ? Color.WHITE : AuraUiHelper.textPrimary());
            keyTab.setBackground(AuraUiHelper.makeRippleRoundedDrawable(useKey[0] ? AuraUiHelper.accentBlue() : AuraUiHelper.surfaceAltBg(), useKey[0] ? 0 : AuraUiHelper.cardBorder(), 12));

            secretEt.setHint(useKey[0] ? "Paste -----BEGIN OPENSSH PRIVATE KEY-----" : "SSH Password");
            passEt.setVisibility(useKey[0] ? View.VISIBLE : View.GONE);
            if (!useKey[0]) {
                secretEt.setSingleLine(true);
                secretEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            } else {
                secretEt.setSingleLine(false);
                secretEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            }
        };
        passTab.setOnClickListener(v -> { useKey[0] = false; syncAuthUi.run(); });
        keyTab.setOnClickListener(v -> { useKey[0] = true; syncAuthUi.run(); });
        syncAuthUi.run();

        authRow.addView(passTab, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));
        authRow.addView(keyTab, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 6, 0, 0, 0));

        if (existing == null) {
            LinearLayout presetRow = new LinearLayout(ctx);
            presetRow.setOrientation(LinearLayout.HORIZONTAL);
            TextView instaBtn = makePresetPill(ctx, "Instabox Preset", () -> {
                nameEt.setText("Instabox Linux");
                userEt.setText("user");
                portEt.setText("22");
                useKey[0] = true;
                syncAuthUi.run();
            });
            TextView vpsBtn = makePresetPill(ctx, "Ubuntu VPS Preset", () -> {
                nameEt.setText("Cloud VPS");
                userEt.setText("root");
                portEt.setText("22");
                useKey[0] = false;
                syncAuthUi.run();
            });
            presetRow.addView(instaBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));
            presetRow.addView(vpsBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 6, 0, 0, 0));
            body.addView(presetRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        }

        body.addView(nameEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        body.addView(hostEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        LinearLayout puRow = new LinearLayout(ctx);
        puRow.setOrientation(LinearLayout.HORIZONTAL);
        puRow.addView(userEt, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1.4f, 0, 0, 6, 0));
        puRow.addView(portEt, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 0.8f, 6, 0, 0, 0));
        body.addView(puRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        body.addView(authRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        body.addView(secretEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        body.addView(passEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        body.addView(dirEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView testBtn = new TextView(ctx);
        testBtn.setText("Test Connection");
        testBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        testBtn.setTypeface(AndroidUtilities.bold());
        testBtn.setTextColor(AuraUiHelper.softBlueText());
        testBtn.setGravity(Gravity.CENTER);
        testBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12), AndroidUtilities.dp(12));
        testBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 14));
        btnRow.addView(testBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));

        TextView saveBtn = new TextView(ctx);
        saveBtn.setText("Save Server");
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        saveBtn.setTypeface(AndroidUtilities.bold());
        saveBtn.setTextColor(Color.WHITE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        saveBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        btnRow.addView(saveBtn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 6, 0, 0, 0));
        root.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        b.setCustomView(root);
        BottomSheet sheet = b.create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);

        testBtn.setOnClickListener(v -> {
            String host = hostEt.getText().toString().trim();
            if (TextUtils.isEmpty(host)) {
                AuraUiHelper.showErrorBulletin(this, "Host / IP is required");
                return;
            }
            AuraVpsManager.VpsProfile tmp = new AuraVpsManager.VpsProfile();
            tmp.id = existing != null ? existing.id : ("tmp_" + System.currentTimeMillis());
            tmp.name = nameEt.getText().toString().trim();
            if (TextUtils.isEmpty(tmp.name)) tmp.name = host;
            tmp.host = host;
            int port = 22;
            try { port = Integer.parseInt(portEt.getText().toString().trim()); } catch (Throwable ignore) {}
            tmp.port = Math.max(1, Math.min(65535, port));
            String u = userEt.getText().toString().trim();
            tmp.username = TextUtils.isEmpty(u) ? "root" : u;
            tmp.authType = useKey[0] ? "key" : "password";
            tmp.secret = secretEt.getText().toString();
            tmp.passphrase = useKey[0] ? passEt.getText().toString() : "";
            tmp.defaultDir = dirEt.getText().toString().trim();
            if (existing != null && host.equalsIgnoreCase(existing.host != null ? existing.host.trim() : "") && tmp.port == existing.port) {
                tmp.hostKeyFingerprint = existing.hostKeyFingerprint;
            }
            AuraUiHelper.showInfoBulletin(this, "Testing SSH connection...");
            Thread inlineThread = new Thread(() -> {
                String res = AuraVpsManager.testConnection(ctx.getApplicationContext(), tmp);
                AndroidUtilities.runOnUIThread(() -> {
                    if (isFinished || getParentActivity() == null) return;
                    if (res.startsWith("ERROR:")) AuraUiHelper.showErrorBulletin(this, res);
                    else AuraUiHelper.showSuccessBulletin(this, res);
                });
            }, "AuraVpsTestInline");
            inlineThread.setDaemon(true);
            inlineThread.start();
        });

        saveBtn.setOnClickListener(v -> {
            String host = hostEt.getText().toString().trim();
            if (TextUtils.isEmpty(host)) {
                AuraUiHelper.showErrorBulletin(this, "Host / IP is required");
                return;
            }
            AuraVpsManager.VpsProfile p = existing != null ? existing : new AuraVpsManager.VpsProfile();
            String prevHost = existing != null && existing.host != null ? existing.host.trim() : "";
            int prevPort = existing != null ? existing.port : 22;
            String prevUser = existing != null && existing.username != null ? existing.username.trim() : "";
            String prevAuth = existing != null && existing.authType != null ? existing.authType : "";
            String nm = nameEt.getText().toString().trim();
            p.name = TextUtils.isEmpty(nm) ? host : nm;
            p.host = host;
            int port = 22;
            try {
                port = Integer.parseInt(portEt.getText().toString().trim());
            } catch (Throwable ignore) {
            }
            p.port = Math.max(1, Math.min(65535, port));
            if (existing != null && (!host.equalsIgnoreCase(prevHost) || p.port != prevPort)) {
                p.hostKeyFingerprint = "";
            }
            String u = userEt.getText().toString().trim();
            p.username = TextUtils.isEmpty(u) ? "root" : u;
            p.authType = useKey[0] ? "key" : "password";
            if (existing != null && (!host.equalsIgnoreCase(prevHost) || p.port != prevPort
                    || !p.username.equals(prevUser) || !p.authType.equals(prevAuth))) {
                p.lastStatus = "";
                p.lastConnectedMs = 0L;
            }
            p.secret = secretEt.getText().toString();
            p.passphrase = useKey[0] ? passEt.getText().toString() : "";
            p.defaultDir = dirEt.getText().toString().trim();
            if (!AuraVpsManager.upsertProfile(ctx, p)) {
                AuraUiHelper.showErrorBulletin(this, "Secure storage locked — could not save VPS profile.");
                return;
            }
            sheet.dismiss();
            safeUpdateList(true);
            AuraUiHelper.showSuccessBulletin(this, "Saved " + p.name);
        });

        showDialog(sheet);
    }

    private TextView makePresetPill(Context ctx, String label, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(AuraUiHelper.softBlueText());
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }
}
