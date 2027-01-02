package org.auragram;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 1-Tap AI Workflow Recipes for AuraGram v45.7.
 * Saves reusable multi-step prompts with optional {{topic}} / {{input}} placeholders.
 */
public final class AuraWorkflowManager {

    private static final String PREFS = "auragram_workflows";
    private static final String KEY_ITEMS = "workflows_json";
    private static final String KEY_SEEDED = "seeded_v1";
    private static final int MAX_RECIPES = 40;
    private static final ThreadLocal<Integer> WORKFLOW_RUN_DEPTH = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    public interface OnRunWorkflow {
        void onRun(WorkflowRecipe recipe, String resolvedPrompt);
    }

    public static final class WorkflowRecipe {
        public String id = "";
        public String name = "";
        public String description = "";
        public String prompt = "";
        public boolean builtIn = false;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id != null ? id : "");
                o.put("name", name != null ? name : "");
                o.put("description", description != null ? description : "");
                o.put("prompt", prompt != null ? prompt : "");
                o.put("builtIn", builtIn);
            } catch (Throwable ignore) {
            }
            return o;
        }

        public static WorkflowRecipe fromJson(JSONObject o) {
            WorkflowRecipe r = new WorkflowRecipe();
            if (o == null) return r;
            r.id = o.isNull("id") ? "" : o.optString("id", "");
            r.name = o.isNull("name") ? "" : o.optString("name", "");
            r.description = o.isNull("description") ? "" : o.optString("description", "");
            r.prompt = o.isNull("prompt") ? "" : o.optString("prompt", "");
            r.builtIn = o.optBoolean("builtIn", false);
            if (TextUtils.isEmpty(r.id)) r.id = shortId();
            return r;
        }

        public boolean needsInput() {
            if (TextUtils.isEmpty(prompt)) return false;
            return prompt.contains("{{topic}}") || prompt.contains("{{input}}");
        }

        public String resolvePrompt(String extraInput) {
            String val = extraInput != null ? extraInput.trim() : "";
            String out = prompt != null ? prompt : "";
            out = out.replace("{{topic}}", val).replace("{{input}}", val);
            return out.trim();
        }
    }

    private AuraWorkflowManager() {
    }

    private static String shortId() {
        return "wf_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static List<WorkflowRecipe> starterRecipes() {
        List<WorkflowRecipe> list = new ArrayList<>();
        list.add(makeStarter("wf_tech_brief", "Daily Tech & AI Brief", "Top 5 updates saved to research/daily_brief.md",
                "Search the web for today's top 5 AI and technology developments, write a concise bullet summary with links, and save it to research/daily_brief.md."));
        list.add(makeStarter("wf_unread_digest", "Unread Chats Digest", "Prioritized action list from unread Telegram chats",
                "List my unread Telegram chats, read the latest unread messages from the top 5 active chats, and give me a prioritized action list."));
        list.add(makeStarter("wf_crypto_pulse", "Crypto & TON Pulse", "Live prices & 24h changes for BTC, ETH, SOL, TON",
                "Fetch live prices and 24h changes for BTC, ETH, SOL, and TON and give a short, plain-English market summary."));
        list.add(makeStarter("wf_vault_health", "Workspace & Vault Health", "Quick audit of app context, Vault & workspace files",
                "Audit my AuraGram app context, Vault health, and workspace files, and highlight anything that needs attention."));
        list.add(makeStarter("wf_research_topic", "Research Topic Report", "Deep Markdown report saved to research/ ({{topic}})",
                "Research {{topic}} thoroughly using live web search, synthesize key facts and sources into a structured Markdown report, and save it in research/."));
        return list;
    }

    private static WorkflowRecipe makeStarter(String id, String name, String desc, String prompt) {
        WorkflowRecipe r = new WorkflowRecipe();
        r.id = id;
        r.name = name;
        r.description = desc;
        r.prompt = prompt;
        r.builtIn = true;
        return r;
    }

    public static synchronized List<WorkflowRecipe> loadRecipes(Context ctx) {
        List<WorkflowRecipe> out = new ArrayList<>();
        if (ctx == null) return out;
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!p.getBoolean(KEY_SEEDED, false)) {
            List<WorkflowRecipe> starters = starterRecipes();
            saveRecipes(ctx, starters);
            p.edit().putBoolean(KEY_SEEDED, true).apply();
            return starters;
        }
        try {
            JSONArray arr = new JSONArray(p.getString(KEY_ITEMS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                WorkflowRecipe r = WorkflowRecipe.fromJson(o);
                if (!TextUtils.isEmpty(r.name) && !TextUtils.isEmpty(r.prompt)) {
                    out.add(r);
                }
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static synchronized void saveRecipes(Context ctx, List<WorkflowRecipe> list) {
        if (ctx == null) return;
        JSONArray arr = new JSONArray();
        if (list != null) {
            int count = 0;
            for (WorkflowRecipe r : list) {
                if (r == null || TextUtils.isEmpty(r.name) || TextUtils.isEmpty(r.prompt)) continue;
                arr.put(r.toJson());
                if (++count >= MAX_RECIPES) break;
            }
        }
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SEEDED, true)
                .putString(KEY_ITEMS, arr.toString())
                .apply();
    }

    public static JSONArray exportJson(Context ctx) {
        JSONArray arr = new JSONArray();
        for (WorkflowRecipe r : loadRecipes(ctx)) arr.put(r.toJson());
        return arr;
    }

    public static void importJson(Context ctx, JSONArray arr) {
        if (ctx == null || arr == null) return;
        List<WorkflowRecipe> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) list.add(WorkflowRecipe.fromJson(o));
        }
        saveRecipes(ctx, list);
    }

    public static WorkflowRecipe findRecipe(Context ctx, String nameOrId) {
        if (TextUtils.isEmpty(nameOrId)) return null;
        String q = nameOrId.trim().toLowerCase(Locale.US);
        List<WorkflowRecipe> list = loadRecipes(ctx);
        for (WorkflowRecipe r : list) {
            if (r.id.equalsIgnoreCase(q) || r.name.equalsIgnoreCase(q)) return r;
        }
        WorkflowRecipe match = null;
        for (WorkflowRecipe r : list) {
            if (r.name.toLowerCase(Locale.US).contains(q)) {
                if (match != null) return null;
                match = r;
            }
        }
        return match;
    }

    public static void openWorkflowInAiChat(BaseFragment host, Context ctx, WorkflowRecipe wf, String extraInput) {
        if (host == null || wf == null) return;
        String resolved = wf.resolvePrompt(extraInput);
        Bundle b = new Bundle();
        b.putBoolean("hasMainTabs", false);
        b.putString("initialPrompt", resolved);
        b.putBoolean("autoSendPrompt", true);
        host.presentFragment(new AuraAiChatFragment(b));
    }

    public static void showWorkflowsSheet(BaseFragment host, Context ctx, OnRunWorkflow callback) {
        showWorkflowsSheet(host, ctx, callback, null);
    }

    public static void showWorkflowsSheet(BaseFragment host, Context ctx, OnRunWorkflow callback, Runnable onChanged) {
        if (host == null || ctx == null) return;
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, "AI Workflows", "1-tap reusable recipes. Tap Run or \u22EE to edit.");

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout listCol = new LinearLayout(ctx);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        sv.addView(listCol, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int maxH = Math.min(AndroidUtilities.dp(360), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.50f));
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        root.setFlexChild(sv, maxH);

        TextView addBtn = new TextView(ctx);
        addBtn.setText("+ New Workflow");
        addBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        addBtn.setTypeface(AndroidUtilities.bold());
        addBtn.setTextColor(Color.WHITE);
        addBtn.setGravity(Gravity.CENTER);
        addBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        addBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        root.addView(addBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 2));

        final BottomSheet sheet = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(root)
                .create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);
        final List<android.app.Dialog> childDialogs = new ArrayList<>();
        sheet.setOnDismissListener(d -> {
            for (android.app.Dialog cd : new ArrayList<>(childDialogs)) {
                try { if (cd != null && cd.isShowing()) cd.dismiss(); } catch (Throwable ignore) {}
            }
            childDialogs.clear();
        });

        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            listCol.removeAllViews();
            List<WorkflowRecipe> items = loadRecipes(ctx);
            if (items.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText("No workflow recipes yet. Tap + New Workflow to save a 1-tap prompt.");
                empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
                empty.setTextColor(AuraUiHelper.textSecondary());
                empty.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(18), AndroidUtilities.dp(8), AndroidUtilities.dp(18));
                empty.setGravity(Gravity.CENTER);
                listCol.addView(empty);
                return;
            }
            for (final WorkflowRecipe r : items) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.surfaceAltBg(), AuraUiHelper.cardBorder(), 14));
                row.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));

                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(LinearLayout.VERTICAL);
                TextView title = new TextView(ctx);
                title.setText(r.name);
                title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                title.setTypeface(AndroidUtilities.bold());
                title.setTextColor(AuraUiHelper.textPrimary());
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(title);

                TextView desc = new TextView(ctx);
                desc.setText(!TextUtils.isEmpty(r.description) ? r.description : r.prompt);
                desc.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
                desc.setTextColor(AuraUiHelper.textSecondary());
                desc.setMaxLines(2);
                desc.setEllipsize(TextUtils.TruncateAt.END);
                desc.setPadding(0, AndroidUtilities.dp(2), 0, 0);
                col.addView(desc);
                row.addView(col, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 8, 0));

                TextView runBtn = new TextView(ctx);
                runBtn.setText("Run");
                runBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
                runBtn.setTypeface(AndroidUtilities.bold());
                runBtn.setTextColor(Color.WHITE);
                runBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(7), AndroidUtilities.dp(14), AndroidUtilities.dp(7));
                runBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 12));
                View.OnClickListener runClick = v -> {
                    AuraUiHelper.hapticTap(v);
                    if (r.needsInput()) {
                        promptWorkflowInput(host, ctx, childDialogs, r, extra -> {
                            sheet.dismiss();
                            String resolved = r.resolvePrompt(extra);
                            if (callback != null) callback.onRun(r, resolved);
                            else openWorkflowInAiChat(host, ctx, r, extra);
                        });
                    } else {
                        sheet.dismiss();
                        String resolved = r.resolvePrompt("");
                        if (callback != null) callback.onRun(r, resolved);
                        else openWorkflowInAiChat(host, ctx, r, "");
                    }
                };
                runBtn.setOnClickListener(runClick);
                row.addView(runBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
                Runnable openMenu = () -> {
                    AlertDialog.Builder mb = new AlertDialog.Builder(ctx);
                    mb.setTitle(r.name);
                    mb.setItems(new String[]{"Run Recipe", "Edit Recipe", "Delete Recipe"}, (d, which) -> {
                        if (which == 0) {
                            runClick.onClick(row);
                        } else if (which == 1) {
                            showEditDialog(host, ctx, childDialogs, r, () -> {
                                render[0].run();
                                if (onChanged != null) onChanged.run();
                            });
                        } else if (which == 2) {
                            List<WorkflowRecipe> cur = loadRecipes(ctx);
                            cur.removeIf(x -> x.id.equals(r.id));
                            saveRecipes(ctx, cur);
                            render[0].run();
                            if (onChanged != null) onChanged.run();
                        }
                    });
                    showChildDialog(host, childDialogs, mb.create());
                };
                ImageView moreBtn = new ImageView(ctx);
                moreBtn.setImageResource(R.drawable.ic_ab_other);
                moreBtn.setColorFilter(AuraUiHelper.textSecondary());
                moreBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                moreBtn.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4), AndroidUtilities.dp(4));
                moreBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(Color.TRANSPARENT, 0, 16));
                moreBtn.setContentDescription("Recipe options");
                moreBtn.setOnClickListener(v -> {
                    AuraUiHelper.hapticTap(v);
                    openMenu.run();
                });
                row.addView(moreBtn, LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL, 4, 0, 0, 0));
                row.setOnClickListener(runClick);
                row.setOnLongClickListener(v -> {
                    AuraUiHelper.hapticLongPress(v);
                    openMenu.run();
                    return true;
                });
                listCol.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
            }
        };
        addBtn.setOnClickListener(v -> showEditDialog(host, ctx, childDialogs, null, () -> {
            render[0].run();
            if (onChanged != null) onChanged.run();
        }));
        render[0].run();
        host.showDialog(sheet);
    }

    private static void showChildDialog(BaseFragment host, List<android.app.Dialog> tracked, android.app.Dialog child) {
        if (host == null || child == null) return;
        android.app.Activity act = host.getParentActivity();
        if (act == null || act.isFinishing() || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            return;
        }
        if (tracked != null) {
            tracked.add(child);
            child.setOnDismissListener(d -> tracked.remove(child));
        }
        child.show();
    }

    private interface InputCallback {
        void onValue(String val);
    }

    private static void promptWorkflowInput(BaseFragment host, Context ctx, List<android.app.Dialog> tracked, WorkflowRecipe r, InputCallback cb) {
        EditText et = AuraUiHelper.createStyledInput(ctx, "Enter topic or input...", "", false);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(r.name);
        b.setView(AuraUiHelper.wrapDialogField(ctx, et));
        b.setPositiveButton("Run", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog dlg = b.create();
        showChildDialog(host, tracked, dlg);
        View pos = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (pos != null) {
            pos.setOnClickListener(v -> {
                String val = et.getText().toString().trim();
                if (TextUtils.isEmpty(val)) {
                    et.setError("Please enter a topic or input");
                    et.requestFocus();
                    android.widget.Toast.makeText(ctx, "Please enter a topic or input", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                dlg.dismiss();
                cb.onValue(val);
            });
        }
    }

    private static void showEditDialog(BaseFragment host, Context ctx, List<android.app.Dialog> tracked, WorkflowRecipe existing, Runnable onSaved) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(8), AndroidUtilities.dp(18), AndroidUtilities.dp(4));

        EditText nameEt = AuraUiHelper.createStyledInput(ctx, "Recipe name (e.g. Morning Brief)", existing != null ? existing.name : "", false);
        EditText descEt = AuraUiHelper.createStyledInput(ctx, "Short description (optional)", existing != null ? existing.description : "", false);
        EditText promptEt = AuraUiHelper.createStyledInput(ctx, "Prompt (use {{topic}})", existing != null ? existing.prompt : "", false);
        promptEt.setSingleLine(false);
        promptEt.setMinLines(3);
        promptEt.setGravity(Gravity.TOP | Gravity.START);

        form.addView(nameEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        form.addView(descEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        form.addView(promptEt, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ScrollView sv = new ScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(form);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(existing != null ? "Edit Workflow" : "New Workflow");
        b.setView(sv);
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog dlg = b.create();
        showChildDialog(host, tracked, dlg);
        View pos = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (pos != null) {
            pos.setOnClickListener(v -> {
                String name = nameEt.getText().toString().trim();
                String desc = descEt.getText().toString().trim();
                String prompt = promptEt.getText().toString().trim();
                if (TextUtils.isEmpty(name) || TextUtils.isEmpty(prompt)) {
                    EditText bad = TextUtils.isEmpty(name) ? nameEt : promptEt;
                    bad.setError("Name and prompt are required");
                    bad.requestFocus();
                    android.widget.Toast.makeText(ctx, "Name and prompt are required", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                List<WorkflowRecipe> list = loadRecipes(ctx);
                if (existing != null) {
                    for (WorkflowRecipe r : list) {
                        if (r.id.equals(existing.id)) {
                            r.name = name;
                            r.description = desc;
                            r.prompt = prompt;
                            r.builtIn = false;
                            break;
                        }
                    }
                } else {
                    WorkflowRecipe r = new WorkflowRecipe();
                    r.id = shortId();
                    r.name = name;
                    r.description = desc;
                    r.prompt = prompt;
                    list.add(0, r);
                }
                saveRecipes(ctx, list);
                if (onSaved != null) onSaved.run();
                dlg.dismiss();
                AuraUiHelper.showSuccessBulletin(host, "Saved workflow: " + name);
            });
        }
    }

    public static String handleTool(Context ctx, String action, String nameOrId, String description,
                                    String prompt, String input, AtomicBoolean cancelled) {
        String act = action != null ? action.trim().toLowerCase(Locale.US) : "list";
        switch (act) {
            case "list": {
                List<WorkflowRecipe> list = loadRecipes(ctx);
                if (list.isEmpty()) return "No workflow recipes saved.";
                StringBuilder sb = new StringBuilder();
                sb.append("AI Workflows (").append(list.size()).append("):\n");
                for (WorkflowRecipe r : list) {
                    sb.append("- ").append(r.name).append(" [id=").append(r.id).append("]");
                    if (r.needsInput()) sb.append(" {{topic}}");
                    if (!TextUtils.isEmpty(r.description)) sb.append(" — ").append(r.description);
                    sb.append("\n");
                }
                return sb.toString().trim();
            }
            case "create": {
                if (TextUtils.isEmpty(nameOrId) || TextUtils.isEmpty(prompt)) {
                    return "ERROR: name and prompt are required to create a workflow.";
                }
                List<WorkflowRecipe> list = loadRecipes(ctx);
                if (list.size() >= MAX_RECIPES) {
                    return "ERROR: Maximum of " + MAX_RECIPES + " workflow recipes reached.";
                }
                WorkflowRecipe r = new WorkflowRecipe();
                r.id = shortId();
                r.name = nameOrId.trim();
                r.description = description != null ? description.trim() : "";
                r.prompt = prompt.trim();
                list.add(0, r);
                saveRecipes(ctx, list);
                return "Created workflow '" + r.name + "' (id=" + r.id + ").";
            }
            case "delete": {
                WorkflowRecipe target = findRecipe(ctx, nameOrId);
                if (target == null) return "ERROR: Workflow not found: " + nameOrId;
                List<WorkflowRecipe> list = loadRecipes(ctx);
                list.removeIf(x -> x.id.equals(target.id));
                saveRecipes(ctx, list);
                return "Deleted workflow '" + target.name + "'.";
            }
            case "run": {
                int depth = WORKFLOW_RUN_DEPTH.get() != null ? WORKFLOW_RUN_DEPTH.get() : 0;
                if (depth >= 1) {
                    return "ERROR: Nested workflow execution is not allowed.";
                }
                WorkflowRecipe target = findRecipe(ctx, nameOrId);
                if (target == null) return "ERROR: Workflow not found: " + nameOrId;
                if (target.needsInput() && TextUtils.isEmpty(input)) {
                    return "ERROR: Workflow '" + target.name + "' requires input for {{topic}}.";
                }
                String resolved = target.resolvePrompt(input);
                WORKFLOW_RUN_DEPTH.set(depth + 1);
                try {
                    return AuraAiAgent.runHeadlessAutomationSync(ctx, resolved, null, cancelled, false);
                } finally {
                    WORKFLOW_RUN_DEPTH.set(depth);
                }
            }
            default:
                return "ERROR: Unknown workflow action '" + act + "'. Use: list, create, run, delete.";
        }
    }
}
