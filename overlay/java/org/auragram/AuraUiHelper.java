package org.auragram;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.Theme;

/**
 * Shared Telegram 13.4.6-grade UI styling helpers for dialogs and form inputs.
 * Replaces raw legacy Android underlines with crisp rounded light inputs.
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
}
