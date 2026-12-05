package com.sev.adbkeep;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * App-health reporter (#1253): one record per crash (uncaught exception, native crash, ANR, low-memory
 * kill) to sevd's LAN ingest. Records wait in an app-private queue (at most 20) and go out on a
 * background thread at the next process start; 429 or a network error keeps them for the next start,
 * 400/401 drops them. Off (nothing read, nothing sent) when the build had no key.
 */
final class HealthReporter {
  private static final String URL_INGEST = "http://192.168.2.65:8838/v1/app-health/ingest";
  private static final String TAG = "AppHealth";
  private static final String PKG = "com.sev.adbkeep";
  private static final int MAX_QUEUE = 20, MAX_BYTES = 64 * 1024, TIMEOUT_MS = 5000;
  private static boolean installed;
  private static volatile boolean crashing;

  private HealthReporter() { }

  /** From Application.onCreate (main thread): sets the handler and starts the background send; no I/O here. */
  static synchronized void install(Context c) {
    if (HealthKey.KEY.isEmpty() || installed) return;
    installed = true;
    final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
    final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
      try {
        if (!crashing) {
          crashing = true;
          enqueue(app, Health.body(UUID.randomUUID().toString(), HealthKey.VERSION, "uncaught-exception",
              System.currentTimeMillis() / 1000, "exc", Health.exc(e), "where", Health.where(e, PKG)));
        }
      } catch (Throwable ignored) {
        // never let the reporter change how the app dies
      } finally {
        if (prev != null) prev.uncaughtException(t, e);
        else { android.os.Process.killProcess(android.os.Process.myPid()); System.exit(10); }
      }
    });
    Thread bg = new Thread(() -> {
      try {
        if (Build.VERSION.SDK_INT >= 30) readExits(app);
        drain(app);
      } catch (Throwable x) {
        Log.w(TAG, "app-health: " + x.getClass().getSimpleName());
      }
    }, "app-health");
    bg.setDaemon(true);
    bg.start();
  }

  private static File dir(Context c) {
    File d = new File(c.getFilesDir(), "app-health");
    d.mkdirs();
    return d;
  }

  /** A small synchronous write (tmp file then rename), safe from the crash handler. */
  static void enqueue(Context c, String body) throws IOException {
    File d = dir(c);
    String name = String.format("%013d-%s", System.currentTimeMillis(), UUID.randomUUID());
    File tmp = new File(d, name + ".tmp");
    try (OutputStream o = new FileOutputStream(tmp)) { o.write(body.getBytes("UTF-8")); }
    if (!tmp.renameTo(new File(d, name + ".json"))) tmp.delete();
  }

  /** The queued records, oldest first, after dropping the oldest beyond MAX_QUEUE. */
  private static File[] queue(Context c) {
    File[] fs = dir(c).listFiles((d, n) -> n.endsWith(".json"));
    if (fs == null) return new File[0];
    Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
    int drop = Math.max(0, fs.length - MAX_QUEUE);
    for (int i = 0; i < drop; i++) fs[i].delete();
    return Arrays.copyOfRange(fs, drop, fs.length);
  }

  /** Native crashes, ANRs and low-memory kills while working (Health.lowMemoryKillCounts), newer than the newest one seen (API 30+). */
  private static void readExits(Context c) throws IOException {
    SharedPreferences sp = c.getSharedPreferences("app-health", Context.MODE_PRIVATE);
    long last = sp.getLong("exitAt", 0), newest = last;
    List<ApplicationExitInfo> exits = c.getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 0);
    for (ApplicationExitInfo x : exits) {
      long ts = x.getTimestamp();
      if (ts <= last) continue;
      newest = Math.max(newest, ts);
      String id = UUID.randomUUID().toString(), v = HealthKey.VERSION;
      switch (x.getReason()) {
        case ApplicationExitInfo.REASON_CRASH_NATIVE: enqueue(c, Health.body(id, v, "native-crash", ts / 1000, "status", x.getStatus())); break;
        case ApplicationExitInfo.REASON_ANR: enqueue(c, Health.body(id, v, "anr", ts / 1000)); break;
        case ApplicationExitInfo.REASON_LOW_MEMORY:
          if (Health.lowMemoryKillCounts(x.getImportance())) enqueue(c, Health.body(id, v, "low-memory-kill", ts / 1000));
          break;
        default: break;
      }
    }
    if (newest != last) sp.edit().putLong("exitAt", newest).commit();
  }

  /** One pass over the queue; stops at the first 429, server error or network error (retried at the next start). */
  private static void drain(Context c) {
    for (File f : queue(c)) {
      byte[] body;
      try { body = read(f); } catch (IOException e) { f.delete(); continue; }
      if (body.length > MAX_BYTES) { f.delete(); continue; }
      int code;
      try { code = post(body); } catch (IOException e) { return; }
      if (code >= 200 && code < 300) {
        f.delete();
      } else if (code >= 400 && code < 500 && code != 429) {
        f.delete();
        Log.w(TAG, "app-health: record dropped, HTTP " + code);
      } else {
        return;
      }
    }
  }

  private static int post(byte[] body) throws IOException {
    HttpURLConnection h = (HttpURLConnection) new URL(URL_INGEST).openConnection();
    try {
      h.setConnectTimeout(TIMEOUT_MS);
      h.setReadTimeout(TIMEOUT_MS);
      h.setInstanceFollowRedirects(false);
      h.setUseCaches(false);
      h.setDoOutput(true);
      h.setRequestMethod("POST");
      h.setRequestProperty("Authorization", "Bearer " + HealthKey.KEY);
      h.setRequestProperty("Content-Type", "application/json");
      h.setFixedLengthStreamingMode(body.length);
      try (OutputStream o = h.getOutputStream()) { o.write(body); }
      return h.getResponseCode();
    } finally {
      h.disconnect();
    }
  }

  private static byte[] read(File f) throws IOException {
    try (InputStream in = new FileInputStream(f)) {
      ByteArrayOutputStream o = new ByteArrayOutputStream();
      byte[] b = new byte[4096];
      int n;
      while ((n = in.read(b)) > 0 && o.size() <= MAX_BYTES) o.write(b, 0, n);
      return o.toByteArray();
    }
  }
}
