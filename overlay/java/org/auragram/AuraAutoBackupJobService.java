package org.auragram;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scheduled 24h Unmetered Wi-Fi JobService that runs an encrypted Firebase Cloud
 * Vault + Settings + AI backup at zero idle RAM when enabled by the user.
 */
public class AuraAutoBackupJobService extends JobService {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraAutoBackup"));
    private volatile AtomicBoolean cancelled = null;

    @Override
    public boolean onStartJob(JobParameters params) {
        final AtomicBoolean prev = this.cancelled;
        if (prev != null) prev.set(true);
        final AtomicBoolean runCancel = new AtomicBoolean(false);
        this.cancelled = runCancel;
        final Context app = getApplicationContext();
        EXEC.execute(() -> {
            boolean needsRetry = false;
            try {
                AuraVaultManager.ensureUserConfigsLoaded();
                if (!runCancel.get()
                        && AuraFirebaseCloud.isAutoVaultBackupEnabled(app)
                        && AuraFirebaseCloud.isSignedIn(app)) {
                    long sinceLast = System.currentTimeMillis() - AuraFirebaseCloud.getLastVaultBackupMs(app);
                    if (sinceLast > 12L * 3600L * 1000L) {
                        String msg = AuraFirebaseCloud.syncAllToCloudSync(app, runCancel);
                        AuraVaultMonitor.appendLog(app, "Auto-Backup: " + msg);
                    }
                }
            } catch (Throwable e) {
                AuraVaultMonitor.appendLog(app, "Auto-Backup skipped: " + AuraUiHelper.friendlyNetworkError(e, "Temporary error"));
                String em = e.getMessage() != null ? e.getMessage() : "";
                needsRetry = !runCancel.get() && (e instanceof java.io.IOException || em.contains("Temporary"));
            } finally {
                if (this.cancelled == runCancel) this.cancelled = null;
                try {
                    jobFinished(params, needsRetry);
                } catch (Throwable ignore) {
                }
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        AtomicBoolean cur = cancelled;
        if (cur != null) cur.set(true);
        return true;
    }
}
