package navigram.bridge;

import android.app.job.JobParameters;
import android.app.job.JobService;

import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;

/**
 * Dependency-free {@link JobService} draining {@code pending_sync} for LAN and Cloud profiles
 * with network connectivity and exponential backoff.
 */
public final class NaviSyncJobService extends JobService {

    private volatile boolean stopped;

    @Override
    public boolean onStartJob(JobParameters params) {
        stopped = false;
        NaviExecutors.IO_EXECUTOR.execute(() -> {
            boolean needsRetry = false;
            try {
                NaviSyncManager.flushPendingSync(getApplicationContext());
                if (!stopped) {
                    needsRetry = NaviDatabase.getInstance(getApplicationContext()).countRows("pending_sync") > 0;
                }
            } catch (Throwable ignored) {
                needsRetry = true;
            }
            if (!stopped) {
                jobFinished(params, needsRetry);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stopped = true;
        return true;
    }
}
