package com.sev.adbkeep;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * After boot, keep adb reachable until a paired host has switched adbd to a fixed TCP port.
 * Android only runs wireless debugging on a connected Wi-Fi network, and a wired box never joins
 * Wi-Fi unless something asks for it, so this service holds a Wi-Fi network request (Ethernet
 * stays the default route) and turns wireless debugging on. Once the fixed port answers on
 * loopback (the host ran `adb tcpip PORT`), it lets Wi-Fi go and stops.
 *
 * HOLD boxes are the exception: there USB debugging (adb_enabled=1) at boot forces the only USB port
 * into device mode, which kills a USB Ethernet adapter. On those it keeps Wi-Fi and wireless debugging
 * on for good and keeps USB debugging off.
 */
public class Keep extends Service {
  static final String TAG = "AdbKeep";
  static final int DEFAULT_PORT = 5555;
  static final long TICK_MS = 10_000;
  static final long HOLD_TICK_MS = 60_000;
  // onn 4K Plus: boots with otg_device=1 / crg_force_device_mode=1 when adb_enabled was 1.
  static final boolean HOLD = "coffey".equals(android.os.Build.DEVICE);

  final Handler h = new Handler(Looper.getMainLooper());
  ConnectivityManager cm;
  ConnectivityManager.NetworkCallback cb;
  volatile boolean wifiUp;
  static volatile boolean running;
  int port = DEFAULT_PORT;
  // Without this a sleeping box suspends the CPU and the flow stalls before Wi-Fi joins.
  // Renewed every tick; the timeout only matters if the process wedges.
  PowerManager.WakeLock wl;
  int ticks;

  @Override public IBinder onBind(Intent i) { return null; }

  @Override public int onStartCommand(Intent intent, int flags, int startId) {
    NotificationManager nm = getSystemService(NotificationManager.class);
    nm.createNotificationChannel(
        new NotificationChannel("keep", "ADB Keep", NotificationManager.IMPORTANCE_MIN));
    Notification n = new Notification.Builder(this, "keep")
        .setContentTitle("Keeping adb reachable")
        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .build();
    if (android.os.Build.VERSION.SDK_INT >= 34) {
      startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
    } else {
      startForeground(1, n);
    }
    // "port" extra: probe another port (testing the Wi-Fi path while the fixed port is already up).
    Check.schedule(this);
    if (intent != null) port = intent.getIntExtra("port", DEFAULT_PORT);
    if (!running) {
      running = true;
      wl = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "adbkeep:flow");
      wl.setReferenceCounted(false);
      start();
    }
    return START_STICKY;
  }

  void start() {
    cm = getSystemService(ConnectivityManager.class);
    cb = new ConnectivityManager.NetworkCallback() {
      @Override public void onAvailable(Network n) { wifiUp = true; Log.i(TAG, "wifi available"); }
      @Override public void onLost(Network n) { wifiUp = false; Log.i(TAG, "wifi lost"); }
    };
    cm.requestNetwork(new NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb);
    Log.i(TAG, "started; holding a wifi request until port " + port + " answers");
    h.post(this::tick);
  }

  void tick() {
    if (wl != null) wl.acquire(30 * 60_000L);
    new Thread(() -> {
      boolean open = portOpen(port);
      h.post(() -> step(open));
    }).start();
  }

  void step(boolean open) {
    if (open && !HOLD) {
      Log.i(TAG, "port " + port + " is up; releasing wifi and stopping");
      finish();
      return;
    }
    // Asleep, the framework stops scanning on boxes without offloaded (PNO) scans, so a saved
    // network is never found. Ask for a scan every 4th tick (~40 s, inside the 4 per 2 min limit).
    // Doze drops scans while idle; one in a maintenance window is enough to join.
    if (!wifiUp && ticks++ % 4 == 0) {
      try {
        getSystemService(WifiManager.class).startScan();
      } catch (SecurityException e) {
        if (ticks == 1) Log.w(TAG, "can't request wifi scans (location permission granted?)", e);
      }
    }
    if (wifiUp) {
      try {
        if (Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0) != 1) {
          Settings.Global.putInt(getContentResolver(), "adb_wifi_enabled", 1);
          Log.i(TAG, "set adb_wifi_enabled=1");
        } else if (HOLD && open) {
          // Wireless debugging alone keeps adbd up, so USB debugging can go off before the next boot.
          if (Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, 0) != 0) {
            Settings.Global.putInt(getContentResolver(), Settings.Global.ADB_ENABLED, 0);
            Log.i(TAG, "set adb_enabled=0 so the USB port boots in host mode");
          }
          releaseWakeLock();
          h.postDelayed(this::tick, HOLD_TICK_MS);
          return;
        }
      } catch (SecurityException e) {
        Log.e(TAG, "WRITE_SECURE_SETTINGS not granted", e);
      }
    }
    h.postDelayed(this::tick, TICK_MS);
  }

  static boolean portOpen(int port) {
    try (Socket s = new Socket()) {
      s.connect(new InetSocketAddress("127.0.0.1", port), 1000);
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  void finish() {
    h.removeCallbacksAndMessages(null);
    if (cb != null) {
      try { cm.unregisterNetworkCallback(cb); } catch (Exception ignored) { }
      cb = null;
    }
    running = false;
    releaseWakeLock();
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  void releaseWakeLock() {
    if (wl != null && wl.isHeld()) wl.release();
  }

  @Override public void onDestroy() {
    running = false;
    releaseWakeLock();
    if (cb != null) {
      try { cm.unregisterNetworkCallback(cb); } catch (Exception ignored) { }
    }
    super.onDestroy();
  }
}
