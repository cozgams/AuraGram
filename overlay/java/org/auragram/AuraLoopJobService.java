package org.auragram;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scheduled background Android JobService for Aura AI /loop automations.
 * Runs at most once per 15-minute window only while >= 1 automation is enabled.
 */
public class AuraLoopJobService extends JobService {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(AuraUiHelper.daemonFactory("AuraLoopJob"));
    private volatile AtomicBoolean currentCancel = null;

    @Override
    public boolean onStartJob(JobParameters params) {
        final AtomicBoolean prev = this.currentCancel;
        if (prev != null) prev.set(true);
        final AtomicBoolean runCancel = new AtomicBoolean(false);
        this.currentCancel = runCancel;
        final Context app = getApplicationContext();
        EXEC.execute(() -> {
            try {
                AuraVaultManager.ensureUserConfigsLoaded();
                AuraAiAgent.runDueLoopsSync(app, runCancel);
            } catch (Throwable ignore) {
            } finally {
                if (this.currentCancel == runCancel) this.currentCancel = null;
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
        AtomicBoolean cur = currentCancel;
        if (cur != null) cur.set(true);
        return true;
    }
}
