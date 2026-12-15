package org.auragram;

import android.content.Context;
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

import java.util.ArrayList;
import java.util.List;

/**
 * MCP (Model Context Protocol) Server Manager for Aura AI.
 * Add remote Streamable-HTTP MCP servers, test & discover live tools, toggle or delete.
 */
public class AuraAiMcpActivity extends AuraBaseFragment {

    private static final int ID_ADD = 1;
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
        items.add(UItem.asButton(ID_ADD, R.drawable.msg_add, "Add MCP Server", "HTTP / JSON-RPC"));
        items.add(UItem.asShadow("Connect any Streamable-HTTP MCP server (Google Drive, GitHub, Notion, Databases, Custom). Discovered tools are automatically available to Aura AI."));

        items.add(UItem.asHeader("Connected Servers (" + servers.size() + ")"));
        if (servers.isEmpty()) {
            items.add(UItem.asShadow("No MCP servers configured yet."));
        } else {
            for (int i = 0; i < servers.size(); i++) {
                AuraMcpClient.McpServer s = servers.get(i);
                String right = (s.enabled ? "" : "[OFF] ") + s.lastStatus;
                items.add(UItem.asButton(ID_BASE + i, s.name, right));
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
        } else if (item.id >= ID_BASE && item.id < ID_BASE + servers.size()) {
            AuraMcpClient.McpServer s = servers.get(item.id - ID_BASE);
            ItemOptions o = ItemOptions.makeOptions(this, view);
            o.add(R.drawable.aura_ic_sync, "Test & Discover Tools", () -> {
                Toast.makeText(ctx, "Connecting to " + s.name + "...", Toast.LENGTH_SHORT).show();
                AuraMcpClient.discoverToolsAsync(ctx, s, (ok, summary, tools) -> {
                    Toast.makeText(ctx, s.name + ": " + summary, Toast.LENGTH_LONG).show();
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

    private void showEditDialog(Context ctx, AuraMcpClient.McpServer server, boolean isNew) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(10), AndroidUtilities.dp(20), AndroidUtilities.dp(4));

        EditText nameEt = new EditText(ctx);
        nameEt.setHint("Server Name (e.g. GitHub MCP)");
        nameEt.setText(server.name != null ? server.name : "");
        form.addView(nameEt);

        EditText urlEt = new EditText(ctx);
        urlEt.setHint("https://mcp.example.com/mcp");
        urlEt.setText(server.url != null ? server.url : "");
        form.addView(urlEt);

        EditText tokEt = new EditText(ctx);
        tokEt.setHint("Bearer Token (optional)");
        tokEt.setText(server.authToken != null ? server.authToken : "");
        form.addView(tokEt);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isNew ? "Add MCP Server" : "Edit MCP Server");
        b.setView(form);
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
                Toast.makeText(ctx, server.name + ": " + summary, Toast.LENGTH_LONG).show();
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
