package org.auragram;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.LaunchActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.Locale;

/**
 * Shared Telegram 13.4.6-grade UI styling helpers (Light & Dark Theme adaptive):
 * - Theme palette helpers so every card/chip/sheet adapts cleanly to Light & Dark themes
 * - Cached profile photo thumbnails + 8-color monogram avatars
 * - Settings Screen quick "Accounts" card (matching iMe/Telegraph layout)
 * - Floating Quick Account Switcher sheet (accessible from anywhere)
 * - Styled dialog inputs, Login shortcuts card, and Status Hero cards
 */
public final class AuraUiHelper {

    public static final int[][] AVATAR_GRADIENTS = new int[][]{
            {0xFF56C25A, 0xFF349D3B}, // Green
            {0xFF42A5F5, 0xFF1569CF}, // Telegram Blue
            {0xFFE95C8A, 0xFFD63B70}, // Pink
            {0xFF9C6ADE, 0xFF713EBE}, // Purple
            {0xFFFF9838, 0xFFE56C17}, // Orange
            {0xFF26C6DA, 0xFF0097A7}, // Cyan
            {0xFF5C6BC0, 0xFF3949AB}, // Indigo
            {0xFF26A69A, 0xFF00796B}  // Teal
    };

    private AuraUiHelper() {
    }

    /**
     * Computes the exact bottom inset (in px) that a bottom-anchored dock inside {@code root}
     * needs so it sits flush above the soft keyboard or system navigation bar without
     * double-padding under ADJUST_RESIZE.
     */
    public static int computeDockBottomInsetPx(View root, boolean kbOpen, int fallbackNavH) {
        if (root == null || root.getHeight() <= 0) {
            return kbOpen ? 0 : Math.max(0, fallbackNavH);
        }
        android.graphics.Rect r = new android.graphics.Rect();
        root.getWindowVisibleDisplayFrame(r);
        int screenH = root.getRootView() != null ? root.getRootView().getHeight() : 0;
        int[] loc = new int[2];
        root.getLocationInWindow(loc);
        int viewBottom = loc[1] + root.getHeight();
        int overlap = Math.max(0, viewBottom - r.bottom);
        if (kbOpen) {
            return overlap;
        }
        boolean extendsToScreenBottom = screenH > 0 && viewBottom >= screenH - AndroidUtilities.dp(2);
        return extendsToScreenBottom ? Math.max(overlap, Math.max(0, fallbackNavH)) : overlap;
    }

    // ---- Shared Light & Dark Theme Palette Helpers ----
    public static boolean isDarkSurface() {
        try {
            int bg = Theme.getColor(Theme.key_windowBackgroundWhite);
            int r = (bg >> 16) & 0xFF;
            int g = (bg >> 8) & 0xFF;
            int b = bg & 0xFF;
            return ((r * 299) + (g * 587) + (b * 114)) / 1000 < 128;
        } catch (Throwable ignore) {
            return false;
        }
    }

    public static int pageBg() {
        try {
            int c = Theme.getColor(Theme.key_windowBackgroundGray);
            if (c != 0) return c;
        } catch (Throwable ignore) {
        }
        return isDarkSurface() ? 0xFF12161D : 0xFFF1F1F3;
    }

    public static int cardBg() {
        try {
            int c = Theme.getColor(Theme.key_windowBackgroundWhite);
            if (c != 0) return c;
        } catch (Throwable ignore) {
        }
        return isDarkSurface() ? 0xFF1B212C : 0xFFFFFFFF;
    }

    public static int cardBorder() {
        return isDarkSurface() ? 0x1FFFFFFF : 0x14000000;
    }

    public static int surfaceAltBg() {
        int c = cardBg();
        if (isDarkSurface()) {
            return blendColors(c, 0xFFFFFFFF, 0.06f);
        }
        return blendColors(c, 0xFF000000, 0.035f);
    }

    public static int dividerCol() {
        try {
            int c = Theme.getColor(Theme.key_divider);
            if (c != 0) return c;
        } catch (Throwable ignore) {
        }
        return isDarkSurface() ? 0xFF27313F : 0xFFE6E9EE;
    }

    public static int textPrimary() {
        try {
            int c = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
            if (c != 0) return c;
        } catch (Throwable ignore) {
        }
        return isDarkSurface() ? 0xFFF1F5F9 : 0xFF111827;
    }

    public static int textSecondary() {
        try {
            int c = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);
            if (c != 0) return c;
        } catch (Throwable ignore) {
        }
        return isDarkSurface() ? 0xFF94A3B8 : 0xFF64748B;
    }

    public static int accentBlue() {
        try {
            int c = Theme.getColor(Theme.key_featuredStickers_addButton);
            if (c != 0 && Color.alpha(c) > 200) return c;
        } catch (Throwable ignore) {
        }
        try {
            int c = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4);
            if (c != 0 && Color.alpha(c) > 200) return c;
        } catch (Throwable ignore) {
        }
        return isDarkSurface() ? 0xFF60A5FA : 0xFF2684E8;
    }

    public static int accentBlueLight() {
        return blendColors(accentBlue(), Color.WHITE, isDarkSurface() ? 0.16f : 0.24f);
    }

    public static int softBlueBg() {
        return blendColors(cardBg(), accentBlue(), isDarkSurface() ? 0.22f : 0.11f);
    }

    public static int softBlueText() {
        try {
            int c = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4);
            if (c != 0 && Color.alpha(c) > 200) return c;
        } catch (Throwable ignore) {
        }
        return accentBlue();
    }

    public static int blendColors(int base, int overlay, float ratio) {
        float inv = 1f - ratio;
        int r = Math.min(255, Math.max(0, Math.round(Color.red(base) * inv + Color.red(overlay) * ratio)));
        int g = Math.min(255, Math.max(0, Math.round(Color.green(base) * inv + Color.green(overlay) * ratio)));
        int b = Math.min(255, Math.max(0, Math.round(Color.blue(base) * inv + Color.blue(overlay) * ratio)));
        return Color.rgb(r, g, b);
    }

    /** Zero-bleed frosted top header fade matching official Telegram 13.4.6 glass screens. */
    public static GradientDrawable createTopHeaderFadeDrawable() {
        int bg = pageBg();
        int solid = Color.argb(255, Color.red(bg), Color.green(bg), Color.blue(bg));
        int soft = Color.argb(242, Color.red(bg), Color.green(bg), Color.blue(bg));
        int transparent = Color.argb(0, Color.red(bg), Color.green(bg), Color.blue(bg));
        return new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{solid, solid, solid, soft, transparent}
        );
    }

    /** Native Telegram 13.4.6 borderless elevated pill/card helper (zero harsh gray box strokes). */
    public static Drawable makeGlassCardDrawable(int radiusDp) {
        return makeRippleRoundedDrawable(cardBg(), 0, radiusDp);
    }

    /**
     * Lifecycle-safe frosted header scrim controller for floating glass ActionBar screens:
     * auto-sizes to header bottom + 14dp, re-tints on live Light/Dark/Accent theme changes,
     * and cleanly detaches its layout listener in onFragmentDestroy().
     */
    public static final class FrostedHeaderScrim {
        private final View scrim;
        private View header;
        private View.OnLayoutChangeListener listener;

        private FrostedHeaderScrim(View scrim, View header, View.OnLayoutChangeListener listener) {
            this.scrim = scrim;
            this.header = header;
            this.listener = listener;
        }

        public void refresh() {
            if (scrim != null) {
                scrim.setBackground(createTopHeaderFadeDrawable());
            }
        }

        public void detach() {
            if (header != null && listener != null) {
                header.removeOnLayoutChangeListener(listener);
            }
            header = null;
            listener = null;
        }
    }

    /**
     * Attaches a zero-bleed frosted header fade scrim directly behind a floating glass ActionBar
     * or SimpleActionBar inside a FrameLayout root, returning a handle to refresh/detach cleanly.
     */
    public static FrostedHeaderScrim attachFrostedHeaderScrim(FrameLayout root, View header) {
        if (root == null || header == null) return null;
        final View scrim = new View(root.getContext());
        scrim.setBackground(createTopHeaderFadeDrawable());
        scrim.setClickable(false);
        scrim.setFocusable(false);
        int initH = AndroidUtilities.statusBarHeight + org.telegram.ui.ActionBar.ActionBar.getCurrentActionBarHeight() + AndroidUtilities.dp(18);
        FrameLayout.LayoutParams lp = LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP);
        lp.height = initH;
        int idx = root.indexOfChild(header);
        if (idx >= 0) {
            root.addView(scrim, idx, lp);
        } else {
            root.addView(scrim, lp);
        }
        View.OnLayoutChangeListener listener = (v, l, t, r, b, ol, ot, or, ob) -> {
            final int want = b + AndroidUtilities.dp(14);
            if (want > AndroidUtilities.dp(40)) {
                scrim.post(() -> {
                    android.view.ViewGroup.LayoutParams p = scrim.getLayoutParams();
                    if (p != null && p.height != want) {
                        p.height = want;
                        scrim.setLayoutParams(p);
                    }
                });
            }
        };
        header.addOnLayoutChangeListener(listener);
        return new FrostedHeaderScrim(scrim, header, listener);
    }

    public static int softGreenBg() {
        return isDarkSurface() ? 0xFF133322 : 0xFFDCFCE7;
    }

    public static int softGreenText() {
        return isDarkSurface() ? 0xFF4ADE80 : 0xFF15803D;
    }

    public static int softAmberBg() {
        return isDarkSurface() ? 0xFF3A2910 : 0xFFFEF3C7;
    }

    public static int softAmberText() {
        return isDarkSurface() ? 0xFFFBBF24 : 0xFFB45309;
    }

    public static int softRedBg() {
        return isDarkSurface() ? 0xFF3D191E : 0xFFFEE2E2;
    }

    public static int softRedText() {
        return isDarkSurface() ? 0xFFF87171 : 0xFFB91C1C;
    }

    public static int softGrayBg() {
        return isDarkSurface() ? 0xFF28313E : 0xFFF1F5F9;
    }

    public static int softGrayText() {
        return isDarkSurface() ? 0xFFCBD5E1 : 0xFF475569;
    }

    public static GradientDrawable makeRoundedDrawable(int fill, int border, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(AndroidUtilities.dp(radiusDp));
        if (border != 0) {
            gd.setStroke(AndroidUtilities.dp(1), border);
        }
        return gd;
    }

    public static Drawable makeRippleRoundedDrawable(int fill, int border, float radiusDp) {
        GradientDrawable base = new GradientDrawable();
        base.setColor(fill);
        base.setCornerRadius(AndroidUtilities.dp(radiusDp));
        if (border != 0) {
            base.setStroke(AndroidUtilities.dp(1), border);
        }
        if (Build.VERSION.SDK_INT >= 21) {
            int rippleCol = 0;
            try {
                rippleCol = Theme.getColor(Theme.key_listSelector);
            } catch (Throwable ignore) {
            }
            if (rippleCol == 0) {
                rippleCol = isDarkSurface() ? 0x26FFFFFF : 0x1A000000;
            }
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            mask.setCornerRadius(AndroidUtilities.dp(radiusDp));
            return new RippleDrawable(ColorStateList.valueOf(rippleCol), base, mask);
        }
        return base;
    }

    // ---- Native Telegram Gradient Squircle Row Factory & Bulletin Helpers ----
    public static class ColorRowFactory extends UItem.UItemFactory<TextCell> {
        static {
            setup(new ColorRowFactory());
        }

        public static UItem of(int id, int topColor, int bottomColor, int iconRes, CharSequence title, CharSequence value) {
            UItem item = UItem.ofFactory(ColorRowFactory.class);
            item.id = id;
            item.iconResId = iconRes;
            item.text = title;
            item.textValue = value;
            item.longValue = ((long) bottomColor << 32) | (topColor & 0xFFFFFFFFL);
            return item;
        }

        @Override
        public TextCell createView(Context context, RecyclerListView listView, int currentAccount, int classGuid, Theme.ResourcesProvider resourcesProvider) {
            return new TextCell(context, resourcesProvider);
        }

        @Override
        public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter, UniversalRecyclerView listView) {
            TextCell cell = (TextCell) view;
            int top = (int) item.longValue;
            int bottom = (int) (item.longValue >>> 32);
            String title = item.text != null ? item.text.toString() : "";
            if (TextUtils.isEmpty(item.textValue)) {
                cell.setTextAndColorfulIcon(title, item.iconResId, top, divider);
                if (top != bottom) {
                    cell.setColorfulIcon(top, bottom, item.iconResId);
                }
            } else {
                cell.setTextAndValueAndColorfulIcon(title, item.textValue, false, item.iconResId, top, bottom, divider);
            }
            int textKey = item.accent
                    ? Theme.key_windowBackgroundWhiteBlueText4
                    : (item.red ? Theme.key_text_RedRegular : Theme.key_windowBackgroundWhiteBlackText);
            cell.setColors(-1, textKey);
            cell.setEnabled(item.enabled, false);
        }
    }

    public static UItem colorRow(int id, IconBackgroundColors color, int iconRes, CharSequence title) {
        IconBackgroundColors c = color != null ? color : IconBackgroundColors.BLUE;
        return ColorRowFactory.of(id, c.top, c.bottom, iconRes, title, null);
    }

    public static UItem colorRow(int id, IconBackgroundColors color, int iconRes, CharSequence title, CharSequence value) {
        IconBackgroundColors c = color != null ? color : IconBackgroundColors.BLUE;
        return ColorRowFactory.of(id, c.top, c.bottom, iconRes, title, value);
    }

    public static UItem colorRow(int id, int topColor, int bottomColor, int iconRes, CharSequence title, CharSequence value) {
        return ColorRowFactory.of(id, topColor, bottomColor, iconRes, title, value);
    }

    public static void showBulletin(BaseFragment frag, int rawIcon, String msg) {
        if (TextUtils.isEmpty(msg)) return;
        try {
            if (frag != null) {
                Dialog vis = frag.getVisibleDialog();
                if (vis != null && vis.isShowing()) {
                    if (vis instanceof BottomSheet) {
                        FrameLayout c = ((BottomSheet) vis).getContainer();
                        if (c != null) {
                            BulletinFactory.of(c, frag.getResourceProvider()).createSimpleBulletin(rawIcon, msg).show();
                            return;
                        }
                    }
                    Activity act = frag.getParentActivity();
                    if (act != null && !act.isFinishing() && (Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                if (BulletinFactory.canShowBulletin(frag)) {
                    BulletinFactory.of(frag).createSimpleBulletin(rawIcon, msg).show();
                    return;
                }
            }
        } catch (Throwable ignore) {
        }
        try {
            Activity act = frag != null ? frag.getParentActivity() : null;
            if (act != null && !act.isFinishing() && (Build.VERSION.SDK_INT < 17 || !act.isDestroyed())) {
                Toast.makeText(act, msg, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignore) {
        }
    }

    public static void showSuccessBulletin(BaseFragment frag, String msg) {
        showBulletin(frag, R.raw.contact_check, msg);
    }

    public static void showCopyBulletin(BaseFragment frag, String msg) {
        showBulletin(frag, R.raw.copy, msg);
    }

    public static void showInfoBulletin(BaseFragment frag, String msg) {
        showBulletin(frag, R.raw.chats_infotip, msg);
    }

    public static void showErrorBulletin(BaseFragment frag, String msg) {
        showBulletin(frag, R.raw.ic_ban, msg);
    }

    public static void showDeleteBulletin(BaseFragment frag, String msg) {
        showBulletin(frag, R.raw.ic_delete, msg);
    }

    /** Subtle native Android tactile feedback that respects the phone's system haptic preference. */
    public static void hapticTap(View v) {
        if (v == null) return;
        try {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Throwable ignore) {
        }
    }

    public static void hapticLongPress(View v) {
        if (v == null) return;
        try {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        } catch (Throwable ignore) {
        }
    }

    /** Turns raw Java/Android network exceptions into clear, plain-English messages for users. */
    public static String friendlyNetworkError(Throwable e, String fallback) {
        Throwable cur = e;
        String rawMsg = "";
        int depth = 0;
        while (cur != null && depth < 5) {
            if (cur instanceof java.net.UnknownHostException) {
                return "No internet connection \u2014 check Wi-Fi or mobile data.";
            }
            if (cur instanceof java.net.SocketTimeoutException) {
                return "Connection timed out \u2014 please try again.";
            }
            if (cur instanceof java.net.ConnectException) {
                return "Server unreachable right now \u2014 please try again.";
            }
            if (cur instanceof javax.net.ssl.SSLException) {
                return "Secure connection failed \u2014 check device date & time.";
            }
            String m = cur.getMessage();
            if (!TextUtils.isEmpty(m)) {
                String low = m.toLowerCase(Locale.US);
                if (low.contains("unable to resolve host") || low.contains("no address associated")) {
                    return "No internet connection \u2014 check Wi-Fi or mobile data.";
                }
                if (low.contains("timed out") || low.contains("timeout")) {
                    return "Connection timed out \u2014 please try again.";
                }
                if (low.contains("connection refused") || low.contains("failed to connect")) {
                    return "Server unreachable right now \u2014 please try again.";
                }
                if (low.contains("trust anchor") || low.contains("ssl handshake") || low.contains("handshake aborted")) {
                    return "Secure connection failed \u2014 check device date & time.";
                }
                if (TextUtils.isEmpty(rawMsg)) {
                    rawMsg = m.trim();
                }
            }
            cur = cur.getCause();
            depth++;
        }
        if (!TextUtils.isEmpty(rawMsg)) {
            rawMsg = rawMsg.replaceFirst("^(?:java|javax|android|org\\.json)\\.[A-Za-z0-9_.]+(?:Exception|Error):\\s*", "").trim();
            if (!TextUtils.isEmpty(rawMsg)) {
                return rawMsg;
            }
        }
        return !TextUtils.isEmpty(fallback) ? fallback : "Something went wrong \u2014 please try again.";
    }

    /** Borderless Telegram 13.4.6-style guided empty-state card with circular icon badge and 1-2 action buttons. */
    public static View createEmptyStateCard(Context ctx, int iconRes, String title, String subtitle,
                                            String primaryLabel, Runnable onPrimary,
                                            String secondaryLabel, Runnable onSecondary) {
        FrameLayout outer = new FrameLayout(ctx);
        outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(makeRoundedDrawable(cardBg(), 0, 16));
        card.setPadding(AndroidUtilities.dp(22), AndroidUtilities.dp(26), AndroidUtilities.dp(22), AndroidUtilities.dp(26));

        FrameLayout badge = new FrameLayout(ctx);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(softBlueBg());
        badge.setBackground(badgeBg);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(accentBlue());
        badge.addView(iv, LayoutHelper.createFrame(26, 26, Gravity.CENTER));
        card.addView(badge, LayoutHelper.createLinear(54, 54, Gravity.CENTER_HORIZONTAL));

        if (!TextUtils.isEmpty(title)) {
            TextView titleTv = new TextView(ctx);
            titleTv.setText(title);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16.5f);
            titleTv.setTypeface(AndroidUtilities.bold());
            titleTv.setTextColor(textPrimary());
            titleTv.setGravity(Gravity.CENTER);
            card.addView(titleTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 14, 0, 0));
        }

        if (!TextUtils.isEmpty(subtitle)) {
            TextView subTv = new TextView(ctx);
            subTv.setText(subtitle);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            subTv.setTextColor(textSecondary());
            subTv.setGravity(Gravity.CENTER);
            subTv.setLineSpacing(AndroidUtilities.dp(2), 1.05f);
            card.addView(subTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 0));
        }

        boolean hasPrimary = !TextUtils.isEmpty(primaryLabel);
        boolean hasSecondary = !TextUtils.isEmpty(secondaryLabel);
        if (hasPrimary || hasSecondary) {
            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER);
            if (hasPrimary) {
                TextView pBtn = new TextView(ctx);
                pBtn.setText(primaryLabel);
                pBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                pBtn.setTypeface(AndroidUtilities.bold());
                pBtn.setTextColor(Color.WHITE);
                pBtn.setGravity(Gravity.CENTER);
                pBtn.setSingleLine(true);
                pBtn.setEllipsize(TextUtils.TruncateAt.END);
                pBtn.setBackground(makeRippleRoundedDrawable(accentBlue(), 0, 14));
                pBtn.setPadding(AndroidUtilities.dp(hasSecondary ? 12 : 22), AndroidUtilities.dp(10), AndroidUtilities.dp(hasSecondary ? 12 : 22), AndroidUtilities.dp(10));
                pBtn.setOnClickListener(v -> {
                    hapticTap(v);
                    if (onPrimary != null) onPrimary.run();
                });
                LinearLayout.LayoutParams pLp = hasSecondary
                        ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        : LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT);
                btnRow.addView(pBtn, pLp);
            }
            if (hasSecondary) {
                TextView sBtn = new TextView(ctx);
                sBtn.setText(secondaryLabel);
                sBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
                sBtn.setTypeface(AndroidUtilities.bold());
                sBtn.setTextColor(softBlueText());
                sBtn.setGravity(Gravity.CENTER);
                sBtn.setSingleLine(true);
                sBtn.setEllipsize(TextUtils.TruncateAt.END);
                sBtn.setBackground(makeRippleRoundedDrawable(softBlueBg(), 0, 14));
                sBtn.setPadding(AndroidUtilities.dp(hasPrimary ? 12 : 18), AndroidUtilities.dp(10), AndroidUtilities.dp(hasPrimary ? 12 : 18), AndroidUtilities.dp(10));
                sBtn.setOnClickListener(v -> {
                    hapticTap(v);
                    if (onSecondary != null) onSecondary.run();
                });
                LinearLayout.LayoutParams sLp = hasPrimary
                        ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        : LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT);
                if (hasPrimary) sLp.leftMargin = AndroidUtilities.dp(8);
                btnRow.addView(sBtn, sLp);
            }
            card.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 16, 0, 0));
        }

        outer.addView(card, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return outer;
    }

    /**
     * Vertical BottomSheet container that shrinks a marked scrollable/editor child dynamically
     * whenever the soft keyboard reduces available height on 720x1280 displays, so footers stay visible.
     */
    public static class SheetRootLayout extends LinearLayout {
        private View flexChild;
        private int flexMaxPx;

        public SheetRootLayout(Context context) {
            super(context);
            setOrientation(VERTICAL);
        }

        public void setFlexChild(View child, int maxHeightPx) {
            this.flexChild = child;
            this.flexMaxPx = maxHeightPx;
            requestLayout();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (flexChild != null && flexChild.getParent() == this
                    && flexChild.getVisibility() != GONE
                    && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                int availH = MeasureSpec.getSize(heightMeasureSpec) - getPaddingTop() - getPaddingBottom();
                int fixedH = 0;
                int childWSpec = MeasureSpec.makeMeasureSpec(
                        Math.max(0, MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight()),
                        MeasureSpec.EXACTLY);
                for (int i = 0; i < getChildCount(); i++) {
                    View c = getChildAt(i);
                    if (c == flexChild || c.getVisibility() == GONE) continue;
                    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) c.getLayoutParams();
                    int cWSpec = getChildMeasureSpec(widthMeasureSpec,
                            getPaddingLeft() + getPaddingRight() + lp.leftMargin + lp.rightMargin, lp.width);
                    int cHSpec = lp.height >= 0
                            ? MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                            : MeasureSpec.makeMeasureSpec(Math.max(0, availH), MeasureSpec.AT_MOST);
                    c.measure(cWSpec, cHSpec);
                    fixedH += c.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
                }
                LinearLayout.LayoutParams fLp = (LinearLayout.LayoutParams) flexChild.getLayoutParams();
                int remain = availH - fixedH - fLp.topMargin - fLp.bottomMargin;
                int minFloor = Math.min(AndroidUtilities.dp(96), Math.max(AndroidUtilities.dp(56), remain));
                int maxAllowed = Math.min(flexMaxPx, Math.max(minFloor, remain));
                flexChild.measure(childWSpec, MeasureSpec.makeMeasureSpec(maxAllowed, MeasureSpec.AT_MOST));
                int naturalH = flexChild.getMeasuredHeight();
                int targetH = naturalH > 0 ? Math.min(maxAllowed, naturalH) : maxAllowed;
                if (fLp.height != targetH) {
                    fLp.height = targetH;
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    /** Prevents BottomSheet swipe-to-dismiss from hijacking upward scroll inside ScrollView/ListView/EditText. */
    public static void configureScrollableSheet(BottomSheet sheet, View scrollChild, boolean lockSwipeDismiss) {
        if (sheet != null && lockSwipeDismiss) {
            sheet.setCanDismissWithSwipe(false);
        }
        if (scrollChild != null) {
            if (!(scrollChild instanceof EditText)) {
                scrollChild.setVerticalScrollBarEnabled(false);
            }
            scrollChild.setOnTouchListener((v, ev) -> {
                ViewParent parent = v.getParent();
                if (parent != null) {
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                        boolean disallow = lockSwipeDismiss || v.canScrollVertically(-1);
                        parent.requestDisallowInterceptTouchEvent(disallow);
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        parent.requestDisallowInterceptTouchEvent(false);
                    }
                }
                return false;
            });
        }
    }

    public static SheetRootLayout createBottomSheetRoot(Context ctx, String title, String subtitle) {
        SheetRootLayout root = new SheetRootLayout(ctx);
        root.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(10), AndroidUtilities.dp(18), AndroidUtilities.dp(16));

        View handle = new View(ctx);
        int handleCol = Color.argb(90, Color.red(textSecondary()), Color.green(textSecondary()), Color.blue(textSecondary()));
        handle.setBackground(makeRoundedDrawable(handleCol, 0, 2));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(AndroidUtilities.dp(36), AndroidUtilities.dp(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = AndroidUtilities.dp(12);
        root.addView(handle, hLp);

        if (!TextUtils.isEmpty(title)) {
            TextView tv = new TextView(ctx);
            tv.setText(title);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
            tv.setTypeface(AndroidUtilities.bold());
            tv.setTextColor(textPrimary());
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(tv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }
        if (!TextUtils.isEmpty(subtitle)) {
            TextView sub = new TextView(ctx);
            sub.setText(subtitle);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            sub.setTextColor(textSecondary());
            sub.setPadding(0, AndroidUtilities.dp(3), 0, AndroidUtilities.dp(6));
            root.addView(sub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }
        return root;
    }

    // ---- Avatars (Real Profile Photo Thumbnail + Gradient Monogram Fallback) ----
    public static FrameLayout createMonogramAvatar(Context ctx, String initials, int colorIndex, int sizeDp,
                                                   boolean activeRing, boolean pinnedDot) {
        return createAvatarInternal(ctx, null, initials, colorIndex, sizeDp, activeRing, pinnedDot, 0);
    }

    public static FrameLayout createAccountAvatar(Context ctx, AuraVaultManager.AccountRecord rec, int sizeDp,
                                                  boolean activeRing, boolean pinnedDot, int alertDotColor) {
        Bitmap bmp = rec != null ? AuraVaultManager.loadAvatarThumbBitmap(ctx, rec.id) : null;
        String initials = AuraVaultManager.getInitials(rec);
        int cIdx = rec != null ? rec.colorIndex : 0;
        return createAvatarInternal(ctx, bmp, initials, cIdx, sizeDp, activeRing, pinnedDot, alertDotColor);
    }

    private static FrameLayout createAvatarInternal(Context ctx, Bitmap bmp, String initials, int colorIndex, int sizeDp,
                                                    boolean activeRing, boolean pinnedDot, int alertDotColor) {
        FrameLayout box = new FrameLayout(ctx);
        int[][] pal = AVATAR_GRADIENTS;
        int[] cols = pal[Math.abs(colorIndex) % pal.length];

        if (bmp != null && !bmp.isRecycled()) {
            FrameLayout photoWrap = new FrameLayout(ctx);
            if (activeRing) {
                GradientDrawable ring = new GradientDrawable();
                ring.setShape(GradientDrawable.OVAL);
                ring.setColor(Color.TRANSPARENT);
                ring.setStroke(AndroidUtilities.dp(2), 0xFF22C55E);
                photoWrap.setBackground(ring);
                photoWrap.setPadding(AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2));
            }
            ImageView iv = new ImageView(ctx);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setClipToOutline(true);
            iv.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            photoWrap.addView(iv, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            box.addView(photoWrap, LayoutHelper.createFrame(sizeDp, sizeDp, Gravity.CENTER));
        } else {
            TextView tv = new TextView(ctx);
            tv.setText(!TextUtils.isEmpty(initials) ? initials : "A");
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp >= 44 ? 16 : 13.5f);
            tv.setTypeface(AndroidUtilities.bold());
            tv.setTextColor(Color.WHITE);
            tv.setGravity(Gravity.CENTER);

            GradientDrawable circle = new GradientDrawable(GradientDrawable.Orientation.TL_BR, cols);
            circle.setShape(GradientDrawable.OVAL);
            if (activeRing) {
                circle.setStroke(AndroidUtilities.dp(2), 0xFF22C55E);
            }
            tv.setBackground(circle);
            box.addView(tv, LayoutHelper.createFrame(sizeDp, sizeDp, Gravity.CENTER));
        }

        int surfaceCol = cardBg();
        if (activeRing) {
            box.addView(makeStatusDot(ctx, 0xFF22C55E, surfaceCol), LayoutHelper.createFrame(11, 11, Gravity.RIGHT | Gravity.BOTTOM));
        }
        if (pinnedDot) {
            box.addView(makeStatusDot(ctx, accentBlue(), surfaceCol), LayoutHelper.createFrame(10, 10, Gravity.RIGHT | Gravity.TOP));
        }
        if (alertDotColor != 0) {
            box.addView(makeStatusDot(ctx, alertDotColor, surfaceCol), LayoutHelper.createFrame(10, 10, Gravity.LEFT | Gravity.BOTTOM));
        }
        return box;
    }

    private static View makeStatusDot(Context ctx, int fillCol, int strokeCol) {
        View dot = new View(ctx);
        GradientDrawable db = new GradientDrawable();
        db.setShape(GradientDrawable.OVAL);
        db.setColor(fillCol);
        db.setStroke(AndroidUtilities.dp(1.5f), strokeCol);
        dot.setBackground(db);
        return dot;
    }

    // ---- Settings Screen Quick "Accounts" Card ----
    public static View createSettingsAccountsCard(Activity act, Runnable onOpenVault, Runnable onAddAccount) {
        FrameLayout outer = new FrameLayout(act);
        outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRoundedDrawable(cardBg(), 0, 16));
        card.setClipToOutline(true);

        // v32: throttled background sync so Settings / Quick Switcher never spawn unbounded threads or stall UI.
        scheduleThrottledVaultSync(act);
        List<AuraVaultManager.AccountRecord> all = AuraVaultManager.loadAccounts(act);
        AuraVaultMonitor.VaultSummary mon = AuraVaultMonitor.getCachedLightSummary(act, all);
        int warnDays = AuraVaultMonitor.getIdleWarnDays(act);
        int attentionCount = mon.attentionCount();

        // Header: "Accounts" + alert/total shortcut
        LinearLayout headerRow = new LinearLayout(act);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(4));

        TextView hdr = new TextView(act);
        hdr.setText("Accounts");
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        hdr.setTypeface(AndroidUtilities.bold());
        hdr.setTextColor(accentBlue());
        headerRow.addView(hdr, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView vaultLink = new TextView(act);
        vaultLink.setText(attentionCount > 0 ? (attentionCount + " Alert \u203A") : "Manage \u203A");
        vaultLink.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        vaultLink.setTypeface(AndroidUtilities.bold());
        vaultLink.setTextColor(attentionCount > 0 ? softAmberText() : accentBlue());
        vaultLink.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(2), AndroidUtilities.dp(2), AndroidUtilities.dp(2));
        vaultLink.setOnClickListener(v -> {
            if (onOpenVault != null) onOpenVault.run();
        });
        headerRow.addView(vaultLink);
        card.addView(headerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Sort top 4 quick-switch accounts: non-selected active first, then pinned, then recently used, then selected
        List<AuraVaultManager.AccountRecord> ordered = new ArrayList<>(all);
        final int curSlot = UserConfig.selectedAccount;
        Collections.sort(ordered, (a, b) -> {
            boolean aAct = a.activeSlot >= 0;
            boolean bAct = b.activeSlot >= 0;
            if (aAct != bAct) return aAct ? -1 : 1;
            if (aAct && bAct) {
                if (a.activeSlot == curSlot && b.activeSlot != curSlot) return 1;
                if (b.activeSlot == curSlot && a.activeSlot != curSlot) return -1;
            }
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Long.compare(b.lastUsedMs, a.lastUsedMs);
        });

        int limit = Math.min(4, ordered.size());
        for (int i = 0; i < limit; i++) {
            final AuraVaultManager.AccountRecord rec = ordered.get(i);
            AuraVaultMonitor.AccountHealth health = mon.byId.get(rec.id);
            int alertDot = 0;
            if (health != null) {
                if (!health.sessionValid) alertDot = 0xFFEF4444;
                else if (health.idleWarning || health.isDuplicateOrGhost) alertDot = 0xFFF59E0B;
            }

            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(9), AndroidUtilities.dp(14), AndroidUtilities.dp(9));
            row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> {
                if (rec.activeSlot >= 0) {
                    if (rec.activeSlot != UserConfig.selectedAccount && LaunchActivity.instance != null) {
                        LaunchActivity.instance.switchToAccount(rec.activeSlot, true);
                    } else if (onOpenVault != null) {
                        onOpenVault.run();
                    }
                } else {
                    AuraVaultManager.requestActivateAccount(act, rec.id, AuraVaultManager.pickTargetSlot(act));
                }
            });
            row.setOnLongClickListener(v -> {
                if (onOpenVault != null) onOpenVault.run();
                return true;
            });

            FrameLayout avatar = createAccountAvatar(act, rec, 38, rec.activeSlot >= 0, false, alertDot);
            row.addView(avatar, LayoutHelper.createLinear(38, 38, Gravity.CENTER_VERTICAL));

            TextView nameTv = new TextView(act);
            nameTv.setText(rec.getEffectiveTitle());
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
            nameTv.setTypeface(rec.activeSlot == curSlot ? AndroidUtilities.bold() : Typeface.DEFAULT);
            nameTv.setTextColor(textPrimary());
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            nameLp.leftMargin = AndroidUtilities.dp(14);
            nameLp.rightMargin = AndroidUtilities.dp(8);
            row.addView(nameTv, nameLp);

            // Right unread / slot / idle pill (blue for live active unread, soft gray for cached sleeping unread)
            String badgeText;
            int badgeBgCol;
            int badgeTxtCol;
            if (rec.activeSlot >= 0) {
                int unread = AuraVaultManager.getActiveSlotUnreadCount(rec.activeSlot);
                if (unread > 0) {
                    badgeText = String.valueOf(unread);
                    badgeBgCol = accentBlue();
                    badgeTxtCol = Color.WHITE;
                } else {
                    badgeText = rec.activeSlot == curSlot ? "Current" : ("Slot " + (rec.activeSlot + 1));
                    badgeBgCol = softGreenBg();
                    badgeTxtCol = softGreenText();
                }
            } else if (health != null && !health.sessionValid) {
                badgeText = "Alert";
                badgeBgCol = softRedBg();
                badgeTxtCol = softRedText();
            } else if (health != null && health.idleDays >= warnDays) {
                badgeText = health.idleDays + "d idle";
                badgeBgCol = softAmberBg();
                badgeTxtCol = softAmberText();
            } else if (rec.lastUnreadCount > 0) {
                badgeText = String.valueOf(rec.lastUnreadCount);
                badgeBgCol = softGrayBg();
                badgeTxtCol = softGrayText();
            } else if (!TextUtils.isEmpty(rec.group) && !"General".equalsIgnoreCase(rec.group)) {
                badgeText = rec.group;
                badgeBgCol = softBlueBg();
                badgeTxtCol = softBlueText();
            } else {
                badgeText = "Sleep";
                badgeBgCol = softGrayBg();
                badgeTxtCol = softGrayText();
            }

            TextView badgeTv = new TextView(act);
            badgeTv.setText(badgeText);
            badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            badgeTv.setTypeface(AndroidUtilities.bold());
            badgeTv.setTextColor(badgeTxtCol);
            badgeTv.setSingleLine(true);
            badgeTv.setEllipsize(TextUtils.TruncateAt.END);
            badgeTv.setMaxWidth(AndroidUtilities.dp(92));
            GradientDrawable bBg = new GradientDrawable();
            bBg.setColor(badgeBgCol);
            bBg.setCornerRadius(AndroidUtilities.dp(11));
            badgeTv.setBackground(bBg);
            badgeTv.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(3), AndroidUtilities.dp(8), AndroidUtilities.dp(3));
            row.addView(badgeTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

            TextView chev = new TextView(act);
            chev.setText("\u203A");
            chev.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
            chev.setTextColor(textSecondary());
            LinearLayout.LayoutParams cLp = LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL);
            cLp.leftMargin = AndroidUtilities.dp(6);
            row.addView(chev, cLp);

            card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        // Divider before "All Accounts · Vault"
        View div = new View(act);
        div.setBackgroundColor(dividerCol());
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(LayoutHelper.MATCH_PARENT, 1);
        divLp.leftMargin = AndroidUtilities.dp(66);
        divLp.rightMargin = AndroidUtilities.dp(14);
        divLp.topMargin = AndroidUtilities.dp(2);
        divLp.bottomMargin = AndroidUtilities.dp(2);
        card.addView(div, divLp);

        // "All Accounts · Vault" row
        LinearLayout allRow = new LinearLayout(act);
        allRow.setOrientation(LinearLayout.HORIZONTAL);
        allRow.setGravity(Gravity.CENTER_VERTICAL);
        allRow.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
        allRow.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));
        allRow.setClickable(true);
        allRow.setFocusable(true);
        allRow.setOnClickListener(v -> {
            if (onOpenVault != null) onOpenVault.run();
        });

        FrameLayout vIconBox = new FrameLayout(act);
        GradientDrawable vBg = new GradientDrawable();
        vBg.setShape(GradientDrawable.OVAL);
        vBg.setColor(softBlueBg());
        vIconBox.setBackground(vBg);
        ImageView vIv = new ImageView(act);
        vIv.setImageResource(R.drawable.aura_ic_vault);
        vIv.setColorFilter(accentBlue());
        vIconBox.addView(vIv, LayoutHelper.createFrame(20, 20, Gravity.CENTER));
        allRow.addView(vIconBox, LayoutHelper.createLinear(38, 38, Gravity.CENTER_VERTICAL));

        TextView allTv = new TextView(act);
        allTv.setText("All Accounts · Vault");
        allTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        allTv.setTextColor(textPrimary());
        allTv.setSingleLine(true);
        allTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        allLp.leftMargin = AndroidUtilities.dp(14);
        allLp.rightMargin = AndroidUtilities.dp(8);
        allRow.addView(allTv, allLp);

        if (attentionCount > 0) {
            TextView warnPill = new TextView(act);
            warnPill.setText(attentionCount + "!");
            warnPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            warnPill.setTypeface(AndroidUtilities.bold());
            warnPill.setTextColor(softAmberText());
            GradientDrawable wBg = new GradientDrawable();
            wBg.setColor(softAmberBg());
            wBg.setCornerRadius(AndroidUtilities.dp(10));
            warnPill.setBackground(wBg);
            warnPill.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(3), AndroidUtilities.dp(7), AndroidUtilities.dp(3));
            LinearLayout.LayoutParams wLp = LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL);
            wLp.rightMargin = AndroidUtilities.dp(5);
            allRow.addView(warnPill, wLp);
        }

        TextView cntPill = new TextView(act);
        cntPill.setText(all.size() + " total");
        cntPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        cntPill.setTypeface(AndroidUtilities.bold());
        cntPill.setTextColor(softBlueText());
        GradientDrawable cntBg = new GradientDrawable();
        cntBg.setColor(softBlueBg());
        cntBg.setCornerRadius(AndroidUtilities.dp(11));
        cntPill.setBackground(cntBg);
        cntPill.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(3), AndroidUtilities.dp(8), AndroidUtilities.dp(3));
        allRow.addView(cntPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        TextView allChev = new TextView(act);
        allChev.setText("\u203A");
        allChev.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        allChev.setTextColor(textSecondary());
        LinearLayout.LayoutParams acLp = LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL);
        acLp.leftMargin = AndroidUtilities.dp(6);
        allRow.addView(allChev, acLp);
        card.addView(allRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // "+ Add Account" row
        LinearLayout addRow = new LinearLayout(act);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        addRow.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        addRow.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));
        addRow.setClickable(true);
        addRow.setFocusable(true);
        addRow.setOnClickListener(v -> {
            if (onAddAccount != null) onAddAccount.run();
        });

        FrameLayout plusCircle = new FrameLayout(act);
        GradientDrawable plusRing = new GradientDrawable();
        plusRing.setShape(GradientDrawable.OVAL);
        plusRing.setColor(Color.TRANSPARENT);
        plusRing.setStroke(AndroidUtilities.dp(1.6f), accentBlue());
        plusCircle.setBackground(plusRing);
        ImageView plusIv = new ImageView(act);
        plusIv.setImageResource(R.drawable.msg_add);
        plusIv.setColorFilter(accentBlue());
        plusCircle.addView(plusIv, LayoutHelper.createFrame(18, 18, Gravity.CENTER));
        FrameLayout plusWrap = new FrameLayout(act);
        plusWrap.addView(plusCircle, LayoutHelper.createFrame(26, 26, Gravity.CENTER));
        addRow.addView(plusWrap, LayoutHelper.createLinear(38, 30, Gravity.CENTER_VERTICAL));

        TextView addTv = new TextView(act);
        addTv.setText("Add Account");
        addTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        addTv.setTextColor(accentBlue());
        addTv.setSingleLine(true);
        addTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        addLp.leftMargin = AndroidUtilities.dp(14);
        addLp.rightMargin = AndroidUtilities.dp(8);
        addRow.addView(addTv, addLp);
        card.addView(addRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        outer.addView(card, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return outer;
    }

    public static ThreadFactory daemonFactory(final String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    private static final ExecutorService VAULT_SYNC_EXEC = Executors.newSingleThreadExecutor(daemonFactory("AuraVaultSync"));
    private static volatile long lastVaultSyncMs = 0L;

    private static void scheduleThrottledVaultSync(Context ctx) {
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        if (now - lastVaultSyncMs < 5000L) return;
        lastVaultSyncMs = now;
        final Context app = ctx.getApplicationContext();
        VAULT_SYNC_EXEC.execute(() -> {
            try {
                AuraVaultManager.syncActiveSlotsFromLive(app);
            } catch (Throwable ignore) {
            }
        });
    }

    // ---- Floating Telegraph Quick Account Switcher Sheet ----
    public static void showQuickAccountSwitcherSheet(Activity act, Runnable onOpenVault) {
        if (act == null || act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) return;
        scheduleThrottledVaultSync(act);
        final List<AuraVaultManager.AccountRecord> all = AuraVaultManager.loadAccounts(act);
        final int curSlot = UserConfig.selectedAccount;
        final String dayKey = AuraVaultManager.getCurrentDayKey(act);
        Collections.sort(all, (a, b) -> {
            boolean aAct = a.activeSlot >= 0;
            boolean bAct = b.activeSlot >= 0;
            if (aAct != bAct) return aAct ? -1 : 1;
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            return Long.compare(b.lastUsedMs, a.lastUsedMs);
        });

        SheetRootLayout container = createBottomSheetRoot(act,
                "Quick Account Switcher",
                all.size() + " accounts in vault · instant swap");

        EditText search = createStyledInput(act, "Search " + all.size() + " accounts...", "", false);
        LinearLayout.LayoutParams sLp = LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT);
        sLp.topMargin = AndroidUtilities.dp(6);
        container.addView(search, sLp);

        ScrollView scroll = new ScrollView(act);
        LinearLayout listCol = new LinearLayout(act);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        scroll.addView(listCol, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        int displayH = act.getResources().getDisplayMetrics().heightPixels;
        int maxScrollH = Math.min(AndroidUtilities.dp(320), (int) (displayH * 0.44f));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, maxScrollH);
        scLp.topMargin = AndroidUtilities.dp(8);
        container.addView(scroll, scLp);
        container.setFlexChild(scroll, maxScrollH);

        final BottomSheet dialog = new BottomSheet.Builder(act, true)
                .setApplyTopPadding(false)
                .setApplyBottomPadding(false)
                .setCustomView(container)
                .create();
        configureScrollableSheet(dialog, scroll, true);

        // Bottom sheet footer buttons
        LinearLayout footer = new LinearLayout(act);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(4));

        final AuraVaultManager.AccountRecord nextUndone = AuraVaultManager.pickNextUndoneAccount(act, "All");
        if (nextUndone != null && all.size() > 1 && nextUndone.activeSlot != curSlot) {
            TextView nextBtn = new TextView(act);
            nextBtn.setText("Next Undone \u203A");
            nextBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            nextBtn.setTypeface(AndroidUtilities.bold());
            nextBtn.setTextColor(softGreenText());
            nextBtn.setGravity(Gravity.CENTER);
            nextBtn.setBackground(makeRippleRoundedDrawable(softGreenBg(), 0, 12));
            nextBtn.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
            nextBtn.setOnClickListener(v -> {
                dialog.dismiss();
                if (nextUndone.activeSlot >= 0) {
                    if (LaunchActivity.instance != null) {
                        LaunchActivity.instance.switchToAccount(nextUndone.activeSlot, true);
                    }
                } else {
                    AuraVaultManager.requestActivateAccount(act, nextUndone.id, AuraVaultManager.pickTargetSlot(act));
                }
            });
            LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            nLp.rightMargin = AndroidUtilities.dp(8);
            footer.addView(nextBtn, nLp);
        }

        TextView openBtn = new TextView(act);
        openBtn.setText("Open Account Vault");
        openBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        openBtn.setTypeface(AndroidUtilities.bold());
        openBtn.setTextColor(Color.WHITE);
        openBtn.setGravity(Gravity.CENTER);
        openBtn.setBackground(makeRippleRoundedDrawable(accentBlue(), 0, 12));
        openBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
        openBtn.setOnClickListener(v -> {
            dialog.dismiss();
            if (onOpenVault != null) onOpenVault.run();
        });
        footer.addView(openBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        container.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final Runnable[] renderRows = new Runnable[1];
        renderRows[0] = () -> {
            listCol.removeAllViews();
            String q = search.getText() != null ? search.getText().toString().trim().toLowerCase(Locale.US) : "";
            int shown = 0;
            int matched = 0;
            for (final AuraVaultManager.AccountRecord rec : all) {
                if (!q.isEmpty()) {
                    String hay = (nonNull(rec.getEffectiveTitle()) + " " + nonNull(rec.username) + " "
                            + nonNull(rec.phone) + " " + nonNull(rec.group) + " " + nonNull(rec.note)).toLowerCase(Locale.US);
                    if (!hay.contains(q)) continue;
                }
                matched++;
                if (shown >= 50) continue;
                shown++;

                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(7), AndroidUtilities.dp(8), AndroidUtilities.dp(7));
                row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));
                row.addView(createAccountAvatar(act, rec, 36, rec.activeSlot >= 0, rec.pinned, 0),
                        LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL));

                LinearLayout txt = new LinearLayout(act);
                txt.setOrientation(LinearLayout.VERTICAL);
                TextView t1 = new TextView(act);
                t1.setText(rec.getEffectiveTitle());
                t1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
                t1.setTypeface(rec.activeSlot == curSlot ? AndroidUtilities.bold() : Typeface.DEFAULT);
                t1.setTextColor(textPrimary());
                t1.setSingleLine(true);
                t1.setEllipsize(TextUtils.TruncateAt.END);
                txt.addView(t1);

                TextView t2 = new TextView(act);
                String meta = (rec.activeSlot >= 0 ? ("Slot " + (rec.activeSlot + 1)) : rec.group)
                        + (dayKey.equals(rec.dailyDoneKey) ? " · Done" : "");
                t2.setText(meta);
                t2.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                t2.setTextColor(textSecondary());
                t2.setSingleLine(true);
                t2.setEllipsize(TextUtils.TruncateAt.END);
                txt.addView(t2);

                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                tLp.leftMargin = AndroidUtilities.dp(10);
                tLp.rightMargin = AndroidUtilities.dp(8);
                row.addView(txt, tLp);

                TextView go = new TextView(act);
                go.setText(rec.activeSlot == curSlot ? "Current" : (rec.activeSlot >= 0 ? "Switch" : "Wake"));
                go.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                go.setTypeface(AndroidUtilities.bold());
                go.setTextColor(rec.activeSlot >= 0 ? softGreenText() : softBlueText());
                go.setBackground(makeRoundedDrawable(rec.activeSlot >= 0 ? softGreenBg() : softBlueBg(), 0, 10));
                go.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4));
                row.addView(go);

                row.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (rec.activeSlot >= 0) {
                        if (rec.activeSlot != UserConfig.selectedAccount && LaunchActivity.instance != null) {
                            LaunchActivity.instance.switchToAccount(rec.activeSlot, true);
                        }
                    } else {
                        AuraVaultManager.requestActivateAccount(act, rec.id, AuraVaultManager.pickTargetSlot(act));
                    }
                });
                listCol.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            }
            if (shown == 0) {
                TextView empty = new TextView(act);
                empty.setText("No matching accounts");
                empty.setTextColor(textSecondary());
                empty.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(20), AndroidUtilities.dp(12), AndroidUtilities.dp(20));
                empty.setGravity(Gravity.CENTER);
                listCol.addView(empty);
            } else if (matched > shown) {
                TextView more = new TextView(act);
                more.setText("Showing " + shown + " of " + matched + " \u2014 type to filter");
                more.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                more.setTextColor(textSecondary());
                more.setGravity(Gravity.CENTER);
                more.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
                listCol.addView(more);
            }
        };

        renderRows[0].run();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                search.removeCallbacks(renderRows[0]);
                search.postDelayed(renderRows[0], 120);
            }
        });
        dialog.setOnDismissListener(d -> search.removeCallbacks(renderRows[0]));
        dialog.show();
    }

    // ---- Shared Inputs & Hero Cards ----
    public static EditText createStyledInput(Context ctx, String hint, String value, boolean multiline) {
        EditText et = new EditText(ctx) {
            @Override
            public void setInputType(int type) {
                super.setInputType(type);
                setTypeface(Typeface.DEFAULT);
            }
        };
        et.setHint(hint);
        if (value != null) {
            et.setText(value);
        }
        et.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        et.setTextColor(textPrimary());
        et.setHintTextColor(textSecondary());
        et.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));

        boolean dark = isDarkSurface();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(surfaceAltBg());
        bg.setCornerRadius(AndroidUtilities.dp(14));
        bg.setStroke(AndroidUtilities.dp(1), dark ? 0x26FFFFFF : 0x1A000000);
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

    public static View createLoginShortcutsCard(Context ctx, Runnable onCloudClick, Runnable onRemoteClick) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(makeRoundedDrawable(cardBg(), cardBorder(), 16));
        card.setElevation(AndroidUtilities.dp(2));
        card.setClipToOutline(true);

        card.addView(buildCompactLoginTile(
                ctx, R.drawable.aura_ic_cloud,
                IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom,
                "Aura Cloud", onCloudClick
        ), new LinearLayout.LayoutParams(0, AndroidUtilities.dp(48), 1f));

        View divider = new View(ctx);
        divider.setBackgroundColor(dividerCol());
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(1, AndroidUtilities.dp(24));
        divider.setLayoutParams(divLp);
        card.addView(divider);

        card.addView(buildCompactLoginTile(
                ctx, R.drawable.aura_ic_remote,
                IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom,
                "Remote AI", onRemoteClick
        ), new LinearLayout.LayoutParams(0, AndroidUtilities.dp(48), 1f));

        return card;
    }

    private static View buildCompactLoginTile(Context ctx, int iconRes, int topColor, int bottomColor,
                                              String label, Runnable onClick) {
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(AndroidUtilities.dp(5), AndroidUtilities.dp(6), AndroidUtilities.dp(5), AndroidUtilities.dp(6));
        tile.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });

        FrameLayout badge = new FrameLayout(ctx);
        GradientDrawable badgeBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{topColor, bottomColor}
        );
        badgeBg.setCornerRadius(AndroidUtilities.dp(7));
        badge.setBackground(badgeBg);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(Color.WHITE);
        badge.addView(iv, LayoutHelper.createFrame(14, 14, Gravity.CENTER));
        tile.addView(badge, LayoutHelper.createLinear(24, 24, Gravity.CENTER_VERTICAL));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.2f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(textPrimary());
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL);
        lp.leftMargin = AndroidUtilities.dp(6);
        tile.addView(tv, lp);

        return tile;
    }

    public static View createStatusHeroCard(Context ctx, int iconRes, int badgeStartColor, int badgeEndColor,
                                            String title, String statusPillText, int pillBgColor, int pillTextColor, String subtitle) {
        FrameLayout outer = new FrameLayout(ctx);
        outer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(8));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(makeRoundedDrawable(cardBg(), 0, 16));
        card.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));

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
        titleTv.setTextColor(textPrimary());
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (!TextUtils.isEmpty(statusPillText)) {
            TextView pill = new TextView(ctx);
            pill.setText(statusPillText);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            pill.setTypeface(AndroidUtilities.bold());
            pill.setTextColor(pillTextColor);
            pill.setSingleLine(true);
            pill.setEllipsize(TextUtils.TruncateAt.END);
            pill.setMaxWidth(AndroidUtilities.dp(120));
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setColor(pillBgColor);
            pillBg.setCornerRadius(AndroidUtilities.dp(11));
            pill.setBackground(pillBg);
            pill.setPadding(AndroidUtilities.dp(9), AndroidUtilities.dp(3.5f), AndroidUtilities.dp(9), AndroidUtilities.dp(3.5f));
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
            subTv.setTextColor(textSecondary());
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

    private static String nonNull(String s) {
        return s != null ? s : "";
    }
}
