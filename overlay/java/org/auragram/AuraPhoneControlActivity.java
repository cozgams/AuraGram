package org.auragram;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.List;

/**
 * AuraGram v40.1 Opt-In Android Phone Control Settings Screen (720px-clean AuraBaseFragment).
 */
public class AuraPhoneControlActivity extends AuraBaseFragment {

    private static final int ID_ENABLE_TOGGLE = 1;
    private static final int ID_OPEN_ACCESSIBILITY = 2;
    private static final int ID_OPEN_APP_INFO = 3;
    private static final int ID_SAFETY_MODE = 4;
    private static final int ID_TEST_READ = 5;
    private static final int ID_VIEW_LOG = 6;

    @Override
    protected CharSequence getTitle() {
        return "Android Phone Control";
    }

    @Override
    public void onResume() {
        super.onResume();
        safeUpdateList(true);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Context ctx = getParentActivity();
        if (ctx == null) return;

        boolean connected = AuraAccessibilityService.isServiceConnected();
        boolean enabled = AuraAccessibilityService.isUserEnabled(ctx);
        boolean active = connected && enabled;

        items.add(UItem.asCustomShadow(AuraUiHelper.createStatusHeroCard(
                ctx,
                R.drawable.aura_ic_shield,
                active ? 0xFF10B981 : 0xFF3B82F6,
                active ? 0xFF059669 : 0xFF2563EB,
                active ? "Phone Agent Active" : "Phone Agent Standby",
                active ? "Ready" : (connected ? "Paused" : "Off"),
                active ? AuraUiHelper.softGreenBg() : AuraUiHelper.softGrayBg(),
                active ? AuraUiHelper.softGreenText() : AuraUiHelper.softGrayText(),
                "Let Aura AI tap and read other apps with your permission."
        )));

        items.add(UItem.asHeader("Permission & Safety"));
        items.add(UItem.asButtonCheck(ID_ENABLE_TOGGLE, "Enable Phone Agent", "Allow Aura AI & MCP phone tools.").setChecked(enabled));
        items.add(AuraUiHelper.colorRow(
                ID_OPEN_ACCESSIBILITY,
                connected ? IconBackgroundColors.GREEN : IconBackgroundColors.BLUE,
                R.drawable.aura_ic_shield,
                "Accessibility",
                connected ? "Granted" : "Enable"
        ));
        items.add(AuraUiHelper.colorRow(
                ID_OPEN_APP_INFO,
                IconBackgroundColors.ORANGE,
                R.drawable.aura_ic_general,
                "Android 13+ Unlock",
                "App Info"
        ));
        items.add(AuraUiHelper.colorRow(
                ID_SAFETY_MODE,
                IconBackgroundColors.PURPLE,
                R.drawable.aura_ic_key,
                "Safety Mode",
                AuraAccessibilityService.SAFETY_SHORT_LABELS[AuraAccessibilityService.getSafetyMode(ctx)]
        ));
        items.add(UItem.asShadow("On Android 13–15 sideloaded APKs, open App Info -> ⋮ -> Allow restricted settings first, then enable AuraGram Phone Agent in Accessibility Settings. Password fields are always redacted."));

        items.add(UItem.asHeader("Diagnostics & Activity"));
        items.add(AuraUiHelper.colorRow(ID_TEST_READ, IconBackgroundColors.CYAN, R.drawable.aura_ic_preview, "Test Screen UI Read", "Inspect"));
        int logCount = AuraAccessibilityService.getActionLog().size();
        items.add(AuraUiHelper.colorRow(ID_VIEW_LOG, IconBackgroundColors.GRAY, R.drawable.aura_ic_terminal, "Phone Action Log", logCount + " event(s)"));
        items.add(UItem.asShadow("Sensitive mode shows a floating Approve / Deny pill over any app before tapping 2FA, sign-in, permission, or payment prompts."));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        switch (item.id) {
            case ID_ENABLE_TOGGLE: {
                boolean next = !AuraAccessibilityService.isUserEnabled(ctx);
                AuraAccessibilityService.setUserEnabled(ctx, next);
                safeUpdateList(true);
                if (next && !AuraAccessibilityService.isServiceConnected()) {
                    AuraUiHelper.showInfoBulletin(this, "Next: Grant Accessibility below");
                }
                break;
            }
            case ID_OPEN_ACCESSIBILITY: {
                try {
                    Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Throwable t) {
                    AuraUiHelper.showErrorBulletin(this, "Could not open Accessibility Settings");
                }
                break;
            }
            case ID_OPEN_APP_INFO: {
                try {
                    Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", ctx.getPackageName(), null));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Throwable t) {
                    AuraUiHelper.showErrorBulletin(this, "Could not open App Info");
                }
                break;
            }
            case ID_SAFETY_MODE: {
                ItemOptions o = ItemOptions.makeOptions(this, view);
                int cur = AuraAccessibilityService.getSafetyMode(ctx);
                for (int i = 0; i < AuraAccessibilityService.SAFETY_LABELS.length; i++) {
                    final int idx = i;
                    o.addChecked(cur == idx, AuraAccessibilityService.SAFETY_LABELS[i], () -> {
                        AuraAccessibilityService.setSafetyMode(ctx, idx);
                        safeUpdateList(true);
                    });
                }
                o.setGravity(Gravity.RIGHT).show();
                break;
            }
            case ID_TEST_READ: {
                final Context app = ctx.getApplicationContext();
                Thread inspT = new Thread(() -> {
                    String dump = AuraAccessibilityService.dumpUiTree(app, 25);
                    AndroidUtilities.runOnUIThread(() -> {
                        android.app.Activity act = getParentActivity();
                        if (act != null && !act.isFinishing() && (android.os.Build.VERSION.SDK_INT < 17 || !act.isDestroyed()) && !isFinishing()) {
                            showTextSheet(act, "Screen UI Inspection", dump, false);
                        }
                    });
                }, "AuraPhoneInspect");
                inspT.setDaemon(true);
                inspT.start();
                break;
            }
            case ID_VIEW_LOG: {
                List<String> logs = AuraAccessibilityService.getActionLog();
                StringBuilder sb = new StringBuilder();
                if (logs.isEmpty()) sb.append("No phone actions recorded yet.");
                else for (String l : logs) sb.append(l).append('\n');
                showTextSheet(ctx, "Phone Action Log", sb.toString().trim(), true);
                break;
            }
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    private void showTextSheet(Context ctx, String title, String content, boolean allowClear) {
        BottomSheet.Builder b = new BottomSheet.Builder(ctx, true);
        b.setApplyTopPadding(false);
        b.setApplyBottomPadding(false);
        AuraUiHelper.SheetRootLayout root = AuraUiHelper.createBottomSheetRoot(
                ctx, title, allowClear ? "Recent Phone Agent actions" : "Live Android Accessibility view");

        ScrollView sv = new ScrollView(ctx);
        sv.setBackground(AuraUiHelper.makeRoundedDrawable(0xFF0F172A, 0x22FFFFFF, 14));
        TextView tv = new TextView(ctx);
        tv.setText(content);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        tv.setTextColor(0xFFE2E8F0);
        tv.setTextIsSelectable(true);
        tv.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        sv.addView(tv, new ScrollView.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.setFlexChild(sv, AndroidUtilities.dp(280));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = AndroidUtilities.dp(12);
        root.addView(btnRow, brLp);

        TextView copyBtn = new TextView(ctx);
        copyBtn.setText("Copy");
        copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        copyBtn.setTypeface(AndroidUtilities.bold());
        copyBtn.setTextColor(Color.WHITE);
        copyBtn.setGravity(Gravity.CENTER);
        copyBtn.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));
        copyBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.accentBlue(), 0, 14));
        btnRow.addView(copyBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        b.setCustomView(root);
        BottomSheet sheet = b.create();
        AuraUiHelper.configureScrollableSheet(sheet, sv, true);

        copyBtn.setOnClickListener(v -> {
            AndroidUtilities.addToClipboard(content);
            sheet.dismiss();
            AuraUiHelper.showCopyBulletin(this, "Copied to clipboard");
        });

        if (allowClear) {
            TextView clearBtn = new TextView(ctx);
            clearBtn.setText("Clear");
            clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
            clearBtn.setTypeface(AndroidUtilities.bold());
            clearBtn.setTextColor(AuraUiHelper.softRedText());
            clearBtn.setGravity(Gravity.CENTER);
            clearBtn.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));
            clearBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(AuraUiHelper.softRedBg(), 0, 14));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f);
            cLp.leftMargin = AndroidUtilities.dp(8);
            btnRow.addView(clearBtn, cLp);
            clearBtn.setOnClickListener(v -> {
                AuraAccessibilityService.clearActionLog();
                sheet.dismiss();
                safeUpdateList(true);
                AuraUiHelper.showDeleteBulletin(this, "Action log cleared");
            });
        }

        showDialog(sheet);
    }
}
