package com.auditcafe.Tuber;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** Brings the ad blocker in use up to date once a day, also on days when the app is not opened. */
public class UpdateJob extends JobService {
    private static final int ID = 1;
    private static final long DAY_MS = 24 * 60 * 60 * 1000;

    static void schedule(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(ID) != null) return;
        jobs.schedule(new JobInfo.Builder(ID, new ComponentName(context, UpdateJob.class))
                .setPeriodic(DAY_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build());
    }

    @Override
    public boolean onStartJob(JobParameters job) {
        Blocker blocker = ((App) getApplication()).blocker;
        if (!blocker.isDue()) return false;
        blocker.update(result -> jobFinished(job, false));
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters job) {
        return false;   // the next opening of the app, or the next day, tries again
    }
}
