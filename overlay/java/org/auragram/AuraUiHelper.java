package org.auragram;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

/**
 * Shared Telegram 13.4.6-grade UI styling helpers for dialogs, form inputs,
 * Login page action cards, and section status hero cards.
 */
public final class AuraUiHelper {

    private AuraUiHelper() {
    }

    public static EditText createStyledInput(Context ctx, String hint, String value, boolean multiline) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        if (value != null) {
            et.setText(value);
        }
        et.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        et.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        et.setHintTextColor(0xFF9AA4B2);
        et.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFF4F6F9);
        bg.setCornerRadius(AndroidUtilities.dp(12));
        bg.setStroke(AndroidUtilities.dp(1), 0xFFDCE3EC);
        et.setBackground(bg);

        if (multiline) {
            et.setSingleLine(false);
            et.setMinLines(4);
            et.setMaxLines(12);
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        } else {
            et.setSingleLine(true);
        }
        return et;
    }

    public static LinearLayout wrapDialogField(Context ctx, EditText... fields) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), AndroidUtilities.dp(4));
        for (int i = 0; i < fields.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            if (i > 0) lp.topMargin = AndroidUtilities.dp(10);
            box.addView(fields[i], lp);
        }
        return box;
    }

    /**
     * Sleek Telegram-native rounded 2-row action card for the Login page
     * (AuraGram Cloud Restore + Remote AI Control), styled to match Country/Phone inputs.
     */
    public static View createLoginShortcutsCard(Context ctx, Runnable onCloudClick, Runnable onRemoteClick) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFFFFFFFF);
        cardBg.setCornerRadius(AndroidUtilities.dp(14));
        cardBg.setStroke(AndroidUtilities.dp(1), 0xFFDFE5EC);
        card.setBackground(cardBg);
        card.setClipToOutline(true);

        card.addView(buildLoginShortcutRow(
                ctx, R.drawable.aura_ic_cloud,
                "AuraGram Cloud", "Restore via Email / Google",
                14, 0, onCloudClick
        ), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View divider = new View(ctx);
        divider.setBackgroundColor(0xFFEDF1F5);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        divLp.leftMargin = AndroidUtilities.dp(56);
        divLp.rightMargin = AndroidUtilities.dp(12);
        card.addView(divider, divLp);

        card.addView(buildLoginShortcutRow(
                ctx, R.drawable.aura_ic_remote,
                "Remote AI Control", "Connect via MCP",
                0, 14, onRemoteClick
        ), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        return card;
    }

    private static View buildLoginShortcutRow(Context ctx, int iconRes, String title, String subtitle,
                                              int topRadiusDp, int bottomRadiusDp, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        row.setBackground(Theme.createRadSelectorDrawable(
                Theme.getColor(Theme.key_listSelector),
                AndroidUtilities.dp(topRadiusDp),
                AndroidUtilities.dp(bottomRadiusDp)
        ));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });

        FrameLayout badge = new FrameLayout(ctx);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0xFFEAF3FF);
        badgeBg.setCornerRadius(AndroidUtilities.dp(10));
        badge.setBackground(badgeBg);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(0xFF1E88E5);
        badge.addView(iv, LayoutHelper.createFrame(18, 18, Gravity.CENTER));
        row.addView(badge, LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        titleTv.setTypeface(AndroidUtilities.bold());
        titleTv.setTextColor(0xFF111827);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleTv);

        TextView subTv = new TextView(ctx);
        subTv.setText(subtitle);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        subTv.setTextColor(0xFF6B7280);
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        subTv.setPadding(0, AndroidUtilities.dp(1), 0, 0);
        textCol.addView(subTv);

        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = AndroidUtilities.dp(12);
        textLp.rightMargin = AndroidUtilities.dp(6);
        row.addView(textCol, textLp);

        TextView chevron = new TextView(ctx);
        chevron.setText("\u203A");
        chevron.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        chevron.setTextColor(0xFFB0BAC6);
        row.addView(chevron, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        return row;
    }

    /**
     * Reusable rounded status hero card for Cloud, Remote AI Control, and Aura AI Settings.
     */
    public static View createStatusHeroCard(Context ctx, int iconRes, int badgeStartColor, int badgeEndColor,
                                            String title, String statusPillText, int pillBgColor, int pillTextColor, String subtitle) {
        FrameLayout outer = new FrameLayout(ctx);
        outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFFFFFFFF);
        cardBg.setCornerRadius(AndroidUtilities.dp(16));
        cardBg.setStroke(AndroidUtilities.dp(1), 0xFFE4E9F2);
        card.setBackground(cardBg);
        card.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14));

        FrameLayout badge = new FrameLayout(ctx);
        GradientDrawable badgeBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{badgeStartColor, badgeEndColor}
        );
        badgeBg.setCornerRadius(AndroidUtilities.dp(14));
        badge.setBackground(badgeBg);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Color.WHITE);
        badge.addView(iv, LayoutHelper.createFrame(24, 24, Gravity.CENTER));
        card.addView(badge, LayoutHelper.createLinear(46, 46, Gravity.CENTER_VERTICAL));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        titleTv.setTypeface(AndroidUtilities.bold());
        titleTv.setTextColor(0xFF111827);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (!TextUtils.isEmpty(statusPillText)) {
            TextView pill = new TextView(ctx);
            pill.setText(statusPillText);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            pill.setTypeface(AndroidUtilities.bold());
            pill.setTextColor(pillTextColor);
            pill.setSingleLine(true);
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setColor(pillBgColor);
            pillBg.setCornerRadius(AndroidUtilities.dp(10));
            pill.setBackground(pillBg);
            pill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(3), AndroidUtilities.dp(8), AndroidUtilities.dp(3));
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            pillLp.leftMargin = AndroidUtilities.dp(8);
            topRow.addView(pill, pillLp);
        }
        col.addView(topRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (!TextUtils.isEmpty(subtitle)) {
            TextView subTv = new TextView(ctx);
            subTv.setText(subtitle);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            subTv.setTextColor(0xFF64748B);
            subTv.setMaxLines(2);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            subTv.setPadding(0, AndroidUtilities.dp(4), 0, 0);
            col.addView(subTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = AndroidUtilities.dp(14);
        card.addView(col, colLp);

        outer.addView(card, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return outer;
    }
}
