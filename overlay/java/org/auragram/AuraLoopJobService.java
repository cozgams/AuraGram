package org.auragram;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Scheduled background Android JobService for Aura AI /loop automations.
 * Runs at most once per 15-minute window only while >= 1 automation is enabled.
 */
public class AuraLoopJobService extends JobService {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    @Override
    public boolean onStartJob(JobParameters params) {
        final Context app = getApplicationContext();
        EXEC.execute(() -> {
            try {
                AuraConfig.load(app);
                AuraAiAgent.runDueLoopsSync(app);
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
