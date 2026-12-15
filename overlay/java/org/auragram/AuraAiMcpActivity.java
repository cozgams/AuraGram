package org.auragram;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.List;

/**
 * MCP (Model Context Protocol) Server Manager for Aura AI.
 * Add remote Streamable-HTTP MCP servers, test & discover live tools, toggle or delete.
 */
public class AuraAiMcpActivity extends AuraBaseFragment {

    private static final int ID_ADD = 1;
    private static final int ID_ADD_PRESET = 2;
    private static final int ID_BASE = 100;
    private List<AuraMcpClient.McpServer> servers = new ArrayList<>();

    @Override
    protected CharSequence getTitle() {
        return "MCP Servers";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        servers = AuraMcpClient.loadServers(ctx);

        items.add(UItem.asHeader("Model Context Protocol"));
        items.add(UItem.asButton(ID_ADD_PRESET, R.drawable.aura_ic_mcp, "Free MCP Presets", AuraMcpClient.FREE_PRESETS.length + " free"));
        items.add(UItem.asButton(ID_ADD, R.drawable.msg_add, "Add Custom MCP", "HTTP"));
        items.add(UItem.asShadow("Connect any Streamable-HTTP MCP server. Free presets need zero API keys and give Aura AI live documentation and GitHub code search."));

        items.add(UItem.asHeader("Connected Servers (" + servers.size() + ")"));
        if (servers.isEmpty()) {
            items.add(UItem.asShadow("No MCP servers configured yet."));
        } else {
            for (int i = 0; i < servers.size(); i++) {
                AuraMcpClient.McpServer s = servers.get(i);
                String right = (s.enabled ? "" : "[OFF] ") + s.lastStatus;
                items.add(UItem.asButton(ID_BASE + i, R.drawable.aura_ic_mcp, s.name, right));
            }
            items.add(UItem.asShadow("Tap a server to discover tools, inspect tool list, edit, or delete."));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id == ID_ADD) {
            showEditDialog(ctx, new AuraMcpClient.McpServer(), true);
        } else if (item.id == ID_ADD_PRESET) {
            showFreePresetDialog(ctx);
        } else if (item.id >= ID_BASE && item.id < ID_BASE + servers.size()) {
            AuraMcpClient.McpServer s = servers.get(item.id - ID_BASE);
            ItemOptions o = ItemOptions.makeOptions(this, view);
            o.add(R.drawable.aura_ic_sync, "Test & Discover Tools", () -> {
                Toast.makeText(ctx, "Connecting to " + s.name + "...", Toast.LENGTH_SHORT).show();
                AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                    if (getParentActivity() == null) return;
                    Toast.makeText(getParentActivity(), s.name + ": " + summary, Toast.LENGTH_LONG).show();
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                });
            });
            o.add(R.drawable.msg_folders, "View Discovered Tools (" + s.tools.size() + ")", () -> {
                StringBuilder sb = new StringBuilder();
                for (AuraMcpClient.McpTool t : s.tools) {
                    sb.append("• ").append(t.name);
                    if (!TextUtils.isEmpty(t.description)) sb.append(" — ").append(t.description);
                    sb.append("\n");
                }
                AlertDialog.Builder b = new AlertDialog.Builder(ctx);
                b.setTitle(s.name + " Tools");
                b.setMessage(sb.length() > 0 ? sb.toString().trim() : "No tools discovered yet. Tap 'Test & Discover Tools' first.");
                b.setPositiveButton("OK", null);
                showDialog(b.create());
            });
            if (!s.tools.isEmpty()) {
                o.add(R.drawable.aura_ic_mcp, "Test Tool Live", () -> showTestToolDialog(ctx, s));
            }
            o.add(R.drawable.msg_edit, "Edit Server", () -> showEditDialog(ctx, s, false));
            o.add(R.drawable.aura_ic_general, s.enabled ? "Disable" : "Enable", () -> {
                s.enabled = !s.enabled;
                AuraMcpClient.upsertServer(ctx, s);
                listView.adapter.update(true);
            });
            o.add(R.drawable.msg_delete, "Delete Server", true, () -> {
                AuraMcpClient.deleteServer(ctx, s.id);
                listView.adapter.update(true);
            });
            o.setGravity(Gravity.RIGHT).show();
        }
    }

    private void showFreePresetDialog(Context ctx) {
        String[] labels = new String[AuraMcpClient.FREE_PRESETS.length];
        for (int i = 0; i < AuraMcpClient.FREE_PRESETS.length; i++) {
            labels[i] = AuraMcpClient.FREE_PRESETS[i][0] + " — " + AuraMcpClient.FREE_PRESETS[i][2];
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("1-Tap Free MCP Servers");
        b.setItems(labels, (d, which) -> {
            String[] p = AuraMcpClient.FREE_PRESETS[which];
            AuraMcpClient.McpServer found = null;
            for (AuraMcpClient.McpServer existing : servers) {
                if (existing.url != null && existing.url.trim().equalsIgnoreCase(p[1])) {
                    found = existing;
                    break;
                }
            }
            final AuraMcpClient.McpServer target = found != null ? found : new AuraMcpClient.McpServer();
            target.name = p[0];
            target.url = p[1];
            target.enabled = true;
            AuraMcpClient.upsertServer(ctx, target);
            if (listView != null && listView.adapter != null) listView.adapter.update(true);
            Toast.makeText(ctx, "Connecting to " + target.name + "...", Toast.LENGTH_SHORT).show();
            AuraMcpClient.discoverToolsAsync(ctx, target, (ok, summary, tools) -> {
                if (getParentActivity() == null) return;
                Toast.makeText(getParentActivity(), target.name + ": " + summary, Toast.LENGTH_LONG).show();
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
            });
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showTestToolDialog(Context ctx, AuraMcpClient.McpServer server) {
        String[] names = new String[server.tools.size()];
        for (int i = 0; i < server.tools.size(); i++) {
            names[i] = server.tools.get(i).name;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Pick Tool to Test (" + server.name + ")");
        b.setItems(names, (d, which) -> {
            String toolName = names[which];
            EditText argsEt = AuraUiHelper.createStyledInput(ctx, "{\"query\":\"...\"}", "{}", false);
            AlertDialog.Builder runDlg = new AlertDialog.Builder(ctx);
            runDlg.setTitle("Run " + toolName);
            runDlg.setView(AuraUiHelper.wrapDialogField(ctx, argsEt));
            runDlg.setPositiveButton("Execute", (d2, w2) -> {
                JSONObject args;
                try {
                    String raw = argsEt.getText().toString().trim();
                    args = TextUtils.isEmpty(raw) ? new JSONObject() : new JSONObject(raw);
                } catch (Throwable e) {
                    Toast.makeText(ctx, "Invalid JSON arguments", Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(ctx, "Running " + toolName + "...", Toast.LENGTH_SHORT).show();
                AuraMcpClient.callToolAsync(ctx, server.id, toolName, args, output -> {
                    Context act = getParentActivity();
                    if (act == null) return;
                    AlertDialog.Builder outDlg = new AlertDialog.Builder(act);
                    outDlg.setTitle(toolName + " Result");
                    outDlg.setMessage(output.length() > 3500 ? (output.substring(0, 3500) + "\n... [truncated]") : output);
                    outDlg.setPositiveButton("OK", null);
                    showDialog(outDlg.create());
                });
            });
            runDlg.setNegativeButton("Cancel", null);
            showDialog(runDlg.create());
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showEditDialog(Context ctx, AuraMcpClient.McpServer server, boolean isNew) {
        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Server Name (e.g. GitHub MCP)", server.name != null ? server.name : "", false);
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, "https://mcp.example.com/mcp", server.url != null ? server.url : "", false);
        EditText tokEt = AuraUiHelper.createStyledInput(ctx, "Bearer Token (optional)", server.authToken != null ? server.authToken : "", false);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isNew ? "Add MCP Server" : "Edit MCP Server");
        b.setView(AuraUiHelper.wrapDialogField(ctx, nameEt, urlEt, tokEt));
        b.setPositiveButton("Save & Discover", (d, w) -> {
            server.name = nameEt.getText().toString().trim();
            server.url = urlEt.getText().toString().trim();
            server.authToken = tokEt.getText().toString().trim();
            if (TextUtils.isEmpty(server.name) || TextUtils.isEmpty(server.url)) {
                Toast.makeText(ctx, "Name and URL are required", Toast.LENGTH_SHORT).show();
                return;
            }
            AuraMcpClient.upsertServer(ctx, server);
            listView.adapter.update(true);
            AuraMcpClient.discoverToolsAsync(ctx, server, (ok, summary, tools) -> {
                if (getParentActivity() == null) return;
                Toast.makeText(getParentActivity(), server.name + ": " + summary, Toast.LENGTH_LONG).show();
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
            });
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
