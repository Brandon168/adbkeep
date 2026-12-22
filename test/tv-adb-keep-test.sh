#!/bin/bash
# Outage notice and key-expiry setting of host/tv-adb-keep, with fake adb, ping, sev and lease CLI (no TV is touched).
set -u
SCRIPT=$(cd "$(dirname "$0")/.." && pwd)/host/tv-adb-keep
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
export T
echo 'SERA 10.9.0.11 # Living' > "$T/devices"
cat > "$T/adb" <<'STUB'
#!/bin/bash
echo "$*" >> "$T/adb.log"
[ "${1:-}" = -s ] && shift 2
case "$*" in
  get-state) [ -f "$T/up" ] && echo device || exit 1 ;;
  connect*) cat "$T/connect" 2>/dev/null ;;
  "mdns services") cat "$T/mdns" 2>/dev/null ;;
  "shell settings get"*) cat "$T/setting" ;;
  "shell settings put"*) echo 0 > "$T/setting" ;;
esac
EOF_STUB
STUB
sed -i '/^EOF_STUB$/d' "$T/adb"
printf '#!/bin/bash\n[ -f "$T/ping" ]\n' > "$T/ping.sh"
printf '#!/bin/bash\n[ -f "$T/sevfail" ] && exit 1\necho "$*" >> "$T/sev.log"\n' > "$T/sev"
: > "$T/lease.mjs"
chmod +x "$T/adb" "$T/ping.sh" "$T/sev"
run() { ADB="$T/adb" PING="$T/ping.sh" SEV="$T/sev" SEV_DEVICE_LEASE_CLI="$T/lease.mjs" TV_ADB_KEEP_DEVICES="$T/devices" \
  TV_ADB_KEEP_STATE="$T/state" TV_ADB_KEEP_LOCK="$T/lock" bash "$SCRIPT" "$@" > "$T/out" 2>&1; }
age() { read -r since told < "$T/state/SERA"; echo "$((since - $1)) $told" > "$T/state/SERA"; }
notices() { cat "$T/sev.log" 2>/dev/null | wc -l; }
fail=0; check() { if eval "$2"; then echo "PASS $1"; else echo "FAIL $1"; cat "$T/out"; fail=1; fi; }

run --sweep
check "no ping: no state, no notice" '[ ! -e "$T/state/SERA" ] && [ "$(notices)" = 0 ]'
touch "$T/ping"; run --sweep
check "first failed sweep: clock starts, log names the case" '[ -e "$T/state/SERA" ] && grep -q "no wireless-debugging endpoint" "$T/out" && [ "$(notices)" = 0 ]'
age 86000; run --sweep
check "under 24 h: quiet" '[ "$(notices)" = 0 ]'
age 1000; run SERA
check "follower run never notifies" '[ "$(notices)" = 0 ]'
rm "$T/ping"; run --sweep
check "over 24 h but not pinging: quiet" '[ "$(notices)" = 0 ]'
touch "$T/ping" "$T/sevfail"; run --sweep; rm "$T/sevfail"
check "failed send is not marked told" '! grep -q told "$T/state/SERA"'
run --sweep; run --sweep
check "one notice per outage" '[ "$(notices)" = 1 ] && grep -q "Living (10.9.0.11).*no wireless-debugging endpoint" "$T/sev.log"'
touch "$T/up"; echo 604800000 > "$T/setting"; run --sweep
check "adb back: state reset, setting put to 0" '[ ! -e "$T/state/SERA" ] && [ "$(cat "$T/setting")" = 0 ]'
: > "$T/adb.log"; run --sweep
check "setting already 0: not written" '! grep -q "settings put" "$T/adb.log"'
rm "$T/up"; echo 'adb-SERA-x _adb-tls-connect._tcp 10.9.0.11:40000' > "$T/mdns"
echo 'failed to connect to 10.9.0.11:40000' > "$T/connect"; run --sweep; age 90000; run --sweep
check "new outage, refused key: second notice says pairing" '[ "$(notices)" = 2 ] && tail -1 "$T/sev.log" | grep -q "refuses our key (needs pairing at the TV)"'
echo "failed to connect to '10.9.0.11:40000': Connection refused" > "$T/connect"; run --sweep
check "stale advert with a closed port is not a refused key" 'grep -q "no wireless-debugging endpoint" "$T/out"'
[ $fail = 0 ] && echo ALL PASS
exit $fail
