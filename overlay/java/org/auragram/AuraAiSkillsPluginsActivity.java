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

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Hermes Skills, Built-in Free Plugins, Custom HTTP Webhook Plugins & /loop Automations.
 */
public class AuraAiSkillsPluginsActivity extends AuraBaseFragment {

    private static final int ID_WEB_SEARCH = 1;
    private static final int ID_WEB_FETCH = 2;
    private static final int ID_ADD_SKILL = 3;
    private static final int ID_ADD_PLUGIN = 4;
    private static final int ID_ADD_LOOP = 5;
    private static final int ID_SKILL_BASE = 100;
    private static final int ID_PLUGIN_BASE = 300;
    private static final int ID_LOOP_BASE = 500;

    private List<File> skills = new ArrayList<>();
    private List<AuraAiWorkspace.CustomPlugin> plugins = new ArrayList<>();
    private List<AuraAiWorkspace.LoopTask> loops = new ArrayList<>();

    @Override
    protected CharSequence getTitle() {
        return "Skills, Plugins & Loops";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        skills = AuraAiWorkspace.listSkillFiles(ctx);
        plugins = AuraAiWorkspace.loadCustomPlugins(ctx);
        loops = AuraAiWorkspace.loadLoops(ctx);

        // 1. Free Built-In Plugins
        items.add(UItem.asHeader("Built-In Free Plugins"));
        items.add(UItem.asButtonCheck(ID_WEB_SEARCH, "Live Web Search", "Free DuckDuckGo & Wikipedia.").setChecked(AuraAiWorkspace.isWebSearchEnabled(ctx)));
        items.add(UItem.asButtonCheck(ID_WEB_FETCH, "Web Page Reader", "Extract text from any URL.").setChecked(AuraAiWorkspace.isWebFetchEnabled(ctx)));
        items.add(UItem.asShadow(null));

        // 2. Hermes Markdown Skills
        items.add(UItem.asHeader("Hermes Skills (" + skills.size() + ")"));
        items.add(UItem.asButton(ID_ADD_SKILL, R.drawable.msg_add, "Create New Skill (.md)", "Custom"));
        for (int i = 0; i < skills.size(); i++) {
            File f = skills.get(i);
            boolean on = AuraAiWorkspace.isSkillEnabled(ctx, f.getName());
            items.add(UItem.asButton(ID_SKILL_BASE + i, f.getName(), on ? "Enabled" : "Off"));
        }
        items.add(UItem.asShadow("Skills teach Aura AI reusable workflows. Aura AI can also create new skills automatically."));

        // 3. Custom Webhook Plugins
        items.add(UItem.asHeader("Custom Webhook Plugins (" + plugins.size() + ")"));
        items.add(UItem.asButton(ID_ADD_PLUGIN, R.drawable.msg_add, "Add Custom HTTP Plugin", "GET / POST"));
        for (int i = 0; i < plugins.size(); i++) {
            AuraAiWorkspace.CustomPlugin p = plugins.get(i);
            items.add(UItem.asButton(ID_PLUGIN_BASE + i, p.name, p.enabled ? p.method : "Off"));
        }
        items.add(UItem.asShadow(null));

        // 4. Hermes /loop Automations
        items.add(UItem.asHeader("Saved Automations (" + loops.size() + ")"));
        items.add(UItem.asButton(ID_ADD_LOOP, R.drawable.msg_add, "Add Automation Task", "/loop"));
        for (int i = 0; i < loops.size(); i++) {
            AuraAiWorkspace.LoopTask t = loops.get(i);
            String title = t.prompt.length() > 30 ? t.prompt.substring(0, 30) + "..." : t.prompt;
            items.add(UItem.asButton(ID_LOOP_BASE + i, title, "Every " + t.intervalMinutes + "m"));
        }
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id == ID_WEB_SEARCH) {
            AuraAiWorkspace.setWebSearchEnabled(ctx, !AuraAiWorkspace.isWebSearchEnabled(ctx));
            listView.adapter.update(true);
        } else if (item.id == ID_WEB_FETCH) {
            AuraAiWorkspace.setWebFetchEnabled(ctx, !AuraAiWorkspace.isWebFetchEnabled(ctx));
            listView.adapter.update(true);
        } else if (item.id == ID_ADD_SKILL) {
            showSkillEditor(ctx, "", "");
        } else if (item.id == ID_ADD_PLUGIN) {
            showAddPluginDialog(ctx);
        } else if (item.id == ID_ADD_LOOP) {
            showAddLoopDialog(ctx);
        } else if (item.id >= ID_SKILL_BASE && item.id < ID_SKILL_BASE + skills.size()) {
            File f = skills.get(item.id - ID_SKILL_BASE);
            ItemOptions o = ItemOptions.makeOptions(this, view);
            boolean on = AuraAiWorkspace.isSkillEnabled(ctx, f.getName());
            o.add(R.drawable.aura_ic_general, on ? "Disable Skill" : "Enable Skill", () -> {
                AuraAiWorkspace.setSkillEnabled(ctx, f.getName(), !on);
                listView.adapter.update(true);
            });
            o.add(R.drawable.msg_edit, "Edit Skill", () -> showSkillEditor(ctx, f.getName(), AuraAiWorkspace.readTextRaw(f, 8192)));
            o.add(R.drawable.msg_delete, "Delete Skill", true, () -> {
                AuraAiWorkspace.deleteFile(ctx, "skills/" + f.getName());
                listView.adapter.update(true);
            });
            o.setGravity(Gravity.RIGHT).show();
        } else if (item.id >= ID_PLUGIN_BASE && item.id < ID_PLUGIN_BASE + plugins.size()) {
            int idx = item.id - ID_PLUGIN_BASE;
            AuraAiWorkspace.CustomPlugin p = plugins.get(idx);
            ItemOptions o = ItemOptions.makeOptions(this, view);
            o.add(R.drawable.aura_ic_general, p.enabled ? "Disable" : "Enable", () -> {
                p.enabled = !p.enabled;
                AuraAiWorkspace.saveCustomPlugins(ctx, plugins);
                listView.adapter.update(true);
            });
            o.add(R.drawable.msg_delete, "Delete Plugin", true, () -> {
                plugins.remove(idx);
                AuraAiWorkspace.saveCustomPlugins(ctx, plugins);
                listView.adapter.update(true);
            });
            o.setGravity(Gravity.RIGHT).show();
        } else if (item.id >= ID_LOOP_BASE && item.id < ID_LOOP_BASE + loops.size()) {
            int idx = item.id - ID_LOOP_BASE;
            AuraAiWorkspace.LoopTask t = loops.get(idx);
            ItemOptions o = ItemOptions.makeOptions(this, view);
            o.add(R.drawable.aura_ic_ai, "Run Now in Aura AI", () -> AuraAiChatFragment.openWithContext(this, t.prompt));
            o.add(R.drawable.msg_delete, "Delete Automation", true, () -> {
                loops.remove(idx);
                AuraAiWorkspace.saveLoops(ctx, loops);
                listView.adapter.update(true);
            });
            o.setGravity(Gravity.RIGHT).show();
        }
    }

    private void showSkillEditor(Context ctx, String existingName, String existingBody) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(10), AndroidUtilities.dp(20), AndroidUtilities.dp(4));

        EditText nameEt = new EditText(ctx);
        nameEt.setHint("Skill file name (e.g. crypto_helper.md)");
        nameEt.setText(existingName);
        form.addView(nameEt);

        EditText bodyEt = new EditText(ctx);
        bodyEt.setHint("Write instructions for Aura AI...");
        bodyEt.setMinLines(4);
        bodyEt.setText(existingBody);
        form.addView(bodyEt);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(TextUtils.isEmpty(existingName) ? "New Hermes Skill" : "Edit Skill");
        b.setView(form);
        b.setPositiveButton("Save", (d, w) -> {
            String n = nameEt.getText().toString().trim();
            if (n.isEmpty()) return;
            if (!n.endsWith(".md")) n += ".md";
            AuraAiWorkspace.writeFile(ctx, "skills/" + n, bodyEt.getText().toString());
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAddPluginDialog(Context ctx) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(10), AndroidUtilities.dp(20), AndroidUtilities.dp(4));

        EditText nameEt = new EditText(ctx);
        nameEt.setHint("Plugin name (e.g. weather_api)");
        form.addView(nameEt);

        EditText descEt = new EditText(ctx);
        descEt.setHint("Description for AI");
        form.addView(descEt);

        EditText urlEt = new EditText(ctx);
        urlEt.setHint("URL (use {{query}} for input)");
        form.addView(urlEt);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add HTTP Webhook Plugin");
        b.setView(form);
        b.setPositiveButton("Add", (d, w) -> {
            String n = nameEt.getText().toString().trim();
            String u = urlEt.getText().toString().trim();
            if (n.isEmpty() || u.isEmpty()) return;
            AuraAiWorkspace.CustomPlugin cp = new AuraAiWorkspace.CustomPlugin();
            cp.id = java.util.UUID.randomUUID().toString();
            cp.name = n;
            cp.description = descEt.getText().toString().trim();
            cp.url = u;
            cp.method = "GET";
            plugins.add(cp);
            AuraAiWorkspace.saveCustomPlugins(ctx, plugins);
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private void showAddLoopDialog(Context ctx) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(10), AndroidUtilities.dp(20), AndroidUtilities.dp(4));

        EditText promptEt = new EditText(ctx);
        promptEt.setHint("Prompt (e.g. Summarize my unread chats)");
        form.addView(promptEt);

        EditText minEt = new EditText(ctx);
        minEt.setHint("Interval in minutes (e.g. 60)");
        minEt.setText("60");
        form.addView(minEt);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Add /loop Automation");
        b.setView(form);
        b.setPositiveButton("Save", (d, w) -> {
            String pr = promptEt.getText().toString().trim();
            if (pr.isEmpty()) return;
            int mins = 60;
            try { mins = Math.max(5, Integer.parseInt(minEt.getText().toString().trim())); } catch (Throwable ignore) {}
            AuraAiWorkspace.LoopTask t = new AuraAiWorkspace.LoopTask();
            t.id = "loop_" + System.currentTimeMillis();
            t.prompt = pr;
            t.intervalMinutes = mins;
            loops.add(t);
            AuraAiWorkspace.saveLoops(ctx, loops);
            listView.adapter.update(true);
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
