package com.sev.adbkeep;

import java.util.Locale;

/**
 * The pure half of the app-health reporter (#1253): tags and the upload body. No Android imports, so a
 * plain JVM test runs it (test/HealthTest.java). Only numbers and code tags go out, never a message, a
 * path, a URL or a name.
 */
final class Health {
  private Health() { }

  /** Lowercase, only [a-z0-9._-] (anything else becomes '-'), at most 40 chars; null when nothing is left. */
  static String tag(String s) {
    if (s == null) return null;
    String l = s.toLowerCase(Locale.ROOT);
    StringBuilder b = new StringBuilder(Math.min(l.length(), 40));
    for (int i = 0; i < l.length() && b.length() < 40; i++) {
      char ch = l.charAt(i);
      b.append((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '.' || ch == '_' || ch == '-' ? ch : '-');
    }
    return b.length() == 0 ? null : b.toString();
  }

  /** A versionName as the build token: only [A-Za-z0-9._+-], at most 40 chars ("0" if nothing is left). */
  static String build(String v) {
    StringBuilder b = new StringBuilder();
    if (v != null) {
      for (int i = 0; i < v.length() && b.length() < 40; i++) {
        char ch = v.charAt(i);
        if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '.' || ch == '_' || ch == '+' || ch == '-') b.append(ch);
      }
    }
    return b.length() == 0 ? "0" : b.toString();
  }

  /** The top frame inside our own package (the throwable, then its causes) as simpleClass.method, tagged; null if none. */
  static String where(Throwable t, String pkg) {
    String prefix = pkg + ".";
    for (int depth = 0; t != null && depth < 8; t = t.getCause(), depth++) {
      for (StackTraceElement f : t.getStackTrace()) {
        String cls = f.getClassName();
        if (cls != null && cls.startsWith(prefix)) return tag(cls.substring(cls.lastIndexOf('.') + 1) + "." + f.getMethodName());
      }
    }
    return null;
  }

  /** RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE: the process was doing something the person or the box relied on. */
  static final int IMPORTANCE_PERCEPTIBLE = 230;

  /**
   * Whether a low-memory kill is worth a report: only while the process was working (foreground, a foreground service
   * or perceptible). A kill at service or cached importance is Android reclaiming an idle process, its normal cleanup.
   */
  static boolean lowMemoryKillCounts(int importance) {
    return importance > 0 && importance <= IMPORTANCE_PERCEPTIBLE;
  }

  /** The throwable's simple class name, tagged. */
  static String exc(Throwable t) {
    return t == null ? null : tag(t.getClass().getSimpleName());
  }

  /**
   * The upload body: {"kind":"web","id":..,"app":{"version":"tv-android","build":..},"payload":{"probe":{"event":..,"at":..,...}}}.
   * fields are key/value pairs: a String value is tagged (dropped when empty), a Number is sent as an integer.
   */
  static String body(String id, String version, String event, long atSeconds, Object... fields) {
    StringBuilder b = new StringBuilder(256);
    b.append("{\"kind\":\"web\",\"id\":\"").append(tag(id))
        .append("\",\"app\":{\"version\":\"tv-android\",\"build\":\"").append(build(version))
        .append("\"},\"payload\":{\"probe\":{\"event\":\"").append(tag(event))
        .append("\",\"at\":").append(Math.max(0, atSeconds));
    for (int i = 0; i + 1 < fields.length; i += 2) {
      String k = String.valueOf(fields[i]);
      if (!k.matches("[A-Za-z]{1,20}")) continue;
      Object v = fields[i + 1];
      if (v instanceof Number) {
        b.append(",\"").append(k).append("\":").append(Math.max(0, ((Number) v).longValue()));
      } else if (v instanceof String && tag((String) v) != null) {
        b.append(",\"").append(k).append("\":\"").append(tag((String) v)).append('"');
      }
    }
    return b.append("}}}").toString();
  }
}
