package com.sev.adbkeep;

/**
 * JVM test for the pure app-health builder (#1253), no Android and no JUnit:
 *   javac -d /tmp/hk src/com/sev/adbkeep/Health.java test/HealthTest.java && java -cp /tmp/hk com.sev.adbkeep.HealthTest
 * Prints a sample uncaught-exception body last.
 */
public class HealthTest {
  static int fails;

  static void eq(String what, Object want, Object got) {
    if (want == null ? got != null : !want.equals(got)) { fails++; System.out.println("FAIL " + what + ": want " + want + ", got " + got); }
  }

  static class Boom extends IllegalStateException { }

  static void crash() { throw new Boom(); }

  public static void main(String[] a) {
    eq("tag lowercases and replaces", "foo-bar.baz_1-", Health.tag("Foo Bar.baz_1/"));
    eq("tag truncates to 40", 40, Health.tag("x".repeat(50)).length());
    eq("tag of empty", null, Health.tag(""));
    eq("build keeps [A-Za-z0-9._+-]", "1.5+beta2", Health.build("1.5+beta 2/\""));
    eq("build caps 40", 40, Health.build("9".repeat(60)).length());
    eq("build of empty", "0", Health.build(""));
    Throwable t = null;
    try { crash(); } catch (Throwable x) { t = new RuntimeException("secret /path http://x", x); }
    eq("exc", "runtimeexception", Health.exc(t));
    eq("where is the top frame in our package", "healthtest.main", Health.where(t, "com.sev.adbkeep"));
    t.setStackTrace(new StackTraceElement[] { new StackTraceElement("java.lang.Thread", "run", null, 1) });
    eq("where falls back to the cause", "healthtest.crash", Health.where(t, "com.sev.adbkeep"));
    eq("where outside our package", null, Health.where(new RuntimeException(), "org.none"));
    String id = "123e4567-e89b-42d3-a456-426614174000";
    eq("anr body", "{\"kind\":\"web\",\"id\":\"" + id + "\",\"app\":{\"version\":\"tv-android\",\"build\":\"1.5\"},"
        + "\"payload\":{\"probe\":{\"event\":\"anr\",\"at\":1764900000}}}", Health.body(id, "1.5", "anr", 1764900000L));
    eq("native body", "{\"kind\":\"web\",\"id\":\"" + id + "\",\"app\":{\"version\":\"tv-android\",\"build\":\"1.5\"},"
        + "\"payload\":{\"probe\":{\"event\":\"native-crash\",\"at\":1764900000,\"status\":11}}}",
        Health.body(id, "1.5", "native-crash", 1764900000L, "status", 11));
    String body = Health.body(id, "1.5", "uncaught-exception", 1764900000L, "exc", Health.exc(t), "where", Health.where(t, "com.sev.adbkeep"));
    eq("no message in body", false, body.contains("secret") || body.contains("path") || body.contains("http"));
    eq("empty tag dropped", false, Health.body(id, "1.5", "anr", 1L, "where", null).contains("where"));
    eq("body under 64 KB", true, body.length() < 64 * 1024);
    eq("low-memory kill in the foreground counts", true, Health.lowMemoryKillCounts(100));
    eq("low-memory kill in a foreground service counts", true, Health.lowMemoryKillCounts(125));
    eq("low-memory kill while perceptible counts", true, Health.lowMemoryKillCounts(230));
    eq("low-memory kill of a background service is cleanup", false, Health.lowMemoryKillCounts(300));
    eq("low-memory kill of a cached process is cleanup", false, Health.lowMemoryKillCounts(400));
    eq("unknown importance is not reported", false, Health.lowMemoryKillCounts(0));
    System.out.println(fails == 0 ? "OK" : fails + " FAILED");
    System.out.println(body);
    if (fails != 0) System.exit(1);
  }
}
