package io.github.threeescooops.readersatlas;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class StatsJob extends JobService {
    static final int ID = 4714;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> running;
    private int generation;

    static void schedule(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(ID) != null) return;
        JobInfo job = new JobInfo.Builder(ID, new ComponentName(context, StatsJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(60000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
        jobs.schedule(job);
    }

    @Override public boolean onStartJob(JobParameters params) {
        final int ticket = ++generation;
        running = worker.submit(() -> {
            try {
                Ledger fresh = Ledger.fetch(this);
                main.post(() -> {
                    if (ticket != generation) return;
                    fresh.save(this);
                    AppWidgetManager.getInstance(this).updateAppWidget(ReadingWidget.ids(this), ReadingWidget.render(this, fresh));
                    jobFinished(params, false);
                });
            } catch (Exception e) {
                Log.w("ReadersAtlas", "Reading totals could not be refreshed", e);
                main.post(() -> { if (ticket == generation) jobFinished(params, true); });
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        generation++;
        if (running != null) running.cancel(true);
        return ReadingWidget.ids(this).length > 0;
    }

    @Override public void onDestroy() {
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }
}
