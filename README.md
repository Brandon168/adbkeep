# ADB Keep

Keeps network adb reachable on wired Android TV / Google TV boxes across reboots, with nobody at the TV.

## The problem

Android 11+ only runs Wireless debugging while the device is connected to Wi-Fi. `AdbDebuggingManager`
refuses otherwise ("Not connected to any wireless network. Not enabling adbwifi.") and resets
`adb_wifi_enabled` to 0. A box on Ethernet never joins Wi-Fi, because nothing asks for it. Legacy
`adb tcpip 5555` works over Ethernet, but only until the next reboot. Without root, the shell can't
make it persistent (`persist.adb.tcp.port`).

## How it works

1. On `BOOT_COMPLETED`, a short-lived foreground service files a Wi-Fi `NetworkRequest`. The box joins
   its saved Wi-Fi as a secondary network, and Ethernet stays the default route, so streaming stays wired.
2. Once Wi-Fi is up, it sets `adb_wifi_enabled=1`. This needs `WRITE_SECURE_SETTINGS`, granted once over adb.
3. A host that is already paired sees the `_adb-tls-connect` mDNS advert, connects, and runs
   `adb tcpip 5555`. Fixed-port adb then works over Ethernet too.
4. The service probes `127.0.0.1:5555` every 10 s. Once that port answers, it releases Wi-Fi and stops.
   If 5555 is already open at boot, it stops at once.

A self-check job re-arms every ~15 minutes (also across reboots): if debugging was switched off it turns
it back on, and if 5555 doesn't answer it reruns the flow above. Uninstalling the app is how to stop it.
While asleep, boxes without offloaded (PNO) Wi-Fi scanning never scan, and Doze drops scan requests
until its next maintenance window (up to ~6 h), so the flow requests a scan every ~40 s (needs the
location grants above; only used to request scans). On an asleep wired box, recovery can wait for that window or for the TV to turn on.
The app has no UI, no launcher entry and nothing that keeps running.

### Boxes where USB debugging breaks USB Ethernet

On the onn 4K Plus (device `coffey`), booting with USB debugging on forces its only USB port into device
mode, so a USB Ethernet adapter isn't detected at all (kernel log: `crg_force_device_mode is 1`). There the app
keeps the Wi-Fi request and wireless debugging on permanently and turns USB debugging off. Ethernet stays the
default route. If Wi-Fi is down, adb is unreachable until it returns; the app won't turn USB debugging back on.

## Host script

`host/tv-adb-keep` reconnects the boxes from the host (`host/tv-adb-follow` on events, a 15 min `--sweep` timer as backup).
While adb is up it keeps `adb_allowed_connection_time` at 0, so the host key can't lapse. If a box answers ping but has had
no adb for 24 h, the sweep sends one `sev --fyi` notice per outage (no endpoint, or our key refused). Test: `test/tv-adb-keep-test.sh`.

## SmartTube beta updates

`host/tv-smarttube-update` (hourly `tv-smarttube-update.timer`, no model) installs the newest SmartTube beta from GitHub,
sha256-checked, on each TV that already has it, when nothing is playing and it is not the app on screen.
`--check` is read-only. Test: `test/tv-smarttube-update-test.sh`. Install: symlink it into `~/assistant/scripts/` and
enable the timer like the units above.

## Requirements

- Android 11+ (Wireless debugging), with a saved Wi-Fi network the box can join.
- A host with adb that has been paired with the box's Wireless debugging once.

## Safety

Fixed-port adb on 5555 is still adb: a host must have its RSA key authorized on the box ("Allow USB
debugging?", or the pairing above) before it can do anything. Anyone on your LAN can see the port is
open, so keep the box on a network you trust. The app's only sensitive permission is
`WRITE_SECURE_SETTINGS`, which you grant yourself over adb; it uses it only to set `adb_wifi_enabled`.

## Crash reports

When `build.sh` finds an app-health key (`APP_HEALTH_KEY_FILE`, default `~/assistant/.secrets/app-health/adbkeep.key`),
it bakes it into the build (generated into `out/`, never committed) and the app reports its own crashes
(uncaught exception, native crash, ANR, and a low-memory kill while it was working) to the LAN app-health ingest at its
next start: event names, times and code tags only. A low-memory kill of the idle (cached or background) process is
Android's normal cleanup and is not sent. Without the key (release builds included) the reporter is off.
Test the payload builder: `javac -d /tmp/hk src/com/sev/adbkeep/Health.java test/HealthTest.java && java -cp /tmp/hk com.sev.adbkeep.HealthTest`.

## Install (once per box, over adb)

```sh
ANDROID_SDK=~/Android/Sdk ./build.sh   # aapt2 + javac + d8 + apksigner, no Gradle
adb -s DEV install -r adbkeep.apk
adb -s DEV shell pm grant com.sev.adbkeep android.permission.WRITE_SECURE_SETTINGS
adb -s DEV shell am start-foreground-service -n com.sev.adbkeep/.Keep   # clears the stopped state so BOOT_COMPLETED is delivered
adb -s DEV shell cmd deviceidle whitelist +com.sev.adbkeep   # lets the self-check job run and start the flow
adb -s DEV shell pm grant com.sev.adbkeep android.permission.ACCESS_FINE_LOCATION       # optional: lets a sleeping box
adb -s DEV shell pm grant com.sev.adbkeep android.permission.ACCESS_BACKGROUND_LOCATION # request Wi-Fi scans (see below)
```

**Install from release:** instead of building, download `adbkeep-<version>.apk` from
[Releases](https://github.com/Brandon168/adbkeep/releases) (check it against the `.sha256` file), then run the
same steps above with that file (`adb -s DEV install -r adbkeep-v1.0.apk`, then `pm grant` and
`am start-foreground-service`). Release APKs are signed with a
different key than self-built ones, so switching a box between the two needs `adb uninstall com.sev.adbkeep`
first (then grant and start again).

`build.sh` needs a JDK and an SDK with build-tools and `platforms;android-34`. It finds the SDK through
`ANDROID_SDK`, `ANDROID_HOME` or `ANDROID_SDK_ROOT`, and uses the newest build-tools. Overrides:
`BUILD_TOOLS` (a build-tools directory), `PLATFORM_JAR` (an `android.jar`) and `ADBKEEP_KEYSTORE`
(default `~/.config/adbkeep/keystore.jks`, created on first build), with `ADBKEEP_KS_PASS` for its password
(default `adbkeep`).

To test without a reboot: `am start-foreground-service -n com.sev.adbkeep/.Keep --ei port 5556`
(probes a port that stays closed, so the Wi-Fi path runs), then `am stopservice com.sev.adbkeep/.Keep`.
The service requires `DUMP`, so only the shell can start it.

## Host side

Three user units, event-driven with a slow safety sweep (#2264):

- `host/tv-adb-follow` (`tv-adb-follow.service`, always on) watches mDNS (`avahi-browse` on `_adb._tcp` and
  `_adb-tls-connect._tcp`) and `adb track-devices`. When a box announces itself, its wireless-debugging endpoint
  appears, or its `IP:5555` drops (an adb server restart drops all of them), it runs `tv-adb-keep SERIAL` for that box
  right away. After a drop it retries 15 s, 30 s, 1, 2 and 4 min later, then waits for the next announce.
- `host/tv-adb-keep` does the reconnect. It reads `SERIAL IP` lines from `~/.config/tv-adb-keep/devices`, reconnects
  `IP:5555`, or finds the box's TLS endpoint over mDNS, runs `tcpip 5555`, and reconnects. Checking a box that is
  already connected only queries the local adb server. `tv-adb-keep.timer` runs `tv-adb-keep --sweep` every 15 min; a
  sweep that has to fix a box logs it at warning level ("tv-adb-follow missed this TV coming up").
- `adb-server.service` runs the adb server in its own unit. Otherwise the server lives in the cgroup of whichever
  client started it and dies with that unit, dropping every box.

Install (the units expect the scripts at `~/assistant/scripts/`):

```sh
ln -s "$PWD/host/tv-adb-keep" "$PWD/host/tv-adb-follow" ~/assistant/scripts/
install -Dm644 host/adb-server.service host/tv-adb-follow.service host/tv-adb-keep.service host/tv-adb-keep.timer -t ~/.config/systemd/user/
mkdir -p ~/.config/tv-adb-keep && echo "SERIAL 192.168.1.50" >> ~/.config/tv-adb-keep/devices   # one line per box
systemctl --user daemon-reload && systemctl --user enable --now adb-server.service tv-adb-follow.service tv-adb-keep.timer
journalctl --user -u tv-adb-follow -u tv-adb-keep -f
```

`SERIAL` is the box's adb serial (`adb shell getprop ro.serialno`). If `adb` isn't on the service's PATH, set
`ADB=/path/to/adb` with `systemctl --user edit tv-adb-follow.service tv-adb-keep.service` (`[Service]` /
`Environment=ADB=...`); `adb-server.service` runs `~/.local/bin/adb`.

## License

MIT, see [LICENSE](LICENSE).
