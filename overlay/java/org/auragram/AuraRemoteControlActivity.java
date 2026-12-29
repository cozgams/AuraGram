package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Remote AI Control Hub (extends AuraBaseFragment):
 * Lets Antigravity, OpenCode, Claude Code, or Cursor connect directly to AuraGram via:
 *   1. Cloudflare Worker Global MCP Relay (works on 4G/5G anywhere, zero PC script!)
 *   2. Local Wi-Fi / ADB MCP Server (port 8765)
 */
public class AuraRemoteControlActivity extends AuraBaseFragment {

    private static final int ID_MASTER = 1;
    private static final int ID_PERMISSION = 2;
    private static final int ID_AUTO_OFF = 3;
    private static final int ID_ENABLE_CF = 4;
    private static final int ID_CF_URL = 5;
    private static final int ID_COPY_CF_CONFIG = 6;
    private static final int ID_ENABLE_LOCAL = 7;
    private static final int ID_COPY_LOCAL_CONFIG = 8;
    private static final int ID_TOKEN = 9;
    private static final int ID_REGEN_TOKEN = 10;
    private static final int ID_VIEW_LOG = 11;
    private static final int ID_TEST_CF = 12;
    private static final int ID_DEVICE_NAME = 13;

    private static final ExecutorService TEST_EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraRemoteTest"));
    private boolean testingCf = false;
    private final Runnable statusListener = () -> {
        if (!isFinished && getParentActivity() != null && listView != null && listView.adapter != null) {
            safeUpdateList(true);
        }
    };

    @Override
    protected CharSequence getTitle() {
        return "Remote AI Control";
    }

    @Override
    public void onResume() {
        super.onResume();
        AuraRemoteControl.addStatusListener(statusListener);
        if (listView != null && listView.adapter != null) {
            safeUpdateList(false);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        AuraRemoteControl.removeStatusListener(statusListener);
    }

    @Override
    public void onFragmentDestroy() {
        AuraRemoteControl.removeStatusListener(statusListener);
        super.onFragmentDestroy();
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        boolean on = AuraRemoteControl.isRunning();
        int toolCount = AuraRemoteControl.getLocalToolsCount();
        String tok = AuraRemoteControl.getOrCreateToken(ctx);
        String masked = tok.length() > 12 ? (tok.substring(0, 6) + "•••" + tok.substring(tok.length() - 4)) : tok;

        // 0. Status Hero Card
        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.aura_ic_remote,
                on ? 0xFF22C55E : 0xFF42A5F5,
                on ? 0xFF15803D : 0xFF1569CF,
                on ? "Remote Relay Live" : "Remote Relay Standby",
                on ? (toolCount + " Tools") : "0 MB RAM",
                on ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(),
                on ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText(),
                on ? "Ready for Antigravity, OpenCode, or Claude." : "Enable anytime to control AuraGram via MCP."
        )));

        // 1. Connections (toggles grouped cleanly in one card)
        items.add(UItem.asHeader("Connections"));
        items.add(UItem.asButtonCheck(ID_MASTER, "Remote AI Control", on ? AuraRemoteControl.getLastRelayStatus() : "Off · 0 MB RAM").setChecked(on));
        items.add(UItem.asButtonCheck(ID_ENABLE_CF, "Cloudflare Global Relay", "4G/5G anywhere, zero PC script.").setChecked(AuraRemoteControl.isCloudflareEnabled(ctx)));
        items.add(UItem.asButtonCheck(ID_ENABLE_LOCAL, "Local Wi-Fi / ADB Server", "Port " + AuraRemoteControl.LOCAL_PORT + " (<10 ms).").setChecked(AuraRemoteControl.isLocalEnabled(ctx)));
        items.add(UItem.asShadow("Turn ON whenever you want external AI clients to connect. Turn OFF for 0 MB RAM and 0% battery."));

        // 2. MCP Setup & Testing (native Telegram gradient squircles)
        items.add(UItem.asHeader("MCP Setup & Testing"));
        items.add(AuraUiHelper.colorRow(ID_PERMISSION, IconBackgroundColors.GREEN, R.drawable.aura_ic_shield, "Access Level", AuraRemoteControl.isFullControl(ctx) ? "Full Control" : "Read-Only"));
        String devName = AuraRemoteControl.getDeviceName(ctx);
        String devLabel = devName.length() > 16 ? (devName.substring(0, 15) + "\u2026") : devName;
        items.add(AuraUiHelper.colorRow(ID_DEVICE_NAME, IconBackgroundColors.BLUE, R.drawable.aura_ic_general, "Device Name", devLabel));
        int mins = AuraRemoteControl.getAutoOffMinutes(ctx);
        items.add(AuraUiHelper.colorRow(ID_AUTO_OFF, IconBackgroundColors.ORANGE, R.drawable.aura_ic_timer, "Auto-Off Timer", mins == 0 ? "Never" : (mins + " min")));
        items.add(AuraUiHelper.colorRow(ID_COPY_CF_CONFIG, IconBackgroundColors.BLUE_ALT, R.drawable.msg_copy, "Copy Cloud Config", "JSON").accent());
        items.add(AuraUiHelper.colorRow(ID_TEST_CF, IconBackgroundColors.CYAN, R.drawable.aura_ic_remote, "Test Connection", "Ping"));
        items.add(AuraUiHelper.colorRow(ID_CF_URL, IconBackgroundColors.PURPLE, R.drawable.aura_ic_globe, "Worker URL", "Edit"));
        items.add(AuraUiHelper.colorRow(ID_COPY_LOCAL_CONFIG, IconBackgroundColors.BLUE_DEEP, R.drawable.msg_link2, "Copy Local Config", AuraRemoteControl.getLocalIpAddress()));
        items.add(UItem.asShadow("Global Endpoint: " + AuraRemoteControl.getCloudflareUrl(ctx) + "/mcp"));

        // 3. Security & Activity (native Telegram gradient squircles)
        items.add(UItem.asHeader("Security & Activity"));
        items.add(AuraUiHelper.colorRow(ID_TOKEN, IconBackgroundColors.ORANGE_DEEP, R.drawable.aura_ic_key, "Copy Access Token", masked));
        items.add(AuraUiHelper.colorRow(ID_REGEN_TOKEN, IconBackgroundColors.RED, R.drawable.msg_retry, "Reset Access Token", null));
        List<String> logs = AuraRemoteControl.getActivityLog();
        items.add(AuraUiHelper.colorRow(ID_VIEW_LOG, IconBackgroundColors.GRAY, R.drawable.aura_ic_terminal, "Remote Activity Log", logs.size() + " event(s)"));
        items.add(UItem.asShadow("Each device keeps its own unique Bearer Token (never overwritten by Cloud Restore across multiple phones)."));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        switch (item.id) {
            case ID_MASTER:
                if (AuraRemoteControl.isRunning()) {
                    AuraRemoteControl.stop();
                    AuraUiHelper.showInfoBulletin(this, "Remote AI Control OFF");
                } else {
                    AuraRemoteControl.start(ctx);
                    if (AuraRemoteControl.isRunning()) {
                        AuraUiHelper.showSuccessBulletin(this, "Remote AI Control ON — ready for Antigravity / OpenCode");
                    } else {
                        AuraUiHelper.showErrorBulletin(this, "Enable Cloudflare Global Relay or Local Server first");
                    }
                }
                safeUpdateList(true);
                break;
            case ID_DEVICE_NAME: {
                EditText et = AuraUiHelper.createStyledInput(ctx, "e.g. Phone-01", AuraRemoteControl.getDeviceName(ctx), false);
                AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                b.setTitle("Device Name");
                b.setMessage("Labels this phone in MCP Client Config & Cloudflare status (helpful when running 20\u201330+ devices).");
                b.setView(AuraUiHelper.wrapDialogField(ctx, et));
                b.setPositiveButton("Save", (d, w) -> {
                    AuraRemoteControl.setDeviceName(ctx, et.getText() != null ? et.getText().toString() : "");
                    AuraRemoteControl.restartIfRunning(ctx);
                    safeUpdateList(true);
                });
                b.setNegativeButton("Cancel", null);
                showDialog(b.create());
                break;
            }
            case ID_PERMISSION: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                boolean full = AuraRemoteControl.isFullControl(ctx);
                int toolCount = AuraRemoteControl.getLocalToolsCount();
                o.addChecked(full, "Full Control (All " + toolCount + " Tools)", () -> {
                    AuraRemoteControl.setFullControl(ctx, true);
                    safeUpdateList(true);
                });
                o.addChecked(!full, "Read-Only (Safe Inspect)", () -> {
                    AuraRemoteControl.setFullControl(ctx, false);
                    safeUpdateList(true);
                });
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_AUTO_OFF: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                int cur = AuraRemoteControl.getAutoOffMinutes(ctx);
                int[] vals = new int[]{30, 120, 480, 0};
                String[] labels = new String[]{"30 minutes", "2 hours", "8 hours", "Never"};
                for (int i = 0; i < vals.length; i++) {
                    final int v = vals[i];
                    o.addChecked(cur == v, labels[i], () -> {
                        AuraRemoteControl.setAutoOffMinutes(ctx, v);
                        safeUpdateList(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_ENABLE_CF:
                AuraRemoteControl.setCloudflareEnabled(ctx, !AuraRemoteControl.isCloudflareEnabled(ctx));
                AuraRemoteControl.restartIfRunning(ctx);
                safeUpdateList(true);
                break;
            case ID_CF_URL: {
                EditText et = AuraUiHelper.createStyledInput(ctx, "https://your-worker.workers.dev", AuraRemoteControl.getCloudflareUrl(ctx), false);
                AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                b.setTitle("Cloudflare Worker URL");
                b.setSubtitle("Relay endpoint used when 4G/5G Global Relay is enabled.");
                b.setView(AuraUiHelper.wrapDialogField(ctx, et));
                b.setNeutralButton("Reset Default", (d, w) -> {
                    AuraRemoteControl.setCloudflareUrl(ctx, AuraRemoteControl.DEFAULT_CLOUDFLARE_URL);
                    AuraRemoteControl.restartIfRunning(ctx);
                    safeUpdateList(true);
                    AuraUiHelper.showInfoBulletin(this, "Reset Worker URL to default");
                });
                b.setPositiveButton("Save", null);
                b.setNegativeButton("Cancel", null);
                AlertDialog urlDlg = b.create();
                showDialog(urlDlg);
                View urlPos = urlDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                if (urlPos != null) {
                    urlPos.setOnClickListener(pv -> {
                        String raw = et.getText() != null ? et.getText().toString() : "";
                        if (!AuraRemoteControl.setCloudflareUrlChecked(ctx, raw)) {
                            AuraUiHelper.showErrorBulletin(this, "Enter a valid public https:// Worker URL");
                            return;
                        }
                        urlDlg.dismiss();
                        AuraRemoteControl.restartIfRunning(ctx);
                        safeUpdateList(true);
                    });
                }
                break;
            }
            case ID_COPY_CF_CONFIG:
                showCopyClientConfigMenu(ctx, view, true);
                break;
            case ID_TEST_CF:
                if (testingCf) return;
                testingCf = true;
                AuraUiHelper.showInfoBulletin(this, "Testing Cloudflare Worker...");
                final Context app = ctx.getApplicationContext();
                TEST_EXEC.execute(() -> {
                    String res = AuraRemoteControl.testCloudflareConnection(app);
                    AndroidUtilities.runOnUIThread(() -> {
                        testingCf = false;
                        Activity act = getParentActivity();
                        if (isFinished || act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                            return;
                        }
                        AlertDialog.Builder b = new AlertDialog.Builder(act);
                        b.setTitle("Cloudflare MCP Status");
                        b.setMessage(res);
                        b.setPositiveButton("OK", null);
                        showDialog(b.create());
                    });
                });
                break;
            case ID_ENABLE_LOCAL:
                AuraRemoteControl.setLocalEnabled(ctx, !AuraRemoteControl.isLocalEnabled(ctx));
                AuraRemoteControl.restartIfRunning(ctx);
                safeUpdateList(true);
                break;
            case ID_COPY_LOCAL_CONFIG:
                showCopyClientConfigMenu(ctx, view, false);
                break;
            case ID_TOKEN:
                AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Access Token", AuraRemoteControl.getOrCreateToken(ctx));
                AuraUiHelper.showCopyBulletin(this, "Copied access token");
                break;
            case ID_REGEN_TOKEN: {
                AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                b.setTitle("Reset Access Token?");
                b.setMessage("Connected AI apps using the current token will immediately lose access until you copy the new config.");
                b.setPositiveButton("Reset Token", (d, w) -> {
                    AuraRemoteControl.regenerateToken(ctx);
                    AuraUiHelper.showSuccessBulletin(this, "Created new access token");
                    safeUpdateList(true);
                });
                b.setNegativeButton("Cancel", null);
                b.makeRed(AlertDialog.BUTTON_POSITIVE);
                showDialog(b.create());
                break;
            }
            case ID_VIEW_LOG: {
                showActivityLogSheet(ctx);
                break;
            }
        }
    }

    private void showCopyClientConfigMenu(Context ctx, View anchor, boolean useCloudflare) {
        String label = useCloudflare ? "Cloudflare" : "Local";
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_copy, "Claude / Cursor / Antigravity JSON", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "AuraGram " + label + " MCP", AuraRemoteControl.buildMcpClientConfigJson(ctx, useCloudflare));
            AuraUiHelper.showCopyBulletin(this, "Copied universal mcpServers JSON");
        });
        o.add(R.drawable.aura_ic_terminal, "Claude Code CLI (claude mcp add)", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Claude CLI", AuraRemoteControl.buildClaudeCliCommand(ctx, useCloudflare));
            AuraUiHelper.showCopyBulletin(this, "Copied claude mcp add command");
        });
        o.add(R.drawable.msg_link2, "VS Code / Copilot JSON", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "AuraGram VS Code MCP", AuraRemoteControl.buildVsCodeMcpConfigJson(ctx, useCloudflare));
            AuraUiHelper.showCopyBulletin(this, "Copied VS Code servers JSON");
        });
        o.add(R.drawable.aura_ic_ai, "OpenCode JSON", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "AuraGram OpenCode MCP", AuraRemoteControl.buildOpenCodeMcpConfigJson(ctx, useCloudflare));
            AuraUiHelper.showCopyBulletin(this, "Copied OpenCode mcp JSON");
        });
        o.add(R.drawable.aura_ic_globe, "Endpoint URL Only", () -> {
            AuraWebAppHelper.copyToClipboard(ctx, "AuraGram MCP URL", AuraRemoteControl.getMcpEndpointUrl(ctx, useCloudflare));
            AuraUiHelper.showCopyBulletin(this, "Copied /mcp endpoint URL");
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showActivityLogSheet(Context ctx) {
        List<String> logs = AuraRemoteControl.getActivityLog();
        final String body = logs.isEmpty() ? "No remote MCP events recorded yet." : TextUtils.join("\n", logs);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "Remote Activity Log", logs.size() + " event(s) · live MCP telemetry");

        ScrollView scroll = new ScrollView(ctx);
        scroll.setBackground(AuraUiHelper.makeRoundedDrawable(0xFF0F172A, 0xFF1E293B, 14));
        scroll.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        TextView logTv = new TextView(ctx);
        logTv.setText(body);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        logTv.setTextColor(0xFFE2E8F0);
        logTv.setTextIsSelectable(true);
        scroll.addView(logTv);

        int maxH = Math.min(AndroidUtilities.dp(320), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.44f));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxH);
        sLp.topMargin = AndroidUtilities.dp(6);
        root.addView(scroll, sLp);
        root.setFlexChild(scroll, maxH);

        BottomSheet sheet = new BottomSheet.Builder(ctx, false)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, scroll, true);

        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setPadding(0, AndroidUtilities.dp(12), 0, AndroidUtilities.dp(2));

        TextView copyBtn = new TextView(ctx);
        copyBtn.setText("Copy Log");
        copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        copyBtn.setTypeface(AndroidUtilities.bold());
        copyBtn.setTextColor(Color.WHITE);
        copyBtn.setGravity(Gravity.CENTER);
        copyBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
        copyBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
        copyBtn.setOnClickListener(v -> {
            AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Activity Log", body);
            AuraUiHelper.showCopyBulletin(this, "Copied activity log");
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        footer.addView(copyBtn, cLp);

        if (!logs.isEmpty()) {
            TextView clearBtn = new TextView(ctx);
            clearBtn.setText("Clear");
            clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            clearBtn.setTypeface(AndroidUtilities.bold());
            clearBtn.setTextColor(AuraUiHelper.softRedText());
            clearBtn.setGravity(Gravity.CENTER);
            clearBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softRedBg(), 0, 12));
            clearBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
            clearBtn.setOnClickListener(v -> {
                AuraRemoteControl.clearActivityLog();
                sheet.dismiss();
                safeUpdateList(true);
                AuraUiHelper.showDeleteBulletin(this, "Activity log cleared");
            });
            LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f);
            clLp.leftMargin = AndroidUtilities.dp(8);
            footer.addView(clearBtn, clLp);
        }
        root.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        showDialog(sheet);
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
