package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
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

    private static final ExecutorService TEST_EXEC = Executors.newSingleThreadExecutor();
    private boolean testingCf = false;
    private final Runnable statusListener = () -> {
        if (!isFinished && getParentActivity() != null && listView != null && listView.adapter != null) {
            listView.adapter.update(true);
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
            listView.adapter.update(false);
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
                on ? "Remote Relay Active" : "Remote Relay Standby",
                on ? (toolCount + " MCP Tools") : "0 MB RAM",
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

        // 2. MCP Setup & Testing (uniform monochrome icons on all rows)
        items.add(UItem.asHeader("MCP Setup & Testing"));
        items.add(UItem.asButton(ID_PERMISSION, R.drawable.aura_ic_shield, "Access Level", AuraRemoteControl.isFullControl(ctx) ? "Full Control" : "Read-Only"));
        String devName = AuraRemoteControl.getDeviceName(ctx);
        String devLabel = devName.length() > 16 ? (devName.substring(0, 15) + "\u2026") : devName;
        items.add(UItem.asButton(ID_DEVICE_NAME, R.drawable.aura_ic_general, "Device Name", devLabel));
        int mins = AuraRemoteControl.getAutoOffMinutes(ctx);
        items.add(UItem.asButton(ID_AUTO_OFF, R.drawable.aura_ic_timer, "Auto-Off Timer", mins == 0 ? "Never" : (mins + " min")));
        items.add(UItem.asButton(ID_COPY_CF_CONFIG, R.drawable.msg_copy, "Copy Cloudflare MCP", "JSON").accent());
        items.add(UItem.asButton(ID_TEST_CF, R.drawable.aura_ic_remote, "Test Connection", "Ping"));
        items.add(UItem.asButton(ID_CF_URL, R.drawable.aura_ic_globe, "Worker URL", "Edit"));
        items.add(UItem.asButton(ID_COPY_LOCAL_CONFIG, R.drawable.msg_link2, "Copy Local MCP", AuraRemoteControl.getLocalIpAddress()));
        items.add(UItem.asShadow("Global Endpoint: " + AuraRemoteControl.getCloudflareUrl(ctx) + "/mcp"));

        // 3. Security & Activity (uniform monochrome icons on all rows)
        items.add(UItem.asHeader("Security & Activity"));
        items.add(UItem.asButton(ID_TOKEN, R.drawable.aura_ic_key, "Copy Bearer Token", masked));
        items.add(UItem.asButton(ID_REGEN_TOKEN, R.drawable.msg_retry, "Regenerate Secret Token"));
        List<String> logs = AuraRemoteControl.getActivityLog();
        items.add(UItem.asButton(ID_VIEW_LOG, R.drawable.aura_ic_terminal, "Remote Activity Log", logs.size() + " event(s)"));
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
                    Toast.makeText(ctx, "Remote AI Control OFF", Toast.LENGTH_SHORT).show();
                } else {
                    AuraRemoteControl.start(ctx);
                    if (AuraRemoteControl.isRunning()) {
                        Toast.makeText(ctx, "Remote AI Control ON — ready for Antigravity / OpenCode", Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(ctx, "Enable Cloudflare Global Relay or Local Server first", Toast.LENGTH_LONG).show();
                    }
                }
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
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
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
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
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
                o.addChecked(!full, "Read-Only (Safe Inspect)", () -> {
                    AuraRemoteControl.setFullControl(ctx, false);
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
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
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_ENABLE_CF:
                AuraRemoteControl.setCloudflareEnabled(ctx, !AuraRemoteControl.isCloudflareEnabled(ctx));
                AuraRemoteControl.restartIfRunning(ctx);
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
                break;
            case ID_CF_URL: {
                EditText et = AuraUiHelper.createStyledInput(ctx, "https://your-worker.workers.dev", AuraRemoteControl.getCloudflareUrl(ctx), false);
                AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                b.setTitle("Cloudflare Worker URL");
                b.setView(AuraUiHelper.wrapDialogField(ctx, et));
                b.setPositiveButton("Save", (d, w) -> {
                    AuraRemoteControl.setCloudflareUrl(ctx, et.getText() != null ? et.getText().toString() : "");
                    AuraRemoteControl.restartIfRunning(ctx);
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
                b.setNegativeButton("Cancel", null);
                showDialog(b.create());
                break;
            }
            case ID_COPY_CF_CONFIG:
                AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Cloudflare MCP", AuraRemoteControl.buildMcpClientConfigJson(ctx, true));
                Toast.makeText(ctx, "Copied Cloudflare MCP config JSON", Toast.LENGTH_LONG).show();
                break;
            case ID_TEST_CF:
                if (testingCf) return;
                testingCf = true;
                Toast.makeText(ctx, "Testing Cloudflare Worker...", Toast.LENGTH_SHORT).show();
                final Context app = ctx.getApplicationContext();
                TEST_EXEC.execute(() -> {
                    String res = AuraRemoteControl.testCloudflareConnection(app);
                    AndroidUtilities.runOnUIThread(() -> {
                        testingCf = false;
                        Activity act = getParentActivity();
                        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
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
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
                break;
            case ID_COPY_LOCAL_CONFIG:
                AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Local MCP", AuraRemoteControl.buildMcpClientConfigJson(ctx, false));
                Toast.makeText(ctx, "Copied Local MCP config JSON", Toast.LENGTH_LONG).show();
                break;
            case ID_TOKEN:
                AuraWebAppHelper.copyToClipboard(ctx, "AuraGram Bearer Token", AuraRemoteControl.getOrCreateToken(ctx));
                Toast.makeText(ctx, "Copied Bearer Token", Toast.LENGTH_SHORT).show();
                break;
            case ID_REGEN_TOKEN:
                AuraRemoteControl.regenerateToken(ctx);
                Toast.makeText(ctx, "Generated new Bearer Token", Toast.LENGTH_SHORT).show();
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
                break;
            case ID_VIEW_LOG: {
                List<String> logs = AuraRemoteControl.getActivityLog();
                String body = logs.isEmpty() ? "No remote events yet." : TextUtils.join("\n", logs);
                AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                b.setTitle("Remote Activity Log");
                b.setMessage(body);
                if (!logs.isEmpty()) {
                    b.setNeutralButton("Clear Log", (d, w) -> {
                        AuraRemoteControl.clearActivityLog();
                        if (listView != null && listView.adapter != null) listView.adapter.update(true);
                        Toast.makeText(ctx, "Activity log cleared", Toast.LENGTH_SHORT).show();
                    });
                }
                b.setPositiveButton("OK", null);
                showDialog(b.create());
                break;
            }
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
