package navigram.bridge;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import navigram.security.ConnectionProfile;
import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;

/**
 * Manages offline {@code pending_sync} delivery:
 * <ul>
 *     <li><b>LOCAL profile (127.0.0.1 / localhost):</b> flushed directly on {@link NaviExecutors#IO_EXECUTOR}
 *     at app start/resume and after {@code /health} WITHOUT requiring {@code NetworkType.CONNECTED} (works in Airplane Mode).</li>
 *     <li><b>LAN / CLOUD profiles:</b> scheduled through {@link JobScheduler} ({@link NaviSyncJobService})
 *     with {@link JobInfo#NETWORK_TYPE_ANY} and exponential backoff.</li>
 * </ul>
 */
public final class NaviSyncManager {

    public static final int SYNC_JOB_ID = 6090;
    private static final long INITIAL_BACKOFF_MS = 15_000L;
    private static final int BATCH_SIZE = 25;

    private static final AtomicBoolean FLUSHING = new AtomicBoolean(false);
    private static final AtomicBoolean CANCELLED = new AtomicBoolean(false);

    private NaviSyncManager() {
    }

    public static void scheduleForActiveProfile(Context context) {
        if (context == null) return;
        CANCELLED.set(false);
        SecureConfigStore store = SecureConfigStore.getInstance(context);
        ConnectionProfile profile = store.getConnectionProfile();
        if (profile == ConnectionProfile.LOCAL) {
            flushPendingAsync(context);
        } else {
            scheduleNetworkJob(context);
        }
    }

    public static void onAppStartOrResume(Context context) {
        if (context == null) return;
        CANCELLED.set(false);
        SecureConfigStore store = SecureConfigStore.getInstance(context);
        if (!store.isWarmed()) {
            NaviExecutors.IO_EXECUTOR.execute(() -> {
                store.warmUp();
                if (store.getConnectionProfile() == ConnectionProfile.LOCAL) {
                    flushPendingSync(context);
                } else if (NaviDatabase.getInstance(context).countRows("pending_sync") > 0) {
                    scheduleNetworkJob(context);
                }
            });
            return;
        }
        if (store.getConnectionProfile() == ConnectionProfile.LOCAL) {
            flushPendingAsync(context);
        } else {
            NaviExecutors.IO_EXECUTOR.execute(() -> {
                if (NaviDatabase.getInstance(context).countRows("pending_sync") > 0) {
                    scheduleNetworkJob(context);
                }
            });
        }
    }

    public static void flushPendingAsync(Context context) {
        if (context == null) return;
        NaviExecutors.IO_EXECUTOR.execute(() -> flushPendingSync(context));
    }

    /**
     * Synchronous drain intended for background executors or {@link NaviSyncJobService}.
     *
     * @return number of records delivered successfully.
     */
    public static int flushPendingSync(Context context) {
        if (context == null || CANCELLED.get() || !FLUSHING.compareAndSet(false, true)) {
            return 0;
        }
        int delivered = 0;
        try {
            NaviDatabase db = NaviDatabase.getInstance(context);
            NaviAgentClient client = NaviAgentClient.getInstance(context);
            List<NaviDatabase.PendingSyncRecord> batch = db.peekPendingSync(BATCH_SIZE);
            for (NaviDatabase.PendingSyncRecord rec : batch) {
                if (CANCELLED.get()) {
                    break;
                }
                boolean ok = client.postSyncRaw(rec.endpoint, rec.payloadJson);
                if (ok) {
                    db.markPendingSyncSuccess(rec.id);
                    delivered++;
                } else {
                    db.incrementPendingSyncAttempt(rec.id);
                    break;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            FLUSHING.set(false);
        }
        return delivered;
    }

    public static void scheduleNetworkJob(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getApplicationContext().getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) return;
            ComponentName component = new ComponentName(context.getApplicationContext(), NaviSyncJobService.class);
            JobInfo info = new JobInfo.Builder(SYNC_JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setBackoffCriteria(INITIAL_BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .setPersisted(false)
                    .build();
            scheduler.schedule(info);
        } catch (Throwable ignored) {
        }
    }

    public static void cancelAll(Context context) {
        CANCELLED.set(true);
        try {
            if (context != null) {
                JobScheduler scheduler = (JobScheduler) context.getApplicationContext().getSystemService(Context.JOB_SCHEDULER_SERVICE);
                if (scheduler != null) {
                    scheduler.cancel(SYNC_JOB_ID);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
