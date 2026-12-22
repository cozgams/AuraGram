package org.auragram;

import android.content.Context;
import android.graphics.Color;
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
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.List;

/**
 * AuraGram v40 Flagship VPS / Instabox SSH Manager Screen (native Telegram 13.4.6 AuraBaseFragment).
 */
public class AuraVpsManagerActivity extends AuraBaseFragment {

    private static final int ID_ADD_SERVER = 1;
    private static final int ID_OPEN_TERMINAL = 2;
    private static final int ID_SERVER_BASE = 100;

    private List<AuraVpsManager.VpsProfile> cached = new ArrayList<>();

    @Override
    protected CharSequence getTitle() {
        return "VPS & Cloud VMs";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        cached = AuraVpsManager.loadProfiles(ctx);
        String defId = AuraVpsManager.getDefaultProfileId(ctx);

        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.aura_ic_terminal,
                0xFF0EA5E9,
                0xFF2563EB,
                "Cloud VMs & SSH",
                cached.size() + " VM(s)",
                cached.isEmpty() ? AuraUiHelper.softBlueBg() : AuraUiHelper.softGreenBg(),
                cached.isEmpty() ? AuraUiHelper.softBlueText() : AuraUiHelper.softGreenText(),
                "Connect Instabox, free cloud VPSes, or Linux PCs for SSH & SFTP."
        )));

        items.add(UItem.asHeader("Quick Actions"));
        items.add(AuraUiHelper.colorRow(ID_ADD_SERVER, IconBackgroundColors.GREEN, R.drawable.msg_add, "Add VPS / Instabox", "SSH2").accent());
        items.add(AuraUiHelper.colorRow(ID_OPEN_TERMINAL, IconBackgroundColors.BLUE_DEEP, R.drawable.aura_ic_terminal, "Open Live Terminal", "Local + SSH"));
        items.add(UItem.asShadow("SSH passwords and private keys are AES-256-GCM encrypted on-device. Aura AI uses your default VM for vps_exec and SFTP tools."));

        if (!cached.isEmpty()) {
            items.add(UItem.asHeader("Saved Servers"));
            for (int i = 0; i < cached.size(); i++) {
                AuraVpsManager.VpsProfile p = cached.get(i);
                boolean isDef = p.id.equals(defId);
                boolean ok = p.lastConnectedMs > 0 && (TextUtils.isEmpty(p.lastStatus) || !p.lastStatus.startsWith("Error"));
                String label = (isDef ? "\u2605 " : "") + p.name;
                String val = p.host;
                if (val.length() > 14) val = val.substring(0, 13) + "\u2026";
                items.add(AuraUiHelper.colorRow(
                        ID_SERVER_BASE + i,
                        ok ? IconBackgroundColors.GREEN : IconBackgroundColors.BLUE,
                        R.drawable.aura_ic_terminal,
                        label,
                        val
                ));
            }
            items.add(UItem.asShadow("Tap any server to open an interactive SSH terminal, test connectivity, transfer files, or edit credentials."));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        if (item.id == ID_ADD_SERVER) {
            showEditServerSheet(ctx, null);
        } else if (item.id == ID_OPEN_TERMINAL) {
            presentFragment(new AuraTerminalActivity());
        } else if (item.id >= ID_SERVER_BASE) {
            int idx = item.id - ID_SERVER_BASE;
            if (idx >= 0 && idx < cached.size()) {
                AuraVpsManager.VpsProfile p = cached.get(idx);
                showServerOptions(ctx, view, p);
            }
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    private void showServerOptions(Context ctx, View anchor, AuraVpsManager.VpsProfile p) {
        ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.aura_ic_terminal, "Open in Live Terminal", () -> {
            AuraVpsManager.setActiveTarget(ctx, p.id);
            presentFragment(new AuraTerminalActivity(p.id));
        });
        o.add(R.drawable.aura_ic_remote, "Test SSH Connection", () -> {
            AuraUiHelper.showInfoBulletin(this, "Testing SSH to " + p.name + "...");
            new Thread(() -> {
                String res = AuraVpsManager.testConnection(ctx, p.id);
                AndroidUtilities.runOnUIThread(() -> {
                    if (listView != null && listView.adapter != null) listView.adapter.update(true);
                    if (res.startsWith("CONNECTED")) {
                        AuraUiHelper.showSuccessBulletin(this, res.split("\n")[0]);
                    } else {
                        AuraUiHelper.showErrorBulletin(this, res);
                    }
                });
            }, "AuraSshTest").start();
        });
        o.add(R.drawable.aura_ic_sparkle, "Set as Default AI VM", () -> {
            AuraVpsManager.setDefaultProfileId(ctx, p.id);
            if (listView != null && listView.adapter != null) listView.adapter.update(true);
            AuraUiHelper.showSuccessBulletin(this, p.name + " set as default AI VM");
        });
        o.add(R.drawable.msg_edit, "Edit Server", () -> showEditServerSheet(ctx, p));
        o.add(R.drawable.msg_delete, "Delete Server", true, () -> {
            AuraVpsManager.deleteProfile(ctx, p.id);
            if (listView != null && listView.adapter != null) listView.adapter.update(true);
            AuraUiHelper.showDeleteBulletin(this, "Removed " + p.name);
        });
        o.setGravity(Gravity.RIGHT).show();
    }

    private void showEditServerSheet(Context ctx, AuraVpsManager.VpsProfile existing) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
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
        EditText hostEt = AuraUiHelper.createStyledInput(ctx, "Host / IP (e.g. box.instabox.dev or 1.2.3.4)", existing != null ? existing.host : "", false);
        EditText portEt = AuraUiHelper.createStyledInput(ctx, "SSH Port (default 22)", existing != null ? String.valueOf(existing.port) : "22", false);
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText userEt = AuraUiHelper.createStyledInput(ctx, "Username (e.g. root or user)", existing != null ? existing.username : "root", false);

        // Auth mode toggle row (Password vs Private Key)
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
        EditText dirEt = AuraUiHelper.createStyledInput(ctx, "Default Working Dir (optional, e.g. /root)", existing != null ? existing.defaultDir : "", false);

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

        // Quick preset buttons for beginners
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

        TextView saveBtn = new TextView(ctx);
        saveBtn.setText("Save Server");
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        saveBtn.setTypeface(AndroidUtilities.bold());
        saveBtn.setTextColor(Color.WHITE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(13), AndroidUtilities.dp(18), AndroidUtilities.dp(13));
        saveBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        root.addView(saveBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        b.setCustomView(root);
        BottomSheet sheet = b.create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);

        saveBtn.setOnClickListener(v -> {
            String host = hostEt.getText().toString().trim();
            if (TextUtils.isEmpty(host)) {
                AuraUiHelper.showErrorBulletin(this, "Host / IP is required");
                return;
            }
            AuraVpsManager.VpsProfile p = existing != null ? existing : new AuraVpsManager.VpsProfile();
            String nm = nameEt.getText().toString().trim();
            p.name = TextUtils.isEmpty(nm) ? host : nm;
            p.host = host;
            int port = 22;
            try {
                port = Integer.parseInt(portEt.getText().toString().trim());
            } catch (Throwable ignore) {
            }
            p.port = Math.max(1, Math.min(65535, port));
            String u = userEt.getText().toString().trim();
            p.username = TextUtils.isEmpty(u) ? "root" : u;
            p.authType = useKey[0] ? "key" : "password";
            p.secret = secretEt.getText().toString();
            p.passphrase = useKey[0] ? passEt.getText().toString() : "";
            p.defaultDir = dirEt.getText().toString().trim();
            AuraVpsManager.upsertProfile(ctx, p);
            sheet.dismiss();
            if (listView != null && listView.adapter != null) listView.adapter.update(true);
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
        tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
        tv.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softBlueBg(), 0, 12));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }
}
