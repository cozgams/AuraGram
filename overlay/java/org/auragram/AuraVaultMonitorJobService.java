package org.auragram;

import android.app.job.JobParameters;
import android.app.job.JobService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-idle-RAM scheduled Android JobService that runs AuraVaultMonitor audits
 * every 12-24 hours, auto-trims bloated sleeping caches, and fires at most one
 * grouped alert per day when accounts approach Telegram inactivity or error thresholds.
 */
public class AuraVaultMonitorJobService extends JobService {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraVaultMonJob"));
    private volatile AtomicBoolean currentCancel;

    @Override
    public boolean onStartJob(JobParameters params) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        currentCancel = cancelled;
        EXEC.execute(() -> {
            try {
                AuraVaultManager.ensureUserConfigsLoaded();
                AuraVaultMonitor.runScheduledAuditSync(getApplicationContext(), cancelled);
            } catch (Throwable ignore) {
            } finally {
                if (currentCancel == cancelled) currentCancel = null;
                try {
                    jobFinished(params, false);
                } catch (Throwable ignore) {
                }
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        AtomicBoolean c = currentCancel;
        if (c != null) c.set(true);
        return true;
    }
}
