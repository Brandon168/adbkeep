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

The app has no UI, no launcher entry and nothing that keeps running.

## Install (once per box, over adb)

```sh
./build.sh                      # aapt2 + javac + d8 + apksigner, no Gradle; key in ~/.config/adbkeep/keystore.jks
adb -s DEV install -r adbkeep.apk
adb -s DEV shell pm grant com.sev.adbkeep android.permission.WRITE_SECURE_SETTINGS
adb -s DEV shell am start-foreground-service -n com.sev.adbkeep/.Keep   # clears the stopped state so BOOT_COMPLETED is delivered
```

The host must be paired with the box's Wireless debugging once, and the box needs a saved Wi-Fi network.

To test without a reboot: `am start-foreground-service -n com.sev.adbkeep/.Keep --ei port 5556`
(probes a port that stays closed, so the Wi-Fi path runs), then `am stopservice com.sev.adbkeep/.Keep`.
The service requires `DUMP`, so only the shell can start it.

## Host side

`host/tv-adb-keep` runs from a systemd user timer every 2 minutes. It reads `SERIAL IP` lines from
`~/.config/tv-adb-keep/devices`. For each box, it reconnects `IP:5555`, or finds the box's TLS endpoint
over mDNS, runs `tcpip 5555`, and reconnects. Checking a box that is already connected only queries the
local adb server.
