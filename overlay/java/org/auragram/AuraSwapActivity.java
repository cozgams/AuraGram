package org.auragram;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.concurrent.atomic.AtomicBoolean;

import org.telegram.messenger.R;
import org.telegram.ui.LaunchActivity;

/**
 * Dedicated isolated-process (:swap) trampoline that cleanly stops the main AuraGram process,
 * executes atomic Account Vault sandbox swaps with zero open SQLite/tgnet locks,
 * and immediately relaunches AuraGram onto the chosen account slot.
 * Theme-adaptive without initializing Telegram's Theme singleton inside :swap.
 */
public class AuraSwapActivity extends Activity {

    public static final String EXTRA_MAIN_PID = "aura_main_pid";
    public static final String EXTRA_STATUS_TEXT = "aura_status_text";
    private static final AtomicBoolean SWAP_STARTED = new AtomicBoolean(false);
    private Object backInvokedCallback;

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (SWAP_STARTED.get()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && backInvokedCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                        (android.window.OnBackInvokedCallback) backInvokedCallback);
            } catch (Throwable ignore) {
            }
            backInvokedCallback = null;
        }
        super.onDestroy();
    }

    private boolean isDarkThemeSafe() {
        try {
            SharedPreferences tp = getApplicationContext().getSharedPreferences("themeconfig", MODE_PRIVATE);
            String themeName = tp.getString("theme", "");
            int autoNight = tp.getInt("selectedAutoNightType", 0);
            if (autoNight == 3) {
                int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                return night == Configuration.UI_MODE_NIGHT_YES;
            }
            if (themeName != null && !themeName.isEmpty()) {
                String low = themeName.toLowerCase(java.util.Locale.US);
                if (low.contains("night") || low.contains("dark")) {
                    return true;
                }
                if (low.contains("day") || low.contains("blue") || low.contains("classic") || low.contains("arctic")) {
                    return false;
                }
            }
        } catch (Throwable ignore) {
        }
        try {
            SharedPreferences p = getApplicationContext().getSharedPreferences("auragram_config", MODE_PRIVATE);
            if (p.getBoolean("force_light_theme", true)) {
                return false;
            }
        } catch (Throwable ignore) {
        }
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final boolean dark = isDarkThemeSafe();
        final float d = getResources().getDisplayMetrics().density;
        final int bgCol = dark ? 0xFF12161D : 0xFFF1F1F3;

        try {
            Window w = getWindow();
            if (w != null) {
                if (Build.VERSION.SDK_INT >= 21) {
                    w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                    w.setStatusBarColor(bgCol);
                    w.setNavigationBarColor(bgCol);
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    WindowInsetsController ic = w.getInsetsController();
                    if (ic != null) {
                        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        ic.setSystemBarsAppearance(dark ? 0 : mask, mask);
                    }
                } else if (Build.VERSION.SDK_INT >= 23) {
                    View decor = w.getDecorView();
                    int flags = decor.getSystemUiVisibility();
                    if (!dark) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        if (Build.VERSION.SDK_INT >= 26) {
                            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                    } else {
                        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        if (Build.VERSION.SDK_INT >= 26) {
                            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                    }
                    decor.setSystemUiVisibility(flags);
                }
            }
        } catch (Throwable ignore) {
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(bgCol);
        int pad = (int) (32 * d);
        root.setPadding(pad, pad, pad, pad);

        // Prism icon emblem
        FrameLayout iconCard = new FrameLayout(this);
        GradientDrawable iconBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF65CAFF, 0xFF2991F2, 0xFF1569CF}
        );
        iconBg.setCornerRadius(20 * d);
        iconCard.setBackground(iconBg);
        iconCard.setClipToOutline(true);
        iconCard.setElevation(4 * d);

        ImageView fg = new ImageView(this);
        fg.setImageResource(R.drawable.auragram_icon_foreground);
        fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconCard.addView(fg, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        int iconSize = (int) (72 * d);
        root.addView(iconCard, new LinearLayout.LayoutParams(iconSize, iconSize));

        TextView brand = new TextView(this);
        brand.setText("AuraGram");
        brand.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(dark ? 0xFFF1F5F9 : 0xFF0F172A);
        brand.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = (int) (14 * d);
        root.addView(brand, bLp);

        TextView badge = new TextView(this);
        badge.setText("Account Vault");
        badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(dark ? 0xFF7EC2FF : 0xFF1569CF);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(dark ? 0xFF19304B : 0xFFEAF3FF);
        badgeBg.setCornerRadius(10 * d);
        badge.setBackground(badgeBg);
        badge.setPadding((int) (10 * d), (int) (4 * d), (int) (10 * d), (int) (4 * d));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = (int) (6 * d);
        root.addView(badge, pLp);

        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        if (progress.getIndeterminateDrawable() != null) {
            progress.getIndeterminateDrawable().mutate().setColorFilter(
                    dark ? 0xFF60A5FA : 0xFF2684E8, PorterDuff.Mode.SRC_IN);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                (int) (180 * d), LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (20 * d);
        lp.bottomMargin = (int) (12 * d);
        root.addView(progress, lp);

        String status = getIntent() != null ? getIntent().getStringExtra(EXTRA_STATUS_TEXT) : null;
        TextView label = new TextView(this);
        label.setText(status != null && !status.isEmpty() ? status : "Switching account workspace...");
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        label.setTextColor(dark ? 0xFF94A3B8 : 0xFF475467);
        label.setGravity(Gravity.CENTER);
        root.addView(label);

        setContentView(root);

        if (!SWAP_STARTED.compareAndSet(false, true)) {
            finish();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                android.window.OnBackInvokedCallback cb = () -> { /* Ignore Back during atomic swap */ };
                backInvokedCallback = cb;
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
            } catch (Throwable ignore) {
            }
        }

        final int mainPid = getIntent() != null ? getIntent().getIntExtra(EXTRA_MAIN_PID, -1) : -1;

        Thread swapThread = new Thread(() -> {
            try {
                // Allow main Activity transition to settle, then cleanly terminate main process
                try {
                    Thread.sleep(60);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                if (mainPid > 0 && mainPid != Process.myPid()) {
                    try {
                        Process.killProcess(mainPid);
                    } catch (Throwable ignore) {
                    }
                    java.io.File procDir = new java.io.File("/proc/" + mainPid);
                    for (int w = 0; w < 80 && procDir.exists(); w++) {
                        try {
                            Thread.sleep(15);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }

                // Perform atomic sandbox vault swap while main process is completely closed
                AuraVaultManager.processPendingSwapSync(getApplicationContext());
            } catch (Throwable ignore) {
            }

            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    Intent relaunch = new Intent(AuraSwapActivity.this, LaunchActivity.class);
                    relaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    startActivity(relaunch);
                    overridePendingTransition(0, 0);
                } catch (Throwable ignore) {
                }
                finish();
                SWAP_STARTED.set(false);
                new Handler(Looper.getMainLooper()).postDelayed(() -> Process.killProcess(Process.myPid()), 300);
            });
        }, "AuraSwapExec");
        swapThread.setDaemon(true);
        swapThread.start();
    }
}
