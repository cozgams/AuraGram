package org.auragram;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AuraGram v40.1 Opt-In Android Phone Agent (Official AccessibilityService API).
 *
 * Features:
 *  - Strictly opt-in (requires BOTH Android Accessibility permission AND explicit toggle in AuraGram).
 *  - Cross-app floating TYPE_ACCESSIBILITY_OVERLAY Approve/Deny banner (works over ANY foreground app!).
 *  - Zero AccessibilityNodeInfo leaks (recycles every non-returned child/parent/list node).
 *  - Always redacts password inputs and respects Android FLAG_SECURE boundaries.
 */
public class AuraAccessibilityService extends AccessibilityService {

    private static final String PREFS = "auragram_phone_agent";
    private static final String KEY_ENABLED = "phone_agent_enabled";
    private static final String KEY_SAFETY_MODE = "phone_safety_mode";

    public static final int SAFETY_CONFIRM_SENSITIVE = 0;
    public static final int SAFETY_ASK_EVERY_TAP = 1;
    public static final int SAFETY_TRUSTED_AUTO = 2;

    public static final String[] SAFETY_LABELS = new String[]{
            "Confirm Sensitive Screens",
            "Ask Before Every Tap",
            "Auto (Trusted Flows)"
    };

    public static final String[] SAFETY_SHORT_LABELS = new String[]{
            "Sensitive",
            "Every Tap",
            "Auto"
    };

    private static volatile AuraAccessibilityService INSTANCE;
    private static volatile String LAST_PACKAGE = "";
    private static final Object LOG_LOCK = new Object();
    private static final List<String> ACTION_LOG = new ArrayList<>();

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isServiceConnected() {
        return INSTANCE != null;
    }

    public static boolean isUserEnabled(Context ctx) {
        return ctx != null && prefs(ctx).getBoolean(KEY_ENABLED, false);
    }

    public static void setUserEnabled(Context ctx, boolean enabled) {
        if (ctx != null) prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public static int getSafetyMode(Context ctx) {
        if (ctx == null) return SAFETY_CONFIRM_SENSITIVE;
        int m = prefs(ctx).getInt(KEY_SAFETY_MODE, SAFETY_CONFIRM_SENSITIVE);
        return (m >= 0 && m < SAFETY_LABELS.length) ? m : SAFETY_CONFIRM_SENSITIVE;
    }

    public static void setSafetyMode(Context ctx, int mode) {
        if (ctx != null) {
            int clamped = (mode >= 0 && mode < SAFETY_LABELS.length) ? mode : SAFETY_CONFIRM_SENSITIVE;
            prefs(ctx).edit().putInt(KEY_SAFETY_MODE, clamped).apply();
        }
    }

    public static boolean isReady(Context ctx) {
        return isServiceConnected() && isUserEnabled(ctx);
    }

    public static String getStatusSummary(Context ctx) {
        if (!isServiceConnected()) return "Setup";
        if (!isUserEnabled(ctx)) return "Paused";
        return "Active";
    }

    public static String getActivePackageName() {
        AuraAccessibilityService svc = INSTANCE;
        if (svc != null) {
            AccessibilityNodeInfo r = null;
            try {
                r = svc.getRootInActiveWindow();
                if (r != null) {
                    CharSequence p = r.getPackageName();
                    if (p != null && p.length() > 0) return p.toString();
                }
            } catch (Throwable ignore) {
            } finally {
                safeRecycle(r);
            }
        }
        return LAST_PACKAGE;
    }

    public static List<String> getActionLog() {
        synchronized (LOG_LOCK) {
            return new ArrayList<>(ACTION_LOG);
        }
    }

    public static void clearActionLog() {
        synchronized (LOG_LOCK) {
            ACTION_LOG.clear();
        }
    }

    private static void logAction(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (LOG_LOCK) {
            ACTION_LOG.add(0, "[" + ts + "] " + msg);
            while (ACTION_LOG.size() > 60) ACTION_LOG.remove(ACTION_LOG.size() - 1);
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        INSTANCE = this;
        logAction("Accessibility service connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getPackageName() != null) {
            LAST_PACKAGE = event.getPackageName().toString();
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        if (INSTANCE == this) INSTANCE = null;
        CountDownLatch activeLatch = ACTIVE_APPROVAL_LATCH;
        if (activeLatch != null) activeLatch.countDown();
        logAction("Accessibility service disconnected");
        super.onDestroy();
    }

    // ---- Guardrail & Cross-App Floating Overlay Approval ----

    private static String checkReadyError(Context ctx) {
        if (!isServiceConnected()) {
            return "ERROR: Android Accessibility permission not granted. Open Aura AI Settings -> Phone Control -> Accessibility.";
        }
        if (!isUserEnabled(ctx)) {
            return "ERROR: Phone Agent is toggled OFF in AuraGram. Enable it in Aura AI Settings -> Phone Control.";
        }
        return null;
    }

    private static boolean isSensitiveContext(String pkg, String targetText, String screenText) {
        String p = pkg != null ? pkg.toLowerCase(Locale.US) : "";
        String t = targetText != null ? targetText.toLowerCase(Locale.US) : "";
        String s = screenText != null ? screenText.toLowerCase(Locale.US) : "";

        if (p.contains("packageinstaller") || p.contains("permissioncontroller")
                || p.contains("com.android.settings") || p.contains("com.google.android.gms")
                || p.contains("com.android.vending") || p.contains("com.android.systemui")
                || p.contains("samsung.android.settings") || p.contains("miui.securitycenter")
                || p.contains("auragram")
                || p.contains("wallet") || p.contains("bank") || p.contains("pay")) {
            return true;
        }
        try {
            AuraAccessibilityService inst = INSTANCE;
            if (inst != null && !p.isEmpty() && p.equals(inst.getPackageName().toLowerCase(Locale.US))) {
                return true;
            }
        } catch (Throwable ignore) {
        }
        String combined = t + " " + s;
        String[] triggers = new String[]{
                "2-step", "verification", "verify it's you", "yes, it's me", "trying to sign in",
                "tap the number", "confirm purchase", "authorize payment", "uninstall",
                "delete account", "grant permission", "allow restricted", "accessibility", "[redacted]"
        };
        for (String kw : triggers) {
            if (combined.contains(kw)) return true;
        }
        return false;
    }

    private static boolean hasSensitiveNode(AccessibilityNodeInfo node, int[] budget) {
        if (node == null || budget[0] <= 0) return false;
        budget[0]--;
        if (node.isPassword()) return true;
        String t = ((node.getText() != null ? node.getText().toString() : "")
                + " " + (node.getContentDescription() != null ? node.getContentDescription().toString() : "")).toLowerCase(Locale.US);
        if (!t.trim().isEmpty() && isSensitiveContext("", "", t)) return true;
        int n = node.getChildCount();
        for (int i = 0; i < n && budget[0] > 0; i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            try {
                if (hasSensitiveNode(c, budget)) return true;
            } finally {
                safeRecycle(c);
            }
        }
        return false;
    }

    private static String sampleScreenTextQuiet(AccessibilityNodeInfo root) {
        if (root == null) return "";
        StringBuilder sb = new StringBuilder();
        int[] count = new int[]{0};
        walkNode(root, sb, count, 80);
        return sb.toString();
    }

    /**
     * Renders a floating Approve / Deny pill directly over ANY foreground Android app
     * using official WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY (API 22+, zero extra permissions).
     */
    private static final Object APPROVAL_LOCK = new Object();
    private static volatile CountDownLatch ACTIVE_APPROVAL_LATCH = null;

    private static boolean requestUserApprovalSync(AuraAccessibilityService svc, String actionDesc) {
        if (svc == null || Build.VERSION.SDK_INT < 22) return false;
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false;
        final WindowManager wm = (WindowManager) svc.getSystemService(WINDOW_SERVICE);
        if (wm == null) return false;
        synchronized (APPROVAL_LOCK) {

        final AtomicBoolean approved = new AtomicBoolean(false);
        final CountDownLatch latch = new CountDownLatch(1);
        ACTIVE_APPROVAL_LATCH = latch;
        final View[] bannerRef = new View[1];

        Runnable removeBanner = () -> {
            View v = bannerRef[0];
            bannerRef[0] = null;
            if (v != null) {
                try {
                    wm.removeViewImmediate(v);
                } catch (Throwable ignore) {
                }
            }
        };

        AndroidUtilities.runOnUIThread(() -> {
            try {
                boolean dark = false;
                int okBg = 0xFF2481CC;
                try {
                    dark = AuraUiHelper.isDarkSurface();
                    okBg = AuraUiHelper.accentBlue();
                } catch (Throwable ignore) {
                }
                int cardBg = dark ? 0xF81E242E : 0xF8FFFFFF;
                int borderCol = dark ? 0x44FFFFFF : 0x33000000;
                int titleCol = dark ? 0xFFF1F5F9 : 0xFF0F172A;
                int bodyCol = dark ? 0xFF94A3B8 : 0xFF475569;
                int denyBg = dark ? 0xFF3F1D1D : 0xFFFEE2E2;
                int denyTxt = dark ? 0xFFFCA5A5 : 0xFFDC2626;

                LinearLayout card = new LinearLayout(svc);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));
                card.setBackground(AuraUiHelper.makeRoundedDrawable(cardBg, borderCol, 20));
                if (Build.VERSION.SDK_INT >= 21) card.setElevation(AndroidUtilities.dp(10));

                TextView title = new TextView(svc);
                title.setText("Approve Aura AI Phone Action?");
                title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f);
                title.setTypeface(AndroidUtilities.bold());
                title.setTextColor(titleCol);
                card.addView(title);

                TextView body = new TextView(svc);
                body.setText(actionDesc);
                body.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
                body.setTextColor(bodyCol);
                body.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(12));
                card.addView(body);

                LinearLayout row = new LinearLayout(svc);
                row.setOrientation(LinearLayout.HORIZONTAL);

                TextView denyBtn = new TextView(svc);
                denyBtn.setText("Deny");
                denyBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                denyBtn.setTypeface(AndroidUtilities.bold());
                denyBtn.setTextColor(denyTxt);
                denyBtn.setGravity(Gravity.CENTER);
                denyBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
                denyBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(denyBg, 0, 14));
                denyBtn.setOnClickListener(v -> {
                    approved.set(false);
                    removeBanner.run();
                    latch.countDown();
                });

                TextView okBtn = new TextView(svc);
                okBtn.setText("Approve");
                okBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
                okBtn.setTypeface(AndroidUtilities.bold());
                okBtn.setTextColor(Color.WHITE);
                okBtn.setGravity(Gravity.CENTER);
                okBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));
                okBtn.setBackground(AuraUiHelper.makeRippleRoundedDrawable(okBg, 0, 14));
                okBtn.setOnClickListener(v -> {
                    approved.set(true);
                    removeBanner.run();
                    latch.countDown();
                });

                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                dlp.rightMargin = AndroidUtilities.dp(8);
                row.addView(denyBtn, dlp);
                row.addView(okBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                card.addView(row);

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT
                );
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = Math.max(AndroidUtilities.statusBarHeight, AndroidUtilities.dp(24)) + AndroidUtilities.dp(10);
                lp.horizontalMargin = 0.04f;
                bannerRef[0] = card;
                wm.addView(card, lp);
            } catch (Throwable t) {
                latch.countDown();
            }
        });

        try {
            latch.await(25, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (ACTIVE_APPROVAL_LATCH == latch) ACTIVE_APPROVAL_LATCH = null;
            AndroidUtilities.runOnUIThread(removeBanner);
        }
        return approved.get();
        }
    }

    // ---- Official Accessibility Tools (Zero Node Leaks) ----

    public static String dumpUiTree(Context ctx, int maxNodes) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        AccessibilityNodeInfo root = svc != null ? svc.getRootInActiveWindow() : null;
        if (root == null) {
            return "ERROR: Active window content unavailable (may be a FLAG_SECURE protected screen or lock screen).";
        }
        try {
            int limit = Math.max(10, Math.min(80, maxNodes > 0 ? maxNodes : 45));
            StringBuilder sb = new StringBuilder();
            CharSequence pkg = root.getPackageName();
            sb.append("Active App: ").append(pkg != null ? pkg : LAST_PACKAGE).append('\n');
            int[] count = new int[]{0};
            walkNode(root, sb, count, limit);
            logAction("phone_ui_tree (" + count[0] + " nodes)");
            return sb.toString().trim();
        } finally {
            safeRecycle(root);
        }
    }

    private static void walkNode(AccessibilityNodeInfo node, StringBuilder sb, int[] count, int limit) {
        if (node == null || count[0] >= limit) return;
        String text = node.isPassword() ? "[REDACTED]" : (node.getText() != null ? node.getText().toString().trim() : "");
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        boolean interesting = !TextUtils.isEmpty(text) || !TextUtils.isEmpty(desc) || node.isClickable() || node.isEditable();
        if (interesting) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() > 2 && r.height() > 2) {
                count[0]++;
                String cls = node.getClassName() != null ? node.getClassName().toString() : "";
                int dot = cls.lastIndexOf('.');
                if (dot >= 0) cls = cls.substring(dot + 1);
                String lbl = !TextUtils.isEmpty(text) ? text : desc;
                if (lbl.length() > 70) lbl = lbl.substring(0, 69) + "\u2026";
                sb.append('[').append(count[0]).append("] ").append(cls);
                if (!TextUtils.isEmpty(lbl)) sb.append(" \"").append(lbl.replace('\n', ' ')).append('"');
                if (node.isClickable()) sb.append(" [click]");
                if (node.isEditable()) sb.append(" [edit]");
                sb.append(" (").append(r.centerX()).append(',').append(r.centerY()).append(")\n");
            }
        }
        int n = node.getChildCount();
        for (int i = 0; i < n && count[0] < limit; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                try {
                    walkNode(child, sb, count, limit);
                } finally {
                    safeRecycle(child);
                }
            }
        }
    }

    public static String tap(Context ctx, String text, int x, int y) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        if (svc == null) return "ERROR: Service unavailable.";

        if (TextUtils.isEmpty(text)) {
            if (x < 0 || y < 0) {
                return "ERROR: Coordinates must be non-negative (x >= 0, y >= 0).";
            }
            if (x == 0 && y == 0) {
                return "ERROR: Provide either text or (x, y) coordinates for phone_tap.";
            }
        }
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        try {
            String pkg = (root != null && root.getPackageName() != null) ? root.getPackageName().toString() : LAST_PACKAGE;
            int safety = getSafetyMode(ctx);
            String desc = !TextUtils.isEmpty(text) ? ("Tap \"" + text + "\" in " + pkg) : ("Tap (" + x + ", " + y + ") in " + pkg);
            boolean needsConfirm = (safety == SAFETY_ASK_EVERY_TAP);
            if (!needsConfirm && safety == SAFETY_CONFIRM_SENSITIVE) {
                if (root == null || TextUtils.isEmpty(pkg)) {
                    needsConfirm = true;
                } else {
                    String sample = sampleScreenTextQuiet(root);
                    needsConfirm = hasSensitiveNode(root, new int[]{400}) || isSensitiveContext(pkg, text, sample);
                }
            }
            if (needsConfirm) {
                if (!requestUserApprovalSync(svc, desc)) {
                    logAction("DENIED: " + desc);
                    return "APPROVAL_REQUIRED_OR_DENIED: Sensitive screen action (" + desc + ") was not approved.";
                }
                try { Thread.sleep(120L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                // Re-fetch fresh node tree after approval overlay dismisses
                safeRecycle(root);
                root = svc.getRootInActiveWindow();
            }

            if (!TextUtils.isEmpty(text) && root != null) {
                AccessibilityNodeInfo match = findNodeByText(root, text.trim());
                if (match != null) {
                    try {
                        boolean clicked = clickNodeOrParent(match);
                        Rect bounds = new Rect();
                        match.getBoundsInScreen(bounds);
                        if (clicked) {
                            logAction("Tapped \"" + text + "\"");
                            return "Tapped \"" + text + "\" at (" + bounds.centerX() + "," + bounds.centerY() + ").";
                        }
                        if (bounds.centerX() > 0 && bounds.centerY() > 0) {
                            return dispatchTapGesture(svc, bounds.centerX(), bounds.centerY(), "Tapped \"" + text + "\" via gesture");
                        }
                    } finally {
                        if (match != root) safeRecycle(match);
                    }
                }
                if (x <= 0 && y <= 0) {
                    return "NOT_FOUND: No visible element matching \"" + text + "\". Call phone_ui_tree to inspect exact labels/coordinates.";
                }
            }
            if (x < 0 || y < 0) {
                return "ERROR: Coordinates must be non-negative (x >= 0, y >= 0).";
            }
            if (x > 0 || y > 0) {
                return dispatchTapGesture(svc, x, y, "Tapped (" + x + "," + y + ")");
            }
            return "ERROR: Provide either text or (x, y) coordinates for phone_tap.";
        } finally {
            safeRecycle(root);
        }
    }

    public static String typeText(Context ctx, String text, String targetLabel) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        AccessibilityNodeInfo root = svc != null ? svc.getRootInActiveWindow() : null;
        if (root == null) return "ERROR: Active window unavailable.";
        try {
            AccessibilityNodeInfo target = null;
            if (!TextUtils.isEmpty(targetLabel)) {
                target = findEditableByHintOrLabel(root, targetLabel.trim());
            }
            if (target == null) target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (target == null) target = findFirstEditable(root);
            if (target == null) return "NOT_FOUND: No editable input box found on screen.";

            try {
                String pkg = root.getPackageName() != null ? root.getPackageName().toString() : LAST_PACKAGE;
                int safety = getSafetyMode(ctx);
                boolean isPw = target.isPassword();
                boolean needsConfirm = (safety == SAFETY_ASK_EVERY_TAP)
                        || (isPw && safety != SAFETY_TRUSTED_AUTO)
                        || (safety == SAFETY_CONFIRM_SENSITIVE && (TextUtils.isEmpty(pkg)
                                || hasSensitiveNode(root, new int[]{400})
                                || isSensitiveContext(pkg, targetLabel, sampleScreenTextQuiet(root))));
                if (needsConfirm) {
                    String desc = isPw
                            ? ("Type into password field in " + pkg)
                            : ("Type into " + (TextUtils.isEmpty(targetLabel) ? "active field" : ("\"" + targetLabel + "\"")) + " in " + pkg);
                    if (!requestUserApprovalSync(svc, desc)) {
                        logAction("DENIED: " + desc);
                        return "APPROVAL_REQUIRED_OR_DENIED: Sensitive screen typing was not approved.";
                    }
                    try { Thread.sleep(120L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    // Recycle pre-overlay nodes and re-resolve fresh focus/target after approval overlay closes
                    if (target != root) safeRecycle(target);
                    target = null;
                    safeRecycle(root);
                    root = svc.getRootInActiveWindow();
                    if (root == null) return "ERROR: Active window unavailable after approval.";
                    if (!TextUtils.isEmpty(targetLabel)) {
                        target = findEditableByHintOrLabel(root, targetLabel.trim());
                    }
                    if (target == null) target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    if (target == null) target = findFirstEditable(root);
                    if (target == null) return "NOT_FOUND: Input field closed after approval.";
                }
                if (!target.isFocused()) {
                    target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                }
                Bundle args = new Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text != null ? text : "");
                boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                logAction(ok ? "Typed text (" + (text != null ? text.length() : 0) + " chars)" : "Type failed");
                return ok ? "Typed text into active input field." : "ERROR: Field rejected ACTION_SET_TEXT.";
            } finally {
                if (target != root) safeRecycle(target);
            }
        } finally {
            safeRecycle(root);
        }
    }

    public static String swipe(Context ctx, String direction, int x1, int y1, int x2, int y2, int durationMs) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        if (svc == null || Build.VERSION.SDK_INT < 24) return "ERROR: Gesture swipe requires Android 7+.";

        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int w = Math.max(360, dm.widthPixels);
        int h = Math.max(640, dm.heightPixels);
        if (x1 == 0 && y1 == 0 && x2 == 0 && y2 == 0) {
            String d = direction != null ? direction.trim().toLowerCase(Locale.US) : "up";
            if ("down".equals(d)) { x1 = w / 2; y1 = (int) (h * 0.30f); x2 = w / 2; y2 = (int) (h * 0.78f); }
            else if ("left".equals(d)) { x1 = (int) (w * 0.80f); y1 = h / 2; x2 = (int) (w * 0.20f); y2 = h / 2; }
            else if ("right".equals(d)) { x1 = (int) (w * 0.20f); y1 = h / 2; x2 = (int) (w * 0.80f); y2 = h / 2; }
            else { x1 = w / 2; y1 = (int) (h * 0.75f); x2 = w / 2; y2 = (int) (h * 0.28f); }
        }
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) {
            return "ERROR: Swipe coordinates must be non-negative.";
        }
        int safety = getSafetyMode(ctx);
        if (safety != SAFETY_TRUSTED_AUTO) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            String pkg;
            String sample;
            boolean sensNode;
            try {
                pkg = (root != null && root.getPackageName() != null) ? root.getPackageName().toString() : LAST_PACKAGE;
                sample = sampleScreenTextQuiet(root);
                sensNode = root != null && hasSensitiveNode(root, new int[]{400});
            } finally {
                safeRecycle(root);
            }
            if (safety == SAFETY_ASK_EVERY_TAP || root == null || TextUtils.isEmpty(pkg) || sensNode || isSensitiveContext(pkg, "swipe " + direction, sample)) {
                String desc = "Swipe (" + (direction != null ? direction : "custom") + ") in " + pkg;
                if (!requestUserApprovalSync(svc, desc)) {
                    logAction("DENIED: " + desc);
                    return "APPROVAL_REQUIRED_OR_DENIED: Swipe on sensitive screen was not approved.";
                }
                try { Thread.sleep(120L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            }
        }
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        int dur = Math.max(80, Math.min(1200, durationMs > 0 ? durationMs : 280));
        GestureDescription.Builder gb = new GestureDescription.Builder();
        gb.addStroke(new GestureDescription.StrokeDescription(path, 0, dur));
        boolean ok = dispatchGestureAndAwait(svc, gb.build(), dur + 1000L);
        logAction("Swipe (" + x1 + "," + y1 + ")->(" + x2 + "," + y2 + ")");
        return ok ? "Swiped (" + x1 + "," + y1 + ") -> (" + x2 + "," + y2 + ")." : "ERROR: Swipe gesture rejected or cancelled.";
    }

    public static String globalKey(Context ctx, String key) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        if (svc == null) return "ERROR: Service unavailable.";
        String k = key != null ? key.trim().toLowerCase(Locale.US) : "";
        int action;
        switch (k) {
            case "back": action = GLOBAL_ACTION_BACK; break;
            case "home": action = GLOBAL_ACTION_HOME; break;
            case "recents": case "overview": action = GLOBAL_ACTION_RECENTS; break;
            case "notifications": action = GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quick_settings": action = GLOBAL_ACTION_QUICK_SETTINGS; break;
            default:
                return "ERROR: Unsupported key '" + key + "'. Use: back, home, recents, notifications, quick_settings.";
        }
        int safety = getSafetyMode(ctx);
        if (safety == SAFETY_ASK_EVERY_TAP || (safety == SAFETY_CONFIRM_SENSITIVE && !"back".equals(k) && !"home".equals(k))) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            String pkg;
            String sample;
            boolean sensNode;
            try {
                pkg = (root != null && root.getPackageName() != null) ? root.getPackageName().toString() : LAST_PACKAGE;
                sample = sampleScreenTextQuiet(root);
                sensNode = root != null && hasSensitiveNode(root, new int[]{400});
            } finally {
                safeRecycle(root);
            }
            if (safety == SAFETY_ASK_EVERY_TAP || root == null || TextUtils.isEmpty(pkg) || sensNode || isSensitiveContext(pkg, "key " + k, sample)) {
                String desc = "Press system key '" + k + "' in " + pkg;
                if (!requestUserApprovalSync(svc, desc)) {
                    logAction("DENIED: " + desc);
                    return "APPROVAL_REQUIRED_OR_DENIED: System key was not approved.";
                }
                try { Thread.sleep(120L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            }
        }
        boolean ok = svc.performGlobalAction(action);
        logAction("Key: " + k);
        return ok ? "Pressed system key: " + k : "ERROR: System key failed.";
    }

    public static String openApp(Context ctx, String query) {
        if (TextUtils.isEmpty(query)) return "ERROR: app name or package ID is required.";
        Context appCtx = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (appCtx == null) return "ERROR: Context unavailable.";
        String readyErr = checkReadyError(appCtx);
        if (readyErr != null) {
            return readyErr;
        }
        AuraAccessibilityService svc = INSTANCE;
        if (svc == null) return "ERROR: Service unavailable.";
        PackageManager pm = appCtx.getPackageManager();
        String q = query.trim();

        String resolvedPkg = null;
        String resolvedName = q;
        Intent launch = pm.getLaunchIntentForPackage(q);
        if (launch != null) {
            resolvedPkg = q;
        } else {
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> apps = pm.queryIntentActivities(mainIntent, 0);
            String qLow = q.toLowerCase(Locale.US);
            ResolveInfo best = null;
            for (ResolveInfo ri : apps) {
                String lbl = ri.loadLabel(pm).toString().toLowerCase(Locale.US);
                String pkg = ri.activityInfo.packageName.toLowerCase(Locale.US);
                if (lbl.equals(qLow) || pkg.equals(qLow)) { best = ri; break; }
                if (best == null && (lbl.contains(qLow) || pkg.contains(qLow))) best = ri;
            }
            if (best == null) return "NOT_FOUND: No installed launchable app matching '" + query + "'.";
            resolvedPkg = best.activityInfo.packageName;
            resolvedName = best.loadLabel(pm).toString();
            launch = pm.getLaunchIntentForPackage(resolvedPkg);
            if (launch == null) return "ERROR: Cannot launch " + resolvedPkg;
        }

        int safety = getSafetyMode(appCtx);
        if (safety == SAFETY_ASK_EVERY_TAP || (safety == SAFETY_CONFIRM_SENSITIVE && isSensitiveContext(resolvedPkg, resolvedName, ""))) {
            String desc = "Open app " + resolvedName + " (" + resolvedPkg + ")";
            if (!requestUserApprovalSync(svc, desc)) {
                logAction("DENIED: " + desc);
                return "APPROVAL_REQUIRED_OR_DENIED: App launch was not approved.";
            }
        }
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            svc.startActivity(launch);
            logAction("Opened app: " + resolvedName);
            return "Launched " + resolvedName + " (" + resolvedPkg + ").";
        } catch (Throwable t) {
            return "ERROR: Could not launch " + resolvedName + " (" + resolvedPkg + ").";
        }
    }

    // ---- Leak-Free Node Search Helpers ----

    private static void safeRecycle(AccessibilityNodeInfo n) {
        if (n != null) {
            try {
                n.recycle();
            } catch (Throwable ignore) {
            }
        }
    }

    private static boolean dispatchGestureAndAwait(AuraAccessibilityService svc, GestureDescription gd) {
        return dispatchGestureAndAwait(svc, gd, 1800L);
    }

    private static boolean dispatchGestureAndAwait(AuraAccessibilityService svc, GestureDescription gd, long timeoutMs) {
        if (Build.VERSION.SDK_INT < 24 || svc == null || gd == null) return false;
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final boolean[] completed = new boolean[]{false};
        boolean dispatched = svc.dispatchGesture(gd, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                completed[0] = true;
                latch.countDown();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                completed[0] = false;
                latch.countDown();
            }
        }, null);
        if (!dispatched) return false;
        try {
            latch.await(Math.max(1800L, timeoutMs), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        return completed[0];
    }

    private static String dispatchTapGesture(AuraAccessibilityService svc, int x, int y, String okMsg) {
        if (Build.VERSION.SDK_INT < 24) return "ERROR: Coordinate tap requires Android 7+.";
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.Builder gb = new GestureDescription.Builder();
        gb.addStroke(new GestureDescription.StrokeDescription(p, 0, 60));
        boolean ok = dispatchGestureAndAwait(svc, gb.build(), 1800L);
        logAction(okMsg);
        return ok ? okMsg + "." : "ERROR: Tap gesture rejected or cancelled.";
    }

    private static boolean clickNodeOrParent(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isClickable()) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        AccessibilityNodeInfo cur = node.getParent();
        for (int depth = 0; depth < 4 && cur != null; depth++) {
            try {
                if (cur.isClickable()) {
                    boolean clicked = cur.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    safeRecycle(cur);
                    return clicked;
                }
                AccessibilityNodeInfo next = cur.getParent();
                safeRecycle(cur);
                cur = next;
            } catch (Throwable t) {
                safeRecycle(cur);
                return false;
            }
        }
        safeRecycle(cur);
        return false;
    }

    private static AccessibilityNodeInfo findNodeByText(AccessibilityNodeInfo root, String target) {
        String q = target.toLowerCase(Locale.US);
        List<AccessibilityNodeInfo> list = root.findAccessibilityNodeInfosByText(target);
        if (list != null && !list.isEmpty()) {
            AccessibilityNodeInfo chosen = null;
            int bestRank = -1;
            Rect r = new Rect();
            for (AccessibilityNodeInfo n : list) {
                String t = n.getText() != null ? n.getText().toString().trim().toLowerCase(Locale.US) : "";
                boolean exact = t.equals(q);
                boolean vis = n.isVisibleToUser();
                n.getBoundsInScreen(r);
                boolean onscreen = r.width() > 0 && r.height() > 0;
                int rank = (exact ? 4 : 0) + (vis ? 2 : 0) + (onscreen ? 1 : 0);
                if (rank > bestRank) {
                    bestRank = rank;
                    chosen = n;
                }
            }
            if (chosen != null && bestRank >= 3) {
                for (AccessibilityNodeInfo n : list) {
                    if (n != chosen && n != root) safeRecycle(n);
                }
                return chosen;
            }
            AccessibilityNodeInfo byDesc = findNodeByDescRecursive(root, q);
            if (byDesc != null) {
                for (AccessibilityNodeInfo n : list) {
                    if (n != byDesc && n != root) safeRecycle(n);
                }
                return byDesc;
            }
            if (chosen == null) chosen = list.get(0);
            for (AccessibilityNodeInfo n : list) {
                if (n != chosen && n != root) safeRecycle(n);
            }
            return chosen;
        }
        return findNodeByDescRecursive(root, q);
    }

    private static AccessibilityNodeInfo findNodeByDescRecursive(AccessibilityNodeInfo node, String q) {
        if (node == null) return null;
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.US) : "";
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        boolean visOnscreen = node.isVisibleToUser() && r.width() > 0 && r.height() > 0;
        if (!TextUtils.isEmpty(desc) && desc.contains(q) && visOnscreen) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo found = findNodeByDescRecursive(c, q);
            if (found != null) {
                if (found != c) safeRecycle(c);
                return found;
            }
            safeRecycle(c);
        }
        if (!TextUtils.isEmpty(desc) && desc.contains(q)) return node;
        return null;
    }

    private static AccessibilityNodeInfo findEditableByHintOrLabel(AccessibilityNodeInfo node, String q) {
        if (node == null) return null;
        if (node.isEditable()) {
            String t = (node.isPassword() ? "" : (node.getText() != null ? node.getText().toString() : ""))
                    + " " + (node.getContentDescription() != null ? node.getContentDescription().toString() : "");
            if (Build.VERSION.SDK_INT >= 26 && node.getHintText() != null) {
                t += " " + node.getHintText().toString();
            }
            if (t.toLowerCase(Locale.US).contains(q.toLowerCase(Locale.US))) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo found = findEditableByHintOrLabel(c, q);
            if (found != null) {
                if (found != c) safeRecycle(c);
                return found;
            }
            safeRecycle(c);
        }
        return null;
    }

    private static AccessibilityNodeInfo findFirstEditable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isEditable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo found = findFirstEditable(c);
            if (found != null) {
                if (found != c) safeRecycle(c);
                return found;
            }
            safeRecycle(c);
        }
        return null;
    }
}
