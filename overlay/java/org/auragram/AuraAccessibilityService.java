package org.auragram;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.LaunchActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AuraGram v40 Opt-In Android Phone Agent (Official AccessibilityService API).
 *
 * Strictly opt-in: requires BOTH Android Accessibility permission AND explicit toggle in AuraGram.
 * Always redacts password inputs, respects Android FLAG_SECURE boundaries, and prompts user
 * approval on sensitive screens (2FA/Sign-in/Permissions/Payments) in default Safety Mode.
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

    private static volatile AuraAccessibilityService INSTANCE;
    private static volatile String LAST_PACKAGE = "";
    private static final Object LOG_LOCK = new Object();
    private static final List<String> ACTION_LOG = new ArrayList<>();

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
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
        if (!isServiceConnected()) return "Setup needed";
        if (!isUserEnabled(ctx)) return "Paused";
        return "Active";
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
        logAction("Accessibility service disconnected");
        super.onDestroy();
    }

    // ---- Guardrail & Permission Check ----

    private static String checkReadyError(Context ctx) {
        if (!isServiceConnected()) {
            return "ERROR: Android Accessibility permission not granted. Open Aura AI Settings -> Android Phone Control -> Grant Accessibility Permission.";
        }
        if (!isUserEnabled(ctx)) {
            return "ERROR: Phone Agent is toggled OFF in AuraGram. Enable it in Aura AI Settings -> Android Phone Control.";
        }
        return null;
    }

    private static boolean isSensitiveContext(String pkg, String targetText, String screenText) {
        String p = pkg != null ? pkg.toLowerCase(Locale.US) : "";
        String t = targetText != null ? targetText.toLowerCase(Locale.US) : "";
        String s = screenText != null ? screenText.toLowerCase(Locale.US) : "";

        if (p.contains("packageinstaller") || p.contains("permissioncontroller")
                || p.contains("com.android.settings") || p.contains("com.google.android.gms")
                || p.contains("wallet") || p.contains("bank") || p.contains("pay")) {
            return true;
        }
        String combined = t + " " + s;
        String[] triggers = new String[]{
                "2-step", "verification", "verify it's you", "yes, it's me", "trying to sign in",
                "tap the number", "confirm purchase", "authorize payment", "uninstall",
                "delete account", "grant permission", "allow restricted", "accessibility"
        };
        for (String kw : triggers) {
            if (combined.contains(kw)) return true;
        }
        return false;
    }

    private static boolean requestUserApprovalSync(Context ctx, String actionDesc) {
        Activity act = LaunchActivity.instance;
        if (act == null || act.isFinishing()) {
            return false;
        }
        final AtomicBoolean approved = new AtomicBoolean(false);
        final CountDownLatch latch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                AlertDialog.Builder b = new AlertDialog.Builder(act);
                b.setTitle("Approve Phone Action?");
                b.setMessage("Aura AI requested a sensitive screen action:\n\n" + actionDesc + "\n\nApprove this tap?");
                b.setPositiveButton("Approve", (d, w) -> {
                    approved.set(true);
                    latch.countDown();
                });
                b.setNegativeButton("Deny", (d, w) -> {
                    approved.set(false);
                    latch.countDown();
                });
                b.setOnDismissListener(d -> latch.countDown());
                AlertDialog dlg = b.create();
                dlg.setCanceledOnTouchOutside(false);
                dlg.show();
            } catch (Throwable t) {
                latch.countDown();
            }
        });
        try {
            latch.await(25, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return approved.get();
    }

    // ---- Official Accessibility Tools ----

    public static String dumpUiTree(Context ctx, int maxNodes) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        AccessibilityNodeInfo root = svc != null ? svc.getRootInActiveWindow() : null;
        if (root == null) {
            return "ERROR: Active window content unavailable (may be a FLAG_SECURE protected screen or lock screen).";
        }
        int limit = Math.max(10, Math.min(80, maxNodes > 0 ? maxNodes : 45));
        StringBuilder sb = new StringBuilder();
        CharSequence pkg = root.getPackageName();
        sb.append("Active App: ").append(pkg != null ? pkg : LAST_PACKAGE).append('\n');
        int[] count = new int[]{0};
        walkNode(root, sb, count, limit);
        try {
            root.recycle();
        } catch (Throwable ignore) {
        }
        logAction("phone_ui_tree (" + count[0] + " nodes)");
        return sb.toString().trim();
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
                walkNode(child, sb, count, limit);
                try {
                    child.recycle();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    public static String tap(Context ctx, String text, int x, int y) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        if (svc == null) return "ERROR: Service unavailable.";

        String screenSample = dumpUiTree(ctx, 25);
        String pkg = LAST_PACKAGE;
        int safety = getSafetyMode(ctx);
        String desc = !TextUtils.isEmpty(text) ? ("Tap \"" + text + "\" in " + pkg) : ("Tap (" + x + ", " + y + ") in " + pkg);
        boolean needsConfirm = (safety == SAFETY_ASK_EVERY_TAP)
                || (safety == SAFETY_CONFIRM_SENSITIVE && isSensitiveContext(pkg, text, screenSample));
        if (needsConfirm) {
            if (!requestUserApprovalSync(ctx, desc)) {
                logAction("DENIED: " + desc);
                return "APPROVAL_REQUIRED_OR_DENIED: Sensitive screen action (" + desc + ") was not approved by user.";
            }
        }

        if (!TextUtils.isEmpty(text)) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root != null) {
                AccessibilityNodeInfo match = findNodeByText(root, text.trim());
                if (match != null) {
                    boolean clicked = clickNodeOrParent(match);
                    Rect bounds = new Rect();
                    match.getBoundsInScreen(bounds);
                    try {
                        match.recycle();
                        root.recycle();
                    } catch (Throwable ignore) {
                    }
                    if (clicked) {
                        logAction("Tapped \"" + text + "\"");
                        return "Tapped \"" + text + "\" at (" + bounds.centerX() + "," + bounds.centerY() + ").";
                    }
                    if (bounds.centerX() > 0 && bounds.centerY() > 0) {
                        return dispatchTapGesture(svc, bounds.centerX(), bounds.centerY(), "Tapped \"" + text + "\" via gesture");
                    }
                } else {
                    try {
                        root.recycle();
                    } catch (Throwable ignore) {
                    }
                }
                if (x <= 0 && y <= 0) {
                    return "NOT_FOUND: No visible element matching \"" + text + "\". Call phone_ui_tree to inspect exact labels/coordinates.";
                }
            }
        }
        if (x > 0 || y > 0) {
            return dispatchTapGesture(svc, x, y, "Tapped (" + x + "," + y + ")");
        }
        return "ERROR: Provide either text or (x, y) coordinates for phone_tap.";
    }

    public static String typeText(Context ctx, String text, String targetLabel) {
        String err = checkReadyError(ctx);
        if (err != null) return err;
        AuraAccessibilityService svc = INSTANCE;
        AccessibilityNodeInfo root = svc != null ? svc.getRootInActiveWindow() : null;
        if (root == null) return "ERROR: Active window unavailable.";
        AccessibilityNodeInfo target = null;
        if (!TextUtils.isEmpty(targetLabel)) {
            target = findEditableByHintOrLabel(root, targetLabel.trim());
        }
        if (target == null) {
            target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        }
        if (target == null) {
            target = findFirstEditable(root);
        }
        if (target == null) {
            try { root.recycle(); } catch (Throwable ignore) {}
            return "NOT_FOUND: No editable input box found on screen.";
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text != null ? text : "");
        boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        try {
            target.recycle();
            root.recycle();
        } catch (Throwable ignore) {
        }
        logAction(ok ? "Typed text (" + (text != null ? text.length() : 0) + " chars)" : "Type failed");
        return ok ? "Typed text into active input field." : "ERROR: Field rejected ACTION_SET_TEXT.";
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
            if ("down".equals(d)) {
                x1 = w / 2; y1 = (int) (h * 0.30f); x2 = w / 2; y2 = (int) (h * 0.78f);
            } else if ("left".equals(d)) {
                x1 = (int) (w * 0.80f); y1 = h / 2; x2 = (int) (w * 0.20f); y2 = h / 2;
            } else if ("right".equals(d)) {
                x1 = (int) (w * 0.20f); y1 = h / 2; x2 = (int) (w * 0.80f); y2 = h / 2;
            } else {
                x1 = w / 2; y1 = (int) (h * 0.75f); x2 = w / 2; y2 = (int) (h * 0.28f);
            }
        }
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        int dur = Math.max(80, Math.min(1200, durationMs > 0 ? durationMs : 280));
        GestureDescription.Builder gb = new GestureDescription.Builder();
        gb.addStroke(new GestureDescription.StrokeDescription(path, 0, dur));
        boolean ok = svc.dispatchGesture(gb.build(), null, null);
        logAction("Swipe (" + x1 + "," + y1 + ")->(" + x2 + "," + y2 + ")");
        return ok ? "Swiped (" + x1 + "," + y1 + ") -> (" + x2 + "," + y2 + ")." : "ERROR: Swipe gesture rejected.";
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
        boolean ok = svc.performGlobalAction(action);
        logAction("Key: " + k);
        return ok ? "Pressed system key: " + k : "ERROR: System key failed.";
    }

    public static String openApp(Context ctx, String query) {
        if (TextUtils.isEmpty(query)) return "ERROR: app name or package ID is required.";
        Context appCtx = ctx != null ? ctx.getApplicationContext() : ApplicationLoader.applicationContext;
        if (appCtx == null) return "ERROR: Context unavailable.";
        PackageManager pm = appCtx.getPackageManager();
        String q = query.trim();

        Intent direct = pm.getLaunchIntentForPackage(q);
        if (direct != null) {
            direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(direct);
            logAction("Opened app: " + q);
            return "Launched package: " + q;
        }
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(mainIntent, 0);
        String qLow = q.toLowerCase(Locale.US);
        ResolveInfo best = null;
        for (ResolveInfo ri : apps) {
            String lbl = ri.loadLabel(pm).toString().toLowerCase(Locale.US);
            String pkg = ri.activityInfo.packageName.toLowerCase(Locale.US);
            if (lbl.equals(qLow) || pkg.equals(qLow)) {
                best = ri;
                break;
            }
            if (best == null && (lbl.contains(qLow) || pkg.contains(qLow))) {
                best = ri;
            }
        }
        if (best == null) return "NOT_FOUND: No installed launchable app matching '" + query + "'.";
        Intent launch = pm.getLaunchIntentForPackage(best.activityInfo.packageName);
        if (launch == null) return "ERROR: Cannot launch " + best.activityInfo.packageName;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        appCtx.startActivity(launch);
        String name = best.loadLabel(pm).toString();
        logAction("Opened app: " + name);
        return "Launched " + name + " (" + best.activityInfo.packageName + ").";
    }

    // ---- Helper Node Searchers ----

    private static String dispatchTapGesture(AuraAccessibilityService svc, int x, int y, String okMsg) {
        if (Build.VERSION.SDK_INT < 24) return "ERROR: Coordinate tap requires Android 7+.";
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.Builder gb = new GestureDescription.Builder();
        gb.addStroke(new GestureDescription.StrokeDescription(p, 0, 60));
        boolean ok = svc.dispatchGesture(gb.build(), null, null);
        logAction(okMsg);
        return ok ? okMsg + "." : "ERROR: Tap gesture rejected.";
    }

    private static boolean clickNodeOrParent(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; depth < 5 && cur != null; depth++) {
            if (cur.isClickable()) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            cur = cur.getParent();
        }
        return false;
    }

    private static AccessibilityNodeInfo findNodeByText(AccessibilityNodeInfo root, String target) {
        String q = target.toLowerCase(Locale.US);
        List<AccessibilityNodeInfo> exact = root.findAccessibilityNodeInfosByText(target);
        if (exact != null && !exact.isEmpty()) {
            for (AccessibilityNodeInfo n : exact) {
                String t = n.getText() != null ? n.getText().toString().trim().toLowerCase(Locale.US) : "";
                if (t.equals(q)) return n;
            }
            return exact.get(0);
        }
        return findNodeByDescRecursive(root, q);
    }

    private static AccessibilityNodeInfo findNodeByDescRecursive(AccessibilityNodeInfo node, String q) {
        if (node == null) return null;
        String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.US) : "";
        if (!TextUtils.isEmpty(desc) && desc.contains(q)) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            AccessibilityNodeInfo found = findNodeByDescRecursive(c, q);
            if (found != null) return found;
        }
        return null;
    }

    private static AccessibilityNodeInfo findEditableByHintOrLabel(AccessibilityNodeInfo node, String q) {
        if (node == null) return null;
        if (node.isEditable()) {
            String t = (node.getText() != null ? node.getText().toString() : "")
                    + " " + (node.getContentDescription() != null ? node.getContentDescription().toString() : "");
            if (Build.VERSION.SDK_INT >= 26 && node.getHintText() != null) {
                t += " " + node.getHintText().toString();
            }
            if (t.toLowerCase(Locale.US).contains(q.toLowerCase(Locale.US))) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findEditableByHintOrLabel(node.getChild(i), q);
            if (found != null) return found;
        }
        return null;
    }

    private static AccessibilityNodeInfo findFirstEditable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isEditable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findFirstEditable(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }
}
