package org.auragram;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Scheduled 24h Unmetered Wi-Fi JobService that runs an encrypted Firebase Cloud
 * Vault + Settings + AI backup at zero idle RAM when enabled by the user.
 */
public class AuraAutoBackupJobService extends JobService {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    @Override
    public boolean onStartJob(JobParameters params) {
        final Context app = getApplicationContext();
        EXEC.execute(() -> {
            try {
                AuraConfig.load(app);
                if (AuraFirebaseCloud.isAutoVaultBackupEnabled(app) && AuraFirebaseCloud.isSignedIn(app)) {
                    String msg = AuraFirebaseCloud.syncAllToCloudSync(app);
                    AuraVaultMonitor.appendLog(app, "Auto-Backup: " + msg);
                }
            } catch (Throwable e) {
                AuraVaultMonitor.appendLog(app, "Auto-Backup skipped: " + e.getMessage());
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
