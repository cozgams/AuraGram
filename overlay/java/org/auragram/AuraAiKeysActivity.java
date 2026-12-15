package org.auragram;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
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
import java.util.Locale;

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
        items.add(UItem.asButton(ID_ADD_KEY, R.drawable.msg_add, "Add API Key", AuraAiKeyRouter.PRESETS.length + " presets · live"));
        items.add(UItem.asButton(ID_TEST_ALL, R.drawable.aura_ic_sync, "Test All Keys", cachedKeys.size() + " total"));
        items.add(UItem.asShadow("Add multiple keys for the same provider (e.g. 5 Gemini keys + 3 Groq keys). Models are fetched live from each provider's API when you paste a key. Rate-limited keys (429) cool down and failover automatically."));

        items.add(UItem.asHeader("Configured Keys (" + cachedKeys.size() + ")"));
        if (cachedKeys.isEmpty()) {
            items.add(UItem.asShadow("Built-in 3-model Cloudflare Free AI Team (Llama 3.3 + Qwen Coder + DeepSeek-R1) is active by default. Tap 'Add API Key' above to add Gemini, Groq, GitHub Models, SambaNova, OpenRouter, or Custom keys."));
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
            fresh.baseUrl = "cloudflare".equals(p.id)
                    ? (AuraRemoteControl.getCloudflareUrl(ctx) + "/v1/chat/completions")
                    : p.baseUrl;
            fresh.model = ""; // Automatically fetched live from provider API (no stale hardcoded model!)
            fresh.isGemini = p.isGemini;
            if ("cloudflare".equals(p.id)) {
                fresh.apiKey = AuraRemoteControl.getOrCreateToken(ctx);
            } else if ("opencode".equals(p.id)) {
                fresh.apiKey = "public";
            }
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
        o.add(R.drawable.aura_ic_ai, "Switch Live Model", () -> {
            Toast.makeText(ctx, "Fetching latest models from " + entry.providerId + "...", Toast.LENGTH_SHORT).show();
            AuraAiKeyRouter.fetchModelsAsync(ctx, entry.providerId, entry.baseUrl, entry.apiKey, entry.isGemini, (ok, models, msg) -> {
                if (!ok || models.isEmpty()) {
                    Toast.makeText(ctx, "Fetch failed: " + msg, Toast.LENGTH_LONG).show();
                    return;
                }
                showSearchableModelPicker(ctx, entry.displayName() + " · Live Models (" + models.size() + ")", models, picked -> {
                    entry.model = picked;
                    AuraAiKeyRouter.upsertKey(ctx, entry);
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    Toast.makeText(ctx, "Updated model to " + picked, Toast.LENGTH_SHORT).show();
                });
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
        EditText keyEt = addField(ctx, form, "Paste API Key (auto-fetches live models)", entry.apiKey, true);
        EditText modelEt = addField(ctx, form, "Model ID (auto-filled from live API)", entry.model, false);

        // Live Model Fetch & Searchable Picker Pill
        final List<String> fetchedModels = new ArrayList<>();
        final String[] lastAutoKey = new String[]{""};
        final Handler debounceHandler = new Handler(Looper.getMainLooper());

        TextView fetchModelBtn = new TextView(ctx);
        fetchModelBtn.setTextSize(13);
        fetchModelBtn.setTypeface(Typeface.DEFAULT_BOLD);
        fetchModelBtn.setTextColor(0xFF1569CF);
        fetchModelBtn.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xFFEAF3FF);
        pillBg.setCornerRadius(AndroidUtilities.dp(10));
        fetchModelBtn.setBackground(pillBg);
        fetchModelBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        fetchModelBtn.setText("Fetch Live Models from Provider");
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = AndroidUtilities.dp(8);
        form.addView(fetchModelBtn, pillLp);

        EditText urlEt = addField(ctx, form, "Base URL", entry.baseUrl, false);

        final Runnable[] triggerFetchRef = new Runnable[1];
        final boolean[] autoFillAllowed = new boolean[]{isNew || TextUtils.isEmpty(entry.model)};

        java.util.function.Consumer<Boolean> runLiveFetch = openPickerAfter -> {
            String curKey = keyEt.getText().toString().trim();
            String curUrl = urlEt.getText().toString().trim();
            if (TextUtils.isEmpty(curKey) && !AuraAiKeyRouter.supportsPublicModelList(entry.providerId)) {
                if (openPickerAfter) {
                    Toast.makeText(ctx, "Paste your API key first to fetch live models", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            fetchModelBtn.setText("Fetching live models from provider...");
            AuraAiKeyRouter.fetchModelsAsync(ctx, entry.providerId, curUrl, curKey, entry.isGemini, (ok, models, msg) -> {
                if (ok && !models.isEmpty()) {
                    fetchedModels.clear();
                    fetchedModels.addAll(models);
                    if (autoFillAllowed[0] || TextUtils.isEmpty(modelEt.getText().toString().trim())) {
                        modelEt.setText(models.get(0));
                        autoFillAllowed[0] = false;
                    }
                    fetchModelBtn.setText("Pick Live Model (" + models.size() + " available) ▾");
                    if (openPickerAfter) {
                        showSearchableModelPicker(ctx, "Live Models (" + models.size() + ")", fetchedModels, picked -> {
                            modelEt.setText(picked);
                            autoFillAllowed[0] = false;
                        });
                    }
                } else {
                    fetchModelBtn.setText("Retry Fetch Live Models (" + msg + ")");
                    if (openPickerAfter) {
                        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                    }
                }
            });
        };

        fetchModelBtn.setOnClickListener(v -> {
            if (!fetchedModels.isEmpty()) {
                showSearchableModelPicker(ctx, "Live Models (" + fetchedModels.size() + ")", fetchedModels, picked -> {
                    modelEt.setText(picked);
                    autoFillAllowed[0] = false;
                });
            } else {
                runLiveFetch.accept(true);
            }
        });
        fetchModelBtn.setOnLongClickListener(v -> {
            fetchedModels.clear();
            runLiveFetch.accept(true);
            return true;
        });

        // Auto-fetch live models automatically as soon as the user pastes an API key!
        keyEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String k = s != null ? s.toString().trim() : "";
                if (k.length() < 12 || k.equals(lastAutoKey[0])) return;
                if (triggerFetchRef[0] != null) debounceHandler.removeCallbacks(triggerFetchRef[0]);
                triggerFetchRef[0] = () -> {
                    lastAutoKey[0] = k;
                    fetchedModels.clear();
                    runLiveFetch.accept(false);
                };
                debounceHandler.postDelayed(triggerFetchRef[0], 650);
            }
        });

        // Instant auto-fetch for public/built-in catalogs (OpenRouter, Cloudflare) or existing keys!
        if (!TextUtils.isEmpty(entry.apiKey) || AuraAiKeyRouter.supportsPublicModelList(entry.providerId)) {
            lastAutoKey[0] = entry.apiKey != null ? entry.apiKey.trim() : "";
            runLiveFetch.accept(false);
        }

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
            if (triggerFetchRef[0] != null) debounceHandler.removeCallbacks(triggerFetchRef[0]);
            entry.label = labelEt.getText().toString().trim();
            entry.apiKey = keyEt.getText().toString().trim();
            entry.model = modelEt.getText().toString().trim();
            entry.baseUrl = urlEt.getText().toString().trim();
            entry.tier = selectedTier[0];
            if (TextUtils.isEmpty(entry.apiKey)) {
                Toast.makeText(ctx, "API Key is required", Toast.LENGTH_SHORT).show();
                return;
            }
            if (TextUtils.isEmpty(entry.model)) {
                Toast.makeText(ctx, "Fetching latest live model from provider...", Toast.LENGTH_SHORT).show();
                AuraAiKeyRouter.fetchModelsAsync(ctx, entry.providerId, entry.baseUrl, entry.apiKey, entry.isGemini, (ok, models, msg) -> {
                    if (ok && !models.isEmpty()) {
                        entry.model = models.get(0);
                        saveAndTestKey(ctx, entry);
                    } else {
                        Toast.makeText(ctx, "Could not auto-detect model: " + msg, Toast.LENGTH_LONG).show();
                    }
                });
                return;
            }
            saveAndTestKey(ctx, entry);
        });
        b.setNegativeButton("Cancel", (d, w) -> {
            if (triggerFetchRef[0] != null) debounceHandler.removeCallbacks(triggerFetchRef[0]);
        });
        showDialog(b.create());
    }

    private void saveAndTestKey(Context ctx, AuraAiKeyRouter.KeyEntry entry) {
        AuraAiKeyRouter.upsertKey(ctx, entry);
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
        AuraAiKeyRouter.testKeyAsync(ctx, entry, (ok, ms, msg) -> {
            Toast.makeText(ctx, entry.displayName() + " (" + entry.model + "): " + msg, Toast.LENGTH_LONG).show();
            if (listView != null && listView.adapter != null) listView.adapter.update(true);
        });
    }

    private void showSearchableModelPicker(Context ctx, String title, List<String> allModels, java.util.function.Consumer<String> onPick) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(8), AndroidUtilities.dp(18), AndroidUtilities.dp(8));

        EditText searchEt = AuraUiHelper.createStyledInput(ctx, "Filter models (e.g. free, flash, r1, coder, gpt)...", "", false);
        wrap.addView(searchEt, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        List<String> filtered = new ArrayList<>(allModels);
        ArrayAdapter<String> listAdapter = new ArrayAdapter<>(ctx, android.R.layout.simple_list_item_1, filtered);
        ListView lv = new ListView(ctx);
        lv.setAdapter(listAdapter);
        lv.setDividerHeight(1);
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(320));
        lvLp.topMargin = AndroidUtilities.dp(8);
        wrap.addView(lv, lvLp);

        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s != null ? s.toString().toLowerCase(Locale.US).trim() : "";
                filtered.clear();
                for (String m : allModels) {
                    if (q.isEmpty() || m.toLowerCase(Locale.US).contains(q)) {
                        filtered.add(m);
                    }
                }
                listAdapter.notifyDataSetChanged();
            }
        });

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(title);
        b.setView(wrap);
        b.setNegativeButton("Close", null);
        AlertDialog dlg = b.create();
        lv.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < filtered.size()) {
                onPick.accept(filtered.get(pos));
                dlg.dismiss();
            }
        });
        showDialog(dlg);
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
