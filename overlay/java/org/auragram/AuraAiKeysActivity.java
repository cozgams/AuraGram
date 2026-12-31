package org.auragram;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Multi-Provider & Multi-Key API Router Manager with Live Key Tester & Base URL Support.
 * Supports unlimited API keys across 24+ free/live providers and custom OpenAI Base URLs.
 */
public class AuraAiKeysActivity extends AuraBaseFragment {

    private static final int ID_ROUTING_MODE = 1;
    private static final int ID_ADD_KEY = 2;
    private static final int ID_TEST_ALL = 3;
    private static final int ID_AI_GATEWAY = 4;
    private static final int ID_RESET_COOLDOWNS = 5;
    private static final int ID_KEY_BASE = 100;

    private List<AuraAiKeyRouter.KeyEntry> cachedKeys = new ArrayList<>();
    private boolean testingAll = false;
    private android.app.Dialog modelPickerDlg = null;

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        if (modelPickerDlg != null) {
            try {
                if (modelPickerDlg.isShowing()) modelPickerDlg.dismiss();
            } catch (Throwable ignore) {
            }
            modelPickerDlg = null;
        }
    }

    @Override
    protected CharSequence getTitle() {
        return "API Keys & Router";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        cachedKeys = AuraAiKeyRouter.loadKeys(ctx);
        int enabledCount = AuraAiKeyRouter.getEnabledCount(ctx);
        int mode = Math.max(0, Math.min(2, AuraAiKeyRouter.getRoutingMode(ctx)));

        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.aura_ic_key,
                0xFF42A5F5,
                0xFF1569CF,
                "AI Key Router",
                enabledCount > 0 ? (enabledCount + " Active") : "Built-in Free",
                AuraUiHelper.softBlueBg(),
                AuraUiHelper.softBlueText(),
                AuraAiKeyRouter.ROUTING_LABELS[mode] + " · " + AuraAiKeyRouter.PRESETS.length + " providers"
        )));

        items.add(UItem.asHeader("Router Strategy"));
        items.add(AuraUiHelper.colorRow(ID_ROUTING_MODE, IconBackgroundColors.BLUE, R.drawable.aura_ic_sync, "Routing mode", AuraAiKeyRouter.ROUTING_LABELS[mode]));
        items.add(AuraUiHelper.colorRow(ID_ADD_KEY, IconBackgroundColors.GREEN, R.drawable.msg_add, "Add API Key", AuraAiKeyRouter.PRESETS.length + " providers").accent());
        items.add(AuraUiHelper.colorRow(ID_TEST_ALL, IconBackgroundColors.PURPLE, R.drawable.aura_ic_sparkle, "Test All Keys", cachedKeys.size() + " total"));
        long nowMs = System.currentTimeMillis();
        int coolingCount = 0;
        for (AuraAiKeyRouter.KeyEntry ke : cachedKeys) {
            if (ke.cooldownUntilMs > nowMs) coolingCount++;
        }
        if (coolingCount > 0) {
            items.add(AuraUiHelper.colorRow(ID_RESET_COOLDOWNS, IconBackgroundColors.ORANGE, R.drawable.msg_retry, "Reset Cooldowns", coolingCount + " cooling"));
        }
        items.add(AuraUiHelper.colorRow(ID_AI_GATEWAY, IconBackgroundColors.CYAN, R.drawable.aura_ic_globe, "AI Gateway", shortHost(AuraAiKeyRouter.getAiGatewayUrl(ctx))));
        items.add(UItem.asShadow("Add API keys from " + AuraAiKeyRouter.PRESETS.length + " providers or any custom Base URL (OpenAI proxy, Ollama, vLLM). Live models auto-fetch when you paste a key or URL."));

        if (cachedKeys.isEmpty()) {
            items.add(UItem.asShadow("Built-in 3-model Cloudflare Free AI Team is active by default. Tap 'Add API Key' above to add OpenCode Free, Pollinations Free, Gemini, Groq, Chutes, Z.AI, OpenRouter, or a Custom Base URL."));
        } else {
            items.add(UItem.asHeader("Configured Keys (" + cachedKeys.size() + ")"));
            for (int i = 0; i < cachedKeys.size(); i++) {
                AuraAiKeyRouter.KeyEntry k = cachedKeys.get(i);
                boolean free = "opencode".equals(k.providerId) || "cloudflare".equals(k.providerId) || "pollinations".equals(k.providerId);
                int icon = free ? R.drawable.aura_ic_sparkle : R.drawable.aura_ic_key;
                String title;
                if ("opencode".equals(k.providerId)) {
                    title = k.displayName();
                } else if (TextUtils.isEmpty(k.apiKey) && AuraAiKeyRouter.isKeylessAllowed(k.providerId, k.baseUrl)) {
                    title = k.displayName() + ("pollinations".equals(k.providerId) ? " · Free" : " · Local");
                } else {
                    title = k.displayName() + " (" + k.maskedKey() + ")";
                }
                String rawStat = k.lastStatus != null ? k.lastStatus : "";
                String status = (k.enabled ? "" : "OFF ") + rawStat;
                if (status.length() > 12) status = status.substring(0, 11) + "\u2026";
                items.add(AuraUiHelper.colorRow(ID_KEY_BASE + i,
                        !k.enabled ? IconBackgroundColors.GRAY : (free ? IconBackgroundColors.BLUE_LIGHT : IconBackgroundColors.ORANGE),
                        icon, title, status));
            }
            items.add(UItem.asShadow("Tap any key to test live latency, switch model, edit Base URL / tier, toggle ON/OFF, or remove."));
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
                    safeUpdateList(true);
                });
            }
            o.setGravity(Gravity.RIGHT).show();
        } else if (item.id == ID_ADD_KEY) {
            showProviderPicker(ctx);
        } else if (item.id == ID_TEST_ALL) {
            if (testingAll) return;
            if (cachedKeys.isEmpty()) {
                AuraUiHelper.showInfoBulletin(this, "Add at least one API key first");
                return;
            }
            testingAll = true;
            AuraUiHelper.showInfoBulletin(this, "Testing " + cachedKeys.size() + " key(s)...");
            AuraAiKeyRouter.testAllKeysAsync(ctx,
                    () -> {
                        Activity act = getParentActivity();
                        if (act != null && !act.isFinishing() && (Build.VERSION.SDK_INT < 17 || !act.isDestroyed())
                                && listView != null && listView.adapter != null) {
                            safeUpdateList(true);
                        }
                    },
                    () -> {
                        testingAll = false;
                        Activity act = getParentActivity();
                        if (act != null && !act.isFinishing() && (Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                            AuraUiHelper.showSuccessBulletin(this, "All key tests completed");
                        }
                    });
        } else if (item.id == ID_RESET_COOLDOWNS) {
            AuraAiKeyRouter.resetAllCooldowns(ctx);
            AuraUiHelper.showSuccessBulletin(this, "Reset all key cooldowns");
            safeUpdateList(true);
        } else if (item.id == ID_AI_GATEWAY) {
            showAiGatewayDialog(ctx);
        } else if (item.id >= ID_KEY_BASE && item.id < ID_KEY_BASE + cachedKeys.size()) {
            AuraAiKeyRouter.KeyEntry entry = cachedKeys.get(item.id - ID_KEY_BASE);
            showKeyActionsMenu(ctx, view, entry);
        }
    }

    private void showProviderPicker(Context ctx) {
        final List<AuraAiKeyRouter.ProviderPreset> ordered = new ArrayList<>();
        AuraAiKeyRouter.ProviderPreset customPreset = null;
        for (AuraAiKeyRouter.ProviderPreset p : AuraAiKeyRouter.PRESETS) {
            if ("custom".equals(p.id)) {
                customPreset = p;
            } else {
                ordered.add(p);
            }
        }
        // Pin Custom Base URL + API Key prominently at top row 0
        if (customPreset != null) {
            ordered.add(0, customPreset);
        }

        AuraUiHelper.SheetRootLayout wrap = AuraUiHelper.createBottomSheetRoot(
                ctx, "Choose AI Provider", ordered.size() + " live & free providers");

        EditText searchEt = AuraUiHelper.createStyledInput(ctx, "Search " + ordered.size() + " providers (Groq, Gemini, Custom...)...", "", false);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = AndroidUtilities.dp(4);
        wrap.addView(searchEt, sLp);

        final List<AuraAiKeyRouter.ProviderPreset> filtered = new ArrayList<>(ordered);
        ArrayAdapter<AuraAiKeyRouter.ProviderPreset> listAdapter = new ArrayAdapter<AuraAiKeyRouter.ProviderPreset>(ctx, 0, filtered) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                TextView nameTv;
                TextView hintTv;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                    row = (LinearLayout) convertView;
                    TextView[] refs = (TextView[]) convertView.getTag();
                    nameTv = refs[0];
                    hintTv = refs[1];
                } else {
                    row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));
                    row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));
                    nameTv = new TextView(ctx);
                    nameTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
                    nameTv.setTypeface(AndroidUtilities.bold());
                    nameTv.setTextColor(AuraUiHelper.textPrimary());
                    nameTv.setSingleLine(true);
                    nameTv.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(nameTv);

                    hintTv = new TextView(ctx);
                    hintTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                    hintTv.setTextColor(AuraUiHelper.textSecondary());
                    hintTv.setSingleLine(true);
                    hintTv.setEllipsize(TextUtils.TruncateAt.END);
                    hintTv.setPadding(0, AndroidUtilities.dp(2), 0, 0);
                    row.addView(hintTv);
                    row.setTag(new TextView[]{nameTv, hintTv});
                }
                AuraAiKeyRouter.ProviderPreset item = getItem(position);
                if (item != null) {
                    nameTv.setText(item.name);
                    hintTv.setText(item.freeHint);
                }
                return row;
            }
        };

        ListView lv = new ListView(ctx);
        lv.setAdapter(listAdapter);
        lv.setDivider(new android.graphics.drawable.ColorDrawable(AuraUiHelper.dividerCol()));
        lv.setDividerHeight(1);
        int maxH = Math.min(AndroidUtilities.dp(340), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.48f));
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxH);
        lvLp.topMargin = AndroidUtilities.dp(8);
        wrap.addView(lv, lvLp);
        wrap.setFlexChild(lv, maxH);

        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s != null ? s.toString().toLowerCase(Locale.US).trim() : "";
                filtered.clear();
                for (AuraAiKeyRouter.ProviderPreset p : ordered) {
                    if (q.isEmpty()
                            || p.name.toLowerCase(Locale.US).contains(q)
                            || p.id.toLowerCase(Locale.US).contains(q)
                            || p.freeHint.toLowerCase(Locale.US).contains(q)) {
                        filtered.add(p);
                    }
                }
                listAdapter.notifyDataSetChanged();
            }
        });

        BottomSheet dlg = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(wrap)
                .create();
        AuraUiHelper.configureScrollableSheet(dlg, lv, true);
        lv.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos < 0 || pos >= filtered.size()) return;
            AuraAiKeyRouter.ProviderPreset p = filtered.get(pos);
            dlg.dismiss();
            AuraAiKeyRouter.KeyEntry fresh = new AuraAiKeyRouter.KeyEntry();
            fresh.providerId = p.id;
            if ("cloudflare".equals(p.id)) {
                fresh.baseUrl = AuraAiKeyRouter.getAiGatewayUrl(ctx) + "/v1/chat/completions";
                fresh.apiKey = AuraAiKeyRouter.getOrCreateAiGatewayToken(ctx);
            } else if ("custom".equals(p.id)) {
                fresh.baseUrl = "";
            } else {
                fresh.baseUrl = p.baseUrl;
                if ("opencode".equals(p.id)) {
                    fresh.apiKey = "public";
                }
            }
            fresh.model = ""; // Fetched live from provider API
            fresh.isGemini = p.isGemini;
            fresh.label = p.name + " #" + (countProviderKeys(p.id) + 1);
            showEditKeyDialog(ctx, fresh, true);
        });
        showDialog(dlg);
    }

    private static String shortHost(String url) {
        if (TextUtils.isEmpty(url)) return "auragram-ai";
        String clean = url.trim().replaceFirst("^https?://", "");
        int slash = clean.indexOf('/');
        if (slash > 0) clean = clean.substring(0, slash);
        int dot = clean.indexOf('.');
        if (clean.endsWith(".workers.dev") && dot > 0) {
            clean = clean.substring(0, dot);
        }
        return clean.length() > 16 ? clean.substring(0, 15) + "\u2026" : clean;
    }

    private void showAiGatewayDialog(Context ctx) {
        EditText urlEt = AuraUiHelper.createStyledInput(ctx, AuraAiKeyRouter.DEFAULT_AI_GATEWAY_URL, AuraAiKeyRouter.getAiGatewayUrl(ctx), false);
        urlEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText tokEt = AuraUiHelper.createStyledInput(ctx, "Token override (optional)", "", false);
        tokEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Dedicated AI Gateway");
        b.setMessage("Runs AI chat & Flux image generation independently of Telegram Remote MCP so 20\u201330+ devices stay isolated.");
        b.setView(AuraUiHelper.wrapDialogField(ctx, urlEt, tokEt));
        b.setNeutralButton("Reset Default", (d, w) -> {
            AuraAiKeyRouter.setAiGatewayUrl(ctx, "");
            AuraAiKeyRouter.setAiGatewayToken(ctx, "");
            AuraUiHelper.showInfoBulletin(this, "Reset AI Gateway & created new device token");
            safeUpdateList(true);
        });
        b.setPositiveButton("Save", null);
        b.setNegativeButton("Cancel", null);
        AlertDialog gwDlg = b.create();
        showDialog(gwDlg);
        View gwPos = gwDlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (gwPos != null) {
            gwPos.setOnClickListener(v -> {
                String rawUrl = urlEt.getText() != null ? urlEt.getText().toString().trim() : "";
                String customTok = tokEt.getText() != null ? tokEt.getText().toString().trim() : "";
                if (!customTok.isEmpty() && customTok.length() < 12) {
                    AuraUiHelper.showErrorBulletin(this, "Custom token needs 12+ characters (or leave blank)");
                    return;
                }
                if (!AuraAiKeyRouter.setAiGatewayUrlChecked(ctx, rawUrl)) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid public http(s) AI Gateway URL (local/private URLs blocked)");
                    return;
                }
                if (!customTok.isEmpty()) {
                    AuraAiKeyRouter.setAiGatewayToken(ctx, customTok);
                }
                gwDlg.dismiss();
                safeUpdateList(true);
                AuraUiHelper.showSuccessBulletin(this, "Saved AI Gateway");
            });
        }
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
            AuraUiHelper.showInfoBulletin(this, "Testing " + entry.displayName() + "...");
            AuraAiKeyRouter.testKeyAsync(ctx, entry, (ok, ms, msg) -> {
                Activity act = getParentActivity();
                if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (ok) AuraUiHelper.showSuccessBulletin(this, entry.displayName() + ": " + msg);
                else AuraUiHelper.showErrorBulletin(this, entry.displayName() + ": " + msg);
                safeUpdateList(true);
            });
        });
        o.add(R.drawable.aura_ic_ai, "Switch Live Model", () -> {
            final Context app = ctx.getApplicationContext();
            AuraUiHelper.showInfoBulletin(this, "Fetching latest models from " + entry.providerId + "...");
            AuraAiKeyRouter.fetchModelsAsync(app, entry.providerId, entry.baseUrl, entry.apiKey, entry.isGemini, (ok, models, msg) -> {
                Activity act = getParentActivity();
                if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
                if (!ok || models.isEmpty()) {
                    AuraUiHelper.showErrorBulletin(this, "Fetch failed: " + msg);
                    return;
                }
                showSearchableModelPicker(act, entry.displayName() + " \u00B7 Live Models (" + models.size() + ")", models, picked -> {
                    AuraAiKeyRouter.updateKeyModel(app, entry.id, picked, true);
                    entry.model = picked;
                    Activity cur = getParentActivity();
                    if (cur == null || cur.isFinishing() || (Build.VERSION.SDK_INT >= 17 && cur.isDestroyed())) return;
                    safeUpdateList(true);
                    AuraUiHelper.showSuccessBulletin(this, "Updated model to " + picked);
                });
            });
        });
        o.add(R.drawable.msg_edit, "Edit Key / Base URL / Tier", () -> showEditKeyDialog(ctx, entry, false));
        if (cachedKeys.size() > 1) {
            o.add(R.drawable.aura_ic_cloud_upload, "Move Priority Up", () -> {
                if (AuraAiKeyRouter.moveKey(ctx, entry.id, -1)) {
                    safeUpdateList(true);
                }
            });
            o.add(R.drawable.aura_ic_cloud_download, "Move Priority Down", () -> {
                if (AuraAiKeyRouter.moveKey(ctx, entry.id, 1)) {
                    safeUpdateList(true);
                }
            });
        }
        o.add(R.drawable.aura_ic_general, entry.enabled ? "Disable Key" : "Enable Key", () -> {
            entry.enabled = !entry.enabled;
            if (entry.enabled) entry.cooldownUntilMs = 0L;
            AuraAiKeyRouter.upsertKey(ctx, entry);
            safeUpdateList(true);
        });
        o.add(R.drawable.msg_delete, "Delete Key", true, () -> {
            AuraAiKeyRouter.deleteKey(ctx, entry.id);
            safeUpdateList(true);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showEditKeyDialog(Context ctx, AuraAiKeyRouter.KeyEntry entry, boolean isNew) {
        final boolean isCustom = "custom".equals(entry.providerId);
        final boolean isOpenCode = "opencode".equals(entry.providerId);
        final boolean isPollinations = "pollinations".equals(entry.providerId);
        final boolean isCloudflare = "cloudflare".equals(entry.providerId);

        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), AndroidUtilities.dp(8));

        final EditText urlEt;
        final EditText keyEt;
        final EditText modelEt;
        final EditText labelEt;

        if (isCustom) {
            urlEt = addLabeledField(ctx, form, "Base URL", "https://your-proxy.com/v1", entry.baseUrl, false);
            keyEt = addLabeledField(ctx, form, "API Key (optional for localhost / Ollama)", "sk-... (or leave empty for local)", entry.apiKey, true);
        } else {
            String keyHint = isOpenCode
                    ? "No API key needed (OpenCode Free)"
                    : (isPollinations ? "Optional key (or leave empty for free 0-key)"
                    : (isCloudflare ? "Auto per-device token (or override)" : "Paste API key (auto-fetches live models)"));
            String initKey = (isOpenCode && "public".equals(entry.apiKey)) ? "" : entry.apiKey;
            keyEt = addLabeledField(ctx, form, "API Key", keyHint, initKey, true);
            urlEt = AuraUiHelper.createStyledInput(ctx, "https://api.example.com/v1", entry.baseUrl != null ? entry.baseUrl : "", false);
        }

        // Live Model Fetch & Searchable Picker Pill
        final List<String> fetchedModels = new ArrayList<>();
        final String[] lastAutoSig = new String[]{""};
        final Handler debounceHandler = new Handler(Looper.getMainLooper());

        TextView fetchModelBtn = new TextView(ctx);
        fetchModelBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        fetchModelBtn.setTypeface(AndroidUtilities.bold());
        fetchModelBtn.setTextColor(AuraUiHelper.softBlueText());
        fetchModelBtn.setGravity(Gravity.CENTER_VERTICAL);
        fetchModelBtn.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 10));
        fetchModelBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(9), AndroidUtilities.dp(12), AndroidUtilities.dp(9));
        fetchModelBtn.setText("Fetch Live Models from Provider");
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = AndroidUtilities.dp(10);
        form.addView(fetchModelBtn, pillLp);

        modelEt = addLabeledField(ctx, form, "Model ID (auto-filled from live API)", "Auto-detected or pick above", entry.model, false);

        final int[] selectedTier = new int[]{entry.tier};
        TextView tierBtn = new TextView(ctx);
        tierBtn.setText("Tier: " + AuraAiKeyRouter.TIER_LABELS[Math.max(0, Math.min(2, selectedTier[0]))] + " (tap to switch)");
        tierBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tierBtn.setTextColor(AuraUiHelper.accentBlue());
        tierBtn.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(4));
        tierBtn.setOnClickListener(v -> {
            selectedTier[0] = (selectedTier[0] + 1) % 3;
            tierBtn.setText("Tier: " + AuraAiKeyRouter.TIER_LABELS[selectedTier[0]] + " (tap to switch)");
        });

        if (isCustom) {
            labelEt = addLabeledField(ctx, form, "Display Label", "e.g. Custom Proxy #1", entry.label, false);
            form.addView(tierBtn);
        } else {
            AuraAiKeyRouter.ProviderPreset preset = AuraAiKeyRouter.findPreset(entry.providerId);
            boolean customUrlEdited = !isNew && !TextUtils.isEmpty(entry.baseUrl) && !entry.baseUrl.equals(preset.baseUrl);
            LinearLayout advGroup = new LinearLayout(ctx);
            advGroup.setOrientation(LinearLayout.VERTICAL);
            advGroup.setVisibility(customUrlEdited ? View.VISIBLE : View.GONE);

            TextView advToggle = new TextView(ctx);
            advToggle.setText(customUrlEdited ? "Hide Base URL & Advanced \u25B4" : "Base URL & Advanced \u25BE");
            advToggle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            advToggle.setTypeface(AndroidUtilities.bold());
            advToggle.setTextColor(AuraUiHelper.textSecondary());
            advToggle.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(4));
            advToggle.setOnClickListener(v -> {
                boolean show = advGroup.getVisibility() != View.VISIBLE;
                advGroup.setVisibility(show ? View.VISIBLE : View.GONE);
                advToggle.setText(show ? "Hide Base URL & Advanced \u25B4" : "Base URL & Advanced \u25BE");
            });
            form.addView(advToggle);

            addLabelOnly(ctx, advGroup, "Base URL");
            advGroup.addView(urlEt, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            labelEt = addLabeledField(ctx, advGroup, "Display Label", "e.g. Groq #1", entry.label, false);
            advGroup.addView(tierBtn);
            form.addView(advGroup, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        final Runnable[] triggerFetchRef = new Runnable[1];
        final boolean[] autoFillAllowed = new boolean[]{isNew || TextUtils.isEmpty(entry.model)};
        final boolean[] programmaticModelSet = new boolean[]{false};
        final AlertDialog[] dlgRef = new AlertDialog[1];
        modelEt.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (!programmaticModelSet[0]) {
                    autoFillAllowed[0] = false;
                }
            }
        });

        Utilities.Callback<Boolean> runLiveFetch = openPickerAfter -> {
            String rawKey = keyEt.getText().toString().trim();
            String curKey = (isOpenCode && TextUtils.isEmpty(rawKey)) ? "public"
                    : (isCloudflare && TextUtils.isEmpty(rawKey) ? AuraAiKeyRouter.getOrCreateAiGatewayToken(ctx) : rawKey);
            String curUrl = urlEt.getText().toString().trim();
            if (isCloudflare && TextUtils.isEmpty(curUrl)) {
                curUrl = AuraAiKeyRouter.getAiGatewayUrl(ctx) + "/v1/chat/completions";
            }
            if (TextUtils.isEmpty(curUrl) && !entry.isGemini && !isOpenCode) {
                if (openPickerAfter) {
                    AuraUiHelper.showErrorBulletin(this, "Enter a valid Base URL first");
                }
                return;
            }
            if (TextUtils.isEmpty(curKey)
                    && !AuraAiKeyRouter.supportsPublicModelList(entry.providerId)
                    && !AuraAiKeyRouter.isKeylessAllowed(entry.providerId, curUrl)) {
                if (openPickerAfter) {
                    AuraUiHelper.showErrorBulletin(this, "Paste your API key first to fetch live models");
                }
                return;
            }
            fetchModelBtn.setText("Fetching live models from provider...");
            AuraAiKeyRouter.fetchModelsAsync(ctx, entry.providerId, curUrl, curKey, entry.isGemini, (ok, models, msg) -> {
                Activity act = getParentActivity();
                AlertDialog activeDlg = dlgRef[0];
                if (act == null || act.isFinishing()
                        || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())
                        || activeDlg == null || !activeDlg.isShowing()) {
                    return;
                }
                if (ok && !models.isEmpty()) {
                    fetchedModels.clear();
                    fetchedModels.addAll(models);
                    if (autoFillAllowed[0] || TextUtils.isEmpty(modelEt.getText().toString().trim())) {
                        programmaticModelSet[0] = true;
                        modelEt.setText(models.get(0));
                        programmaticModelSet[0] = false;
                        autoFillAllowed[0] = false;
                    }
                    fetchModelBtn.setText("Pick Live Model (" + models.size() + " available) \u25BE");
                    if (openPickerAfter) {
                        showSearchableModelPicker(act, "Live Models (" + models.size() + ")", fetchedModels, picked -> {
                            programmaticModelSet[0] = true;
                            modelEt.setText(picked);
                            programmaticModelSet[0] = false;
                            autoFillAllowed[0] = false;
                        });
                    }
                } else {
                    fetchModelBtn.setText("Retry Fetch Live Models (" + msg + ")");
                    if (openPickerAfter) {
                        AuraUiHelper.showErrorBulletin(this, msg);
                    }
                }
            });
        };

        fetchModelBtn.setOnClickListener(v -> {
            if (!fetchedModels.isEmpty()) {
                showSearchableModelPicker(ctx, "Live Models (" + fetchedModels.size() + ")", fetchedModels, picked -> {
                    programmaticModelSet[0] = true;
                    modelEt.setText(picked);
                    programmaticModelSet[0] = false;
                    autoFillAllowed[0] = false;
                });
            } else {
                runLiveFetch.run(true);
            }
        });
        fetchModelBtn.setOnLongClickListener(v -> {
            fetchedModels.clear();
            runLiveFetch.run(true);
            return true;
        });

        Runnable scheduleAutoFetch = () -> {
            String k = keyEt.getText() != null ? keyEt.getText().toString().trim() : "";
            String u = urlEt.getText() != null ? urlEt.getText().toString().trim() : "";
            String sig = u + "|" + k;
            if (!sig.equals(lastAutoSig[0])) {
                fetchedModels.clear();
            } else {
                return;
            }
            String hostPart = u.replaceFirst("^https?://", "");
            boolean hasGoodUrl = (u.startsWith("http://") || u.startsWith("https://"))
                    && hostPart.length() >= 3
                    && (hostPart.contains(".") || hostPart.contains("localhost") || hostPart.contains(":"));
            boolean ready = (k.length() >= 12)
                    || (hasGoodUrl && (isPollinations || (isCustom && (AuraAiKeyRouter.isKeylessAllowed(entry.providerId, u) || k.length() >= 1))));
            if (!ready) return;
            if (triggerFetchRef[0] != null) debounceHandler.removeCallbacks(triggerFetchRef[0]);
            triggerFetchRef[0] = () -> {
                lastAutoSig[0] = sig;
                fetchedModels.clear();
                runLiveFetch.run(false);
            };
            debounceHandler.postDelayed(triggerFetchRef[0], 650);
        };

        TextWatcher autoFetchWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { scheduleAutoFetch.run(); }
        };
        keyEt.addTextChangedListener(autoFetchWatcher);
        urlEt.addTextChangedListener(autoFetchWatcher);

        boolean initialAutoFetch = !TextUtils.isEmpty(entry.apiKey) || AuraAiKeyRouter.supportsPublicModelList(entry.providerId);

        ScrollView scrollWrap = new ScrollView(ctx);
        scrollWrap.setVerticalScrollBarEnabled(false);
        scrollWrap.addView(form, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(isNew ? "Add API Key" : "Edit API Key");
        b.setView(scrollWrap);
        b.setPositiveButton("Save & Test", null);
        b.setNegativeButton("Cancel", (d, w) -> {
            if (triggerFetchRef[0] != null) debounceHandler.removeCallbacks(triggerFetchRef[0]);
        });
        AlertDialog dlg = b.create();
        dlgRef[0] = dlg;
        showDialog(dlg, false, d -> {
            if (triggerFetchRef[0] != null) debounceHandler.removeCallbacks(triggerFetchRef[0]);
            if (modelPickerDlg != null) {
                try {
                    if (modelPickerDlg.isShowing()) modelPickerDlg.dismiss();
                } catch (Throwable ignore) {
                }
                modelPickerDlg = null;
            }
        });
        View posBtn = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(v -> {
                if (triggerFetchRef[0] != null) debounceHandler.removeCallbacks(triggerFetchRef[0]);
                String nextLabel = labelEt.getText().toString().trim();
                String rawKey = keyEt.getText().toString().trim();
                String nextApiKey = (isOpenCode && TextUtils.isEmpty(rawKey)) ? "public"
                        : (isCloudflare && TextUtils.isEmpty(rawKey) ? AuraAiKeyRouter.getOrCreateAiGatewayToken(ctx) : rawKey);
                String nextModel = modelEt.getText().toString().trim();
                String rawBaseUrl = urlEt.getText().toString().trim();
                final String nextBaseUrl = (isCloudflare && TextUtils.isEmpty(rawBaseUrl))
                        ? (AuraAiKeyRouter.getAiGatewayUrl(ctx) + "/v1/chat/completions")
                        : rawBaseUrl;
                int nextTier = selectedTier[0];
                if (TextUtils.isEmpty(nextBaseUrl) && !entry.isGemini && !isOpenCode) {
                    AuraUiHelper.showErrorBulletin(this, "Base URL is required");
                    return;
                }
                if (!TextUtils.isEmpty(nextBaseUrl) && !nextBaseUrl.startsWith("http://") && !nextBaseUrl.startsWith("https://")) {
                    AuraUiHelper.showErrorBulletin(this, "Base URL must start with http:// or https://");
                    return;
                }
                if (!TextUtils.isEmpty(nextBaseUrl) && AuraMcpClient.isBlockedSelfMcpUrl(nextBaseUrl)) {
                    AuraUiHelper.showErrorBulletin(this, "Cannot point AI Base URL to AuraGram's own local MCP port (8765)");
                    return;
                }
                if (TextUtils.isEmpty(nextApiKey) && !AuraAiKeyRouter.isKeylessAllowed(entry.providerId, nextBaseUrl)) {
                    AuraUiHelper.showErrorBulletin(this, "API Key is required (unless using localhost / OpenCode / Pollinations)");
                    return;
                }
                if (TextUtils.isEmpty(nextModel) && !isOpenCode) {
                    posBtn.setEnabled(false);
                    AuraUiHelper.showInfoBulletin(this, "Fetching latest live model from provider...");
                    AuraAiKeyRouter.fetchModelsAsync(ctx, entry.providerId, nextBaseUrl, nextApiKey, entry.isGemini, (ok, models, msg) -> {
                        posBtn.setEnabled(true);
                        Activity act = getParentActivity();
                        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed()) || !dlg.isShowing()) {
                            return;
                        }
                        if (ok && !models.isEmpty()) {
                            entry.label = nextLabel;
                            entry.apiKey = nextApiKey;
                            entry.baseUrl = nextBaseUrl;
                            entry.tier = nextTier;
                            entry.model = models.get(0);
                            if (dlg.isShowing()) dlg.dismiss();
                            saveAndTestKey(act, entry);
                        } else {
                            AuraUiHelper.showErrorBulletin(this, "Could not auto-detect model: " + msg);
                        }
                    });
                    return;
                }
                entry.label = nextLabel;
                entry.apiKey = nextApiKey;
                entry.model = (TextUtils.isEmpty(nextModel) && isOpenCode) ? "" : nextModel;
                entry.baseUrl = nextBaseUrl;
                entry.tier = nextTier;
                dlg.dismiss();
                saveAndTestKey(ctx, entry);
            });
        }
        if (initialAutoFetch) {
            lastAutoSig[0] = (entry.baseUrl != null ? entry.baseUrl.trim() : "") + "|" + (entry.apiKey != null ? entry.apiKey.trim() : "");
            runLiveFetch.run(false);
        }
    }

    private void saveAndTestKey(Context ctx, AuraAiKeyRouter.KeyEntry entry) {
        entry.cooldownUntilMs = 0L;
        AuraAiKeyRouter.upsertKey(ctx, entry);
        safeUpdateList(true);
        AuraAiKeyRouter.testKeyAsync(ctx, entry, (ok, ms, msg) -> {
            Activity act = getParentActivity();
            if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
            if (ok) AuraUiHelper.showSuccessBulletin(this, entry.displayName() + " (" + entry.model + "): " + msg);
            else AuraUiHelper.showErrorBulletin(this, entry.displayName() + " (" + entry.model + "): " + msg);
            safeUpdateList(true);
        });
    }

    private void showSearchableModelPicker(Context ctx, String title, List<String> allModels, Utilities.Callback<String> onPick) {
        Activity act = getParentActivity();
        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
        AuraUiHelper.SheetRootLayout wrap = AuraUiHelper.createBottomSheetRoot(ctx, title, null);

        EditText searchEt = AuraUiHelper.createStyledInput(ctx, "Filter models (free, flash, gpt...)", "", false);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = AndroidUtilities.dp(6);
        wrap.addView(searchEt, sLp);

        List<String> filtered = new ArrayList<>(allModels);
        ArrayAdapter<String> listAdapter = new ArrayAdapter<String>(ctx, 0, filtered) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                TextView idTv;
                TextView tagTv;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                    row = (LinearLayout) convertView;
                    TextView[] refs = (TextView[]) convertView.getTag();
                    idTv = refs[0];
                    tagTv = refs[1];
                } else {
                    row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(11), AndroidUtilities.dp(8), AndroidUtilities.dp(11));
                    row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));

                    idTv = new TextView(ctx);
                    idTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
                    idTv.setTextColor(AuraUiHelper.textPrimary());
                    idTv.setSingleLine(true);
                    idTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    row.addView(idTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                    tagTv = new TextView(ctx);
                    tagTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                    tagTv.setTypeface(AndroidUtilities.bold());
                    tagTv.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(2), AndroidUtilities.dp(7), AndroidUtilities.dp(2));
                    LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    tLp.leftMargin = AndroidUtilities.dp(8);
                    row.addView(tagTv, tLp);
                    row.setTag(new TextView[]{idTv, tagTv});
                }
                String m = getItem(position);
                idTv.setText(m != null ? m : "");
                String low = m != null ? m.toLowerCase(Locale.US) : "";
                if (low.contains("free")) {
                    tagTv.setText("FREE");
                    tagTv.setTextColor(AuraUiHelper.softGreenText());
                    tagTv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGreenBg(), 0, 8));
                    tagTv.setVisibility(View.VISIBLE);
                } else if (low.contains("coder")) {
                    tagTv.setText("CODE");
                    tagTv.setTextColor(AuraUiHelper.softBlueText());
                    tagTv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 8));
                    tagTv.setVisibility(View.VISIBLE);
                } else if (low.contains("r1") || low.contains("reason")) {
                    tagTv.setText("REASON");
                    tagTv.setTextColor(AuraUiHelper.softAmberText());
                    tagTv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softAmberBg(), 0, 8));
                    tagTv.setVisibility(View.VISIBLE);
                } else if (low.contains("flash")) {
                    tagTv.setText("FAST");
                    tagTv.setTextColor(AuraUiHelper.softGrayText());
                    tagTv.setBackground(AuraUiHelper.makeRoundedDrawable(AuraUiHelper.softGrayBg(), 0, 8));
                    tagTv.setVisibility(View.VISIBLE);
                } else {
                    tagTv.setVisibility(View.GONE);
                }
                return row;
            }
        };
        ListView lv = new ListView(ctx);
        lv.setAdapter(listAdapter);
        lv.setDivider(new android.graphics.drawable.ColorDrawable(AuraUiHelper.dividerCol()));
        lv.setDividerHeight(1);
        int maxH = Math.min(AndroidUtilities.dp(320), (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.46f));
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxH);
        lvLp.topMargin = AndroidUtilities.dp(8);
        wrap.addView(lv, lvLp);
        wrap.setFlexChild(lv, maxH);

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

        BottomSheet dlg = new BottomSheet.Builder(ctx, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(wrap)
                .create();
        AuraUiHelper.configureScrollableSheet(dlg, lv, true);
        if (modelPickerDlg != null) {
            try {
                if (modelPickerDlg.isShowing()) modelPickerDlg.dismiss();
            } catch (Throwable ignore) {
            }
        }
        modelPickerDlg = dlg;
        lv.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < filtered.size()) {
                onPick.run(filtered.get(pos));
                dlg.dismiss();
            }
        });
        android.app.Activity hostAct = getParentActivity();
        if (hostAct == null || hostAct.isFinishing() || (Build.VERSION.SDK_INT >= 17 && hostAct.isDestroyed())) {
            modelPickerDlg = null;
            return;
        }
        dlg.setOnDismissListener(d -> {
            if (modelPickerDlg == dlg) modelPickerDlg = null;
        });
        dlg.show();
    }

    private void addLabelOnly(Context ctx, LinearLayout parent, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(AuraUiHelper.textSecondary());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (parent.getChildCount() > 0) lp.topMargin = AndroidUtilities.dp(10);
        lp.bottomMargin = AndroidUtilities.dp(4);
        parent.addView(tv, lp);
    }

    private EditText addLabeledField(Context ctx, LinearLayout parent, String label, String hint, String val, boolean password) {
        addLabelOnly(ctx, parent, label);
        EditText et = AuraUiHelper.createStyledInput(ctx, hint, val != null ? val : "", false);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        }
        parent.addView(et, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return et;
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
