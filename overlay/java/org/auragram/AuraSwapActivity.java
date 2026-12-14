package org.auragram;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.telegram.ui.LaunchActivity;

/**
 * Dedicated isolated-process (:swap) trampoline that cleanly stops the main AuraGram process,
 * executes atomic Account Vault sandbox swaps with zero open SQLite/tgnet locks,
 * and immediately relaunches AuraGram onto the chosen account slot.
 */
public class AuraSwapActivity extends Activity {

    public static final String EXTRA_MAIN_PID = "aura_main_pid";
    public static final String EXTRA_STATUS_TEXT = "aura_status_text";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.WHITE);
        int pad = (int) (32 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView brand = new TextView(this);
        brand.setText("AuraGram");
        brand.setTextSize(22);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(0xFF1E72CE);
        brand.setGravity(Gravity.CENTER);
        root.addView(brand);

        ProgressBar progress = new ProgressBar(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = (int) (20 * getResources().getDisplayMetrics().density);
        lp.bottomMargin = (int) (16 * getResources().getDisplayMetrics().density);
        root.addView(progress, lp);

        String status = getIntent() != null ? getIntent().getStringExtra(EXTRA_STATUS_TEXT) : null;
        TextView label = new TextView(this);
        label.setText(status != null && !status.isEmpty() ? status : "Switching account workspace...");
        label.setTextSize(15);
        label.setTextColor(0xFF475467);
        label.setGravity(Gravity.CENTER);
        root.addView(label);

        setContentView(root);

        final int mainPid = getIntent() != null ? getIntent().getIntExtra(EXTRA_MAIN_PID, -1) : -1;

        new Thread(() -> {
            try {
                // Allow main Activity transition to settle, then cleanly terminate main process
                Thread.sleep(120);
                if (mainPid > 0 && mainPid != Process.myPid()) {
                    try {
                        Process.killProcess(mainPid);
                    } catch (Throwable ignore) {
                    }
                    Thread.sleep(220);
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
                new Handler(Looper.getMainLooper()).postDelayed(() -> Process.killProcess(Process.myPid()), 300);
            });
        }, "AuraSwapWorker").start();
    }
}
