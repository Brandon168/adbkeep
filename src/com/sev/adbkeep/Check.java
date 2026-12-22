package com.sev.adbkeep;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;

/**
 * Periodic self-check (~15 min, persisted across reboots): if debugging was switched off, turn it
 * back on; if the fixed port doesn't answer, rerun the boot flow (Keep) unless it is already running.
 */
public class Check extends JobService {
  static final int JOB_ID = 1;

  static void schedule(Context c) {
    JobScheduler js = c.getSystemService(JobScheduler.class);
    if (js.getPendingJob(JOB_ID) != null) return;
    js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(c, Check.class))
        .setPeriodic(15 * 60_000L).setPersisted(true).build());
    Log.i(Keep.TAG, "self-check scheduled");
  }

  @Override public boolean onStartJob(JobParameters p) {
    new Thread(() -> {
      try {
        // HOLD boxes run on wireless debugging only (see Keep): never turn USB debugging on there.
        if (!Keep.HOLD && Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, 0) != 1) {
          Settings.Global.putInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
          Settings.Global.putInt(getContentResolver(), Settings.Global.ADB_ENABLED, 1);
          Log.i(Keep.TAG, "debugging was off; set adb_enabled=1");
          Thread.sleep(5_000); // let adbd come back up before probing
        }
      } catch (SecurityException e) {
        Log.e(Keep.TAG, "WRITE_SECURE_SETTINGS not granted", e);
      } catch (InterruptedException ignored) { }
      if (!Keep.running && (Keep.HOLD || !Keep.portOpen(Keep.DEFAULT_PORT))) {
        Log.i(Keep.TAG, "starting the flow");
        try {
          startForegroundService(new Intent(this, Keep.class));
        } catch (RuntimeException e) {
          Log.e(Keep.TAG, "could not start the flow", e);
        }
      }
      jobFinished(p, false);
    }).start();
    return true;
  }

  @Override public boolean onStopJob(JobParameters p) { return false; }
}
