#!/bin/bash
# host/tv-smarttube-update against fake adb, sev, lease CLI and a local releases file (no TV, no network).
set -u
SCRIPT=$(cd "$(dirname "$0")/.." && pwd)/host/tv-smarttube-update
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
export T
printf 'SERA 10.9.0.11 # Living\n' > "$T/devices"
printf apk > "$T/new.apk"
sha=$(sha256sum "$T/new.apk" | cut -d' ' -f1)
asset() { echo "{\"name\":\"SmartTube_beta_$1_armeabi-v7a.apk\",\"digest\":\"sha256:$2\",\"browser_download_url\":\"file://$T/new.apk\"}"; }
releases() { echo "[{\"assets\":[]},{\"assets\":[$(asset 32.99 "$sha")]},{\"assets\":[$(asset 32.100 "$1")]}]" > "$T/releases"; }
cat > "$T/adb" <<'STUB'
#!/bin/bash
[ "$1" = -s ] && shift 2
case "$*" in
  get-state) echo device ;;
  *"dumpsys package"*) [ -f "$T/ver" ] && echo "    versionName=$(cat "$T/ver")" ;;
  *abilist*) echo armeabi-v7a,armeabi ;;
  *"dumpsys power"*) echo "mWakefulness=$(cat "$T/wake")" ;;
  *media_session*) cat "$T/media" ;;
  *"dumpsys activity"*) echo "  topResumedActivity=ActivityRecord{1 u0 $(cat "$T/front")/.Main t1}" ;;
  install*) echo "$*" >> "$T/installs"; [ -f "$T/refuse" ] && { echo "Failure [INSTALL_FAILED]"; exit 1; }; echo 32.100 > "$T/ver"; echo Success ;;
esac
STUB
printf '#!/bin/bash\necho "$*" >> "$T/sev.log"\n' > "$T/sev"
printf '#!/bin/bash\necho "$2 $*" >> "$T/lease.log"; echo token\n' > "$T/node"
chmod +x "$T/adb" "$T/sev" "$T/node"
run() { ADB="$T/adb" SEV="$T/sev" NODE="$T/node" SEV_DEVICE_LEASE_CLI=x TV_ADB_KEEP_DEVICES="$T/devices" SEV_CONFIG="$T/none" \
  TV_SMARTTUBE_CACHE="$T/cache" TV_SMARTTUBE_RELEASES="file://$T/releases" TV_SMARTTUBE_SETTLE=0 "$SCRIPT" "$@" > "$T/out" 2>&1; }
reset() { rm -f "$T/installs" "$T/sev.log" "$T/refuse"; echo 32.99 > "$T/ver"; echo Asleep > "$T/wake"; echo "Sessions" > "$T/media"; echo org.smarttube.beta > "$T/front"; releases "$sha"; }
fail=0; check() { if eval "$2"; then echo "PASS $1"; else echo "FAIL $1"; cat "$T/out"; fail=1; fi; }

reset; echo Awake > "$T/wake"; run
check "awake with SmartTube on screen: left alone" '[ ! -e "$T/installs" ] && grep -q "waiting, in use" "$T/out"'
reset; echo Awake > "$T/wake"; echo launcher > "$T/front"; run
check "awake on another app, nothing playing: updated" 'grep -q "updated 32.99 -> 32.100" "$T/out"'
reset; echo "state=PLAYING(3)" > "$T/media"; run
check "playing TV is left alone" '[ ! -e "$T/installs" ]'
reset; run --check
check "--check installs nothing" '[ ! -e "$T/installs" ] && grep -q "32.99 -> 32.100 pending (idle)" "$T/out"'
reset; run
check "idle TV gets the highest version, lease released" 'grep -q "updated 32.99 -> 32.100" "$T/out" && grep -q release "$T/lease.log" && [ ! -e "$T/sev.log" ]'
run
check "current TV: nothing" '[ "$(wc -l < "$T/installs")" = 1 ] && grep -q "current (32.100)" "$T/out"'
reset; rm "$T/ver"; run
check "no SmartTube beta: not installed" '[ ! -e "$T/installs" ]'
reset; touch "$T/refuse"; run
check "refused install: notice" 'grep -q "didn.t install" "$T/sev.log"'
reset; releases deadbeef; rm -rf "$T/cache"; run; rc=$?
check "bad sha256: no install, unit fails" '[ $rc != 0 ] && [ ! -e "$T/installs" ]'
exit $fail
