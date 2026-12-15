package org.auragram;

import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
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
 * Multi-Provider & Multi-Key API Router Manager with Live Key Tester.
 * Supports unlimited API keys including multiple keys for the same provider.
 */
public class AuraAiKeysActivity extends AuraBaseFragment {

    private static final int ID_ROUTING_MODE = 1;
    private static final int ID_ADD_KEY = 2;
    private static final int ID_TEST_ALL = 3;
    private static final int ID_KEY_BASE = 100;

    private List<AuraAiKeyRouter.KeyEntry> cachedKeys = new ArrayList<>();

    @Override
    protected CharSequence getTitle() {
        return "API Keys & Router";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        cachedKeys = AuraAiKeyRouter.loadKeys(ctx);

        items.add(UItem.asHeader("Router Strategy"));
        int mode = Math.max(0, Math.min(2, AuraAiKeyRouter.getRoutingMode(ctx)));
        items.add(UItem.asButton(ID_ROUTING_MODE, "Routing mode", AuraAiKeyRouter.ROUTING_LABELS[mode]));
        items.add(UItem.asButton(ID_ADD_KEY, R.drawable.msg_add, "Add API Key", "10 presets"));
        items.add(UItem.asButton(ID_TEST_ALL, R.drawable.aura_ic_sync, "Test All Keys", cachedKeys.size() + " total"));
        items.add(UItem.asShadow("Add multiple keys for the same provider (e.g. 5 Gemini keys + 3 Groq keys). Rate-limited keys (429) cool down automatically and failover to the next key."));

        items.add(UItem.asHeader("Configured Keys (" + cachedKeys.size() + ")"));
        if (cachedKeys.isEmpty()) {
            items.add(UItem.asShadow("Built-in Cloudflare Free AI (Llama 3.3 70B) is active by default. Tap 'Add API Key' above to add Gemini, Groq, OpenRouter, or Custom keys."));
        } else {
            for (int i = 0; i < cachedKeys.size(); i++) {
                AuraAiKeyRouter.KeyEntry k = cachedKeys.get(i);
                String status = (k.enabled ? "" : "[OFF] ") + k.lastStatus;
                items.add(UItem.asButton(ID_KEY_BASE + i, k.displayName() + " (" + k.maskedKey() + ")", status));
            }
            items.add(UItem.asShadow("Tap any key to test live latency, edit model/tier, toggle ON/OFF, or remove."));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id == ID_ROUTING_MODE) {
            ItemOptions o = ItemOptions.makeOptions(this, view);
            int cur = AuraAiKeyRouter.getRoutingMode(ctx);
            for (int i = 0; i < AuraAiKeyRouter.ROUTING_LABELS.length; i++) {
                final int idx = i;
                o.addChecked(cur == idx, AuraAiKeyRouter.ROUTING_LABELS[idx], () -> {
                    AuraAiKeyRouter.setRoutingMode(ctx, idx);
                    listView.adapter.update(true);
                });
            }
            o.setGravity(Gravity.RIGHT).show();
        } else if (item.id == ID_ADD_KEY) {
            showProviderPicker(ctx);
        } else if (item.id == ID_TEST_ALL) {
            if (cachedKeys.isEmpty()) {
                Toast.makeText(ctx, "Add at least one API key first", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(ctx, "Testing " + cachedKeys.size() + " key(s)...", Toast.LENGTH_SHORT).show();
            AuraAiKeyRouter.testAllKeysAsync(ctx,
                    () -> { if (listView != null && listView.adapter != null) listView.adapter.update(true); },
                    () -> Toast.makeText(ctx, "All key tests completed", Toast.LENGTH_SHORT).show());
        } else if (item.id >= ID_KEY_BASE && item.id < ID_KEY_BASE + cachedKeys.size()) {
            AuraAiKeyRouter.KeyEntry entry = cachedKeys.get(item.id - ID_KEY_BASE);
            showKeyActionsMenu(ctx, view, entry);
        }
    }

    private void showProviderPicker(Context ctx) {
        String[] labels = new String[AuraAiKeyRouter.PRESETS.length];
        for (int i = 0; i < labels.length; i++) {
            AuraAiKeyRouter.ProviderPreset p = AuraAiKeyRouter.PRESETS[i];
            labels[i] = p.name + "  (" + p.freeHint + ")";
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Choose AI Provider");
        b.setItems(labels, (d, which) -> {
            AuraAiKeyRouter.ProviderPreset p = AuraAiKeyRouter.PRESETS[which];
            AuraAiKeyRouter.KeyEntry fresh = new AuraAiKeyRouter.KeyEntry();
            fresh.providerId = p.id;
            fresh.baseUrl = p.baseUrl;
            fresh.model = p.defaultModel;
            fresh.isGemini = p.isGemini;
            fresh.label = p.name + " #" + (countProviderKeys(p.id) + 1);
            showEditKeyDialog(ctx, fresh, true);
        });
        showDialog(b.create());
    }

    private int countProviderKeys(String providerId) {
        int c = 0;
        for (AuraAiKeyRouter.KeyEntry e : cachedKeys) {
            if (providerId.equals(e.providerId)) c++;
        }
        return c;
    }

    private void showKeyActionsMenu(Context ctx, View anchor, AuraAiKeyRouter.KeyEntry entry) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_sync, "Test Key Now", () -> {
            Toast.makeText(ctx, "Testing " + entry.displayName() + "...", Toast.LENGTH_SHORT).show();
            AuraAiKeyRouter.testKeyAsync(ctx, entry, (ok, ms, msg) -> {
                Toast.makeText(ctx, entry.displayName() + ": " + msg, Toast.LENGTH_LONG).show();
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
            });
        });
        o.add(R.drawable.msg_edit, "Edit Key / Model / Tier", () -> showEditKeyDialog(ctx, entry, false));
        o.add(R.drawable.aura_ic_general, entry.enabled ? "Disable Key" : "Enable Key", () -> {
            entry.enabled = !entry.enabled;
            AuraAiKeyRouter.upsertKey(ctx, entry);
            listView.adapter.update(true);
        });
        o.add(R.drawable.msg_delete, "Delete Key", true, () -> {
            AuraAiKeyRouter.deleteKey(ctx, entry.id);
            listView.adapter.update(true);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showEditKeyDialog(Context ctx, AuraAiKeyRouter.KeyEntry entry, boolean isNew) {
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(10), AndroidUtilities.dp(20), AndroidUtilities.dp(4));

        EditText labelEt = addField(ctx, form, "Label (e.g. Gemini #1)", entry.label, false);
        EditText keyEt = addField(ctx, form, "API Key", entry.apiKey, true);
        EditText modelEt = addField(ctx, form, "Model ID", entry.model, false);
        EditText urlEt = addField(ctx, form, "Base URL", entry.baseUrl, false);

        final int[] selectedTier = new int[]{entry.tier};
        TextView tierBtn = new TextView(ctx);
        tierBtn.setText("Tier: " + AuraAiKeyRouter.TIER_LABELS[Math.max(0, Math.min(2, selectedTier[0]))] + " (tap to switch)");
        tierBtn.setTextColor(0xFF1569CF);
        tierBtn.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(6));
        tierBtn.setOnClickListener(v -> {
            selectedTier[0] = (selectedTier[0] + 1) % 3;
            tierBtn.setText("Tier: " + AuraAiKeyRouter.TIER_LABELS[selectedTier[0]] + " (tap to switch)");
        });
        form.addView(tierBtn);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isNew ? "Add API Key" : "Edit API Key");
        b.setView(form);
        b.setPositiveButton("Save & Test", (d, w) -> {
            entry.label = labelEt.getText().toString().trim();
            entry.apiKey = keyEt.getText().toString().trim();
            entry.model = modelEt.getText().toString().trim();
            entry.baseUrl = urlEt.getText().toString().trim();
            entry.tier = selectedTier[0];
            if (TextUtils.isEmpty(entry.apiKey) || TextUtils.isEmpty(entry.model)) {
                Toast.makeText(ctx, "API Key and Model are required", Toast.LENGTH_SHORT).show();
                return;
            }
            AuraAiKeyRouter.upsertKey(ctx, entry);
            listView.adapter.update(true);
            AuraAiKeyRouter.testKeyAsync(ctx, entry, (ok, ms, msg) -> {
                Toast.makeText(ctx, entry.displayName() + ": " + msg, Toast.LENGTH_LONG).show();
                if (listView != null && listView.adapter != null) listView.adapter.update(true);
            });
        });
        b.setNegativeButton("Cancel", null);
        showDialog(b.create());
    }

    private EditText addField(Context ctx, LinearLayout parent, String hint, String val, boolean password) {
        EditText et = AuraUiHelper.createStyledInput(ctx, hint, val != null ? val : "", false);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (parent.getChildCount() > 0) lp.topMargin = AndroidUtilities.dp(10);
        parent.addView(et, lp);
        return et;
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
