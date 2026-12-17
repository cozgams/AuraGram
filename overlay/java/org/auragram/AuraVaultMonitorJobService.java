package org.auragram;

import android.app.job.JobParameters;
import android.app.job.JobService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Zero-idle-RAM scheduled Android JobService that runs AuraVaultMonitor audits
 * every 12-24 hours, auto-trims bloated sleeping caches, and fires at most one
 * grouped alert per day when accounts approach Telegram inactivity or error thresholds.
 */
public class AuraVaultMonitorJobService extends JobService {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    @Override
    public boolean onStartJob(JobParameters params) {
        EXEC.execute(() -> {
            try {
                AuraVaultManager.ensureUserConfigsLoaded();
                AuraVaultMonitor.runScheduledAuditSync(getApplicationContext());
            } catch (Throwable ignore) {
            } finally {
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
        return true;
    }
}
