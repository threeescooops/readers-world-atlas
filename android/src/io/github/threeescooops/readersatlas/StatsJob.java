package io.github.threeescooops.readersatlas;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.util.Log;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class StatsJob extends JobService {
    static final int PERIODIC_ID = 4714;
    static final int IMMEDIATE_ID = 4715;
    static final long PERIOD_MILLIS = 15 * 60 * 1000;
    private static final int SCHEDULE_VERSION = 2;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    // One JobService instance may run both job IDs. Cancellation belongs to an
    // invocation, not to a global generation that could cancel the other job.
    private final Map<Integer, Run> running = new HashMap<>();

    private static final class Run {
        final JobParameters params;
        final Ledger.Request request = new Ledger.Request();
        Future<?> future;
        Run(JobParameters params) { this.params = params; }
        void cancel() {
            request.cancel();
            if (future != null) future.cancel(true);
        }
    }

    static void ensurePeriodic(Context context) {
        if (ReadingWidget.ids(context).length == 0) return;
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        JobInfo previous = jobs.getPendingJob(PERIODIC_ID);
        if (previous != null && previous.isPeriodic() && previous.isPersisted()
                && previous.getIntervalMillis() == PERIOD_MILLIS
                && previous.getExtras().getInt("scheduleVersion", 0) == SCHEDULE_VERSION) return;
        PersistableBundle extras = new PersistableBundle();
        extras.putInt("scheduleVersion", SCHEDULE_VERSION);
        JobInfo job = new JobInfo.Builder(PERIODIC_ID, new ComponentName(context, StatsJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(PERIOD_MILLIS, 5 * 60 * 1000)
            .setPersisted(true)
            .setExtras(extras)
            .setBackoffCriteria(60000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
        if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS)
            Log.w("ReadersAtlas", "Background refresh could not be scheduled");
    }

    static void requestImmediate(Context context) {
        if (ReadingWidget.ids(context).length == 0) return;
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(IMMEDIATE_ID) != null) return;
        JobInfo job = new JobInfo.Builder(IMMEDIATE_ID, new ComponentName(context, StatsJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(60000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
        if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS)
            Log.w("ReadersAtlas", "Immediate refresh could not be scheduled");
    }

    static void schedule(Context context) {
        ensurePeriodic(context);
        requestImmediate(context);
    }

    static void cancelAll(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        jobs.cancel(PERIODIC_ID);
        jobs.cancel(IMMEDIATE_ID);
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (ReadingWidget.ids(this).length == 0) return false;
        final Run run = new Run(params);
        Run previous = running.put(params.getJobId(), run);
        if (previous != null) previous.cancel();
        run.future = worker.submit(() -> {
            try {
                Ledger fresh = Ledger.fetch(this, run.request);
                main.post(() -> {
                    if (running.get(params.getJobId()) != run) return;
                    running.remove(params.getJobId());
                    Ledger.publish(this, fresh);
                    jobFinished(params, false);
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (running.get(params.getJobId()) != run) return;
                    running.remove(params.getJobId());
                    Log.w("ReadersAtlas", "Keeping saved reading totals until the next successful refresh", e);
                    jobFinished(params, ReadingWidget.ids(this).length > 0);
                });
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        Run run = running.remove(params.getJobId());
        if (run != null) run.cancel();
        return ReadingWidget.ids(this).length > 0;
    }

    @Override public void onDestroy() {
        for (Run run : running.values()) run.cancel();
        running.clear();
        worker.shutdownNow();
        super.onDestroy();
    }
}
