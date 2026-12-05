package com.sev.adbkeep;

import android.app.Application;

/** Starts the app-health reporter (#1253) once per process; it does nothing when the build had no key. */
public class App extends Application {
  @Override public void onCreate() {
    super.onCreate();
    HealthReporter.install(this);
  }
}
