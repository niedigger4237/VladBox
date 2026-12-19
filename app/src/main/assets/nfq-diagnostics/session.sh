#!/system/bin/sh
# S15E: no external targets, strategies, or general-purpose root arguments.
set -eu
umask 077
SOURCE=/data/local/tmp/s15-test/nfqws2
Q=23015
PORT=23016
QUEUE=/proc/net/netfilter/nfnetlink_queue
LOCK=/data/adb/niefigger-s15e.lock
MODE=${1:-}
HASH=${2:-}
OWNER=${3:-}
PID=
WORK=
RULE=0
LOCKED=0
TAG=niefigger-s15e-$$
fail() { echo "ERROR: $*"; exit 1; }
qline() { awk -v q="$Q" '$1==q {print; found=1} END {exit !found}' "$QUEUE"; }
rule() {
    iptables -w 5 -t mangle "$1" OUTPUT -o lo -s 127.0.0.1/32 -d 127.0.0.1/32 \
        -p tcp --dport "$PORT" -m owner --uid-owner "$OWNER" -m comment --comment "$TAG" \
        -j NFQUEUE --queue-num "$Q" --queue-bypass
}
own_process() {
    [ -n "$PID" ] && [ "$(readlink "/proc/$PID/exe" 2>/dev/null || :)" = "$WORK/nfqws2" ]
}
finish() {
    rc=$?
    trap - EXIT
    trap '' HUP INT TERM
    bad=0
    if [ "$RULE" = 1 ]; then
        if rule -C >/dev/null 2>&1; then rule -D || bad=1; fi
        if rule -C >/dev/null 2>&1; then bad=1; fi
        current=$(iptables -w 5 -t mangle -S) || bad=1
        if printf '%s\n' "$current" | grep -Fq -- "$TAG"; then bad=1; fi
    fi
    if own_process; then
        kill -TERM "$PID" 2>/dev/null || :
        n=0
        while own_process && [ "$n" -lt 4 ]; do sleep 1; n=$((n+1)); done
        if own_process; then kill -KILL "$PID" 2>/dev/null || :; fi
    fi
    if [ -n "$PID" ]; then wait "$PID" 2>/dev/null || :; fi
    if [ -n "$PID" ] && qline >/dev/null 2>&1; then bad=1; fi
    if [ -n "$WORK" ]; then rm -f "$WORK/nfqws2"; rmdir "$WORK" || bad=1; fi
    if [ "$LOCKED" = 1 ]; then rmdir "$LOCK" || bad=1; fi
    if [ "$bad" = 0 ]; then echo "CLEANUP PASS"; else echo "CLEANUP FAIL tag=$TAG"; rc=1; fi
    exit "$rc"
}
[ "$(id -u)" = 0 ] || fail "ROOT unavailable"
echo "ROOT=0"
echo "SELINUX=$(getenforce 2>/dev/null || echo unknown)"
[ -r "$QUEUE" ] || fail "NFQUEUE statistics unavailable"
command -v iptables >/dev/null || fail "iptables unavailable"
iptables -j NFQUEUE -h >/dev/null 2>&1 || fail "NFQUEUE target unavailable"
echo "NFQUEUE=available (target and proc; RAW not yet tested)"
[ -f "$SOURCE" ] && [ ! -L "$SOURCE" ] && [ -x "$SOURCE" ] || fail "missing installed nfqws2"
[ "$(stat -c '%u:%a' "$SOURCE")" = 0:700 ] || fail "binary must be root-owned mode 700"
digest=$(sha256sum "$SOURCE")
digest=${digest%% *}
echo "SHA256=$digest"
if [ "$MODE" = probe ]; then exit 0; fi
case "$MODE" in start|local) ;; *) fail "unknown mode";; esac
case "$OWNER" in ''|*[!0-9]*) fail "invalid UID";; esac
[ "$OWNER" -ge 10000 ] || fail "invalid app UID"
case "$HASH" in ''|*[!0-9a-f]*) fail "invalid hash";; esac
[ "${#HASH}" = 64 ] && [ "$HASH" = "$digest" ] || fail "binary changed; recheck digest"
[ ! -L /data/adb ] && [ "$(stat -c '%u:%a' /data/adb)" = 0:700 ] || fail "root staging directory not private"
trap finish EXIT
trap 'exit 130' HUP INT TERM
mkdir "$LOCK" || fail "another session or stale lock"
LOCKED=1
# nfqws2 binds protocol handlers; never disturb existing queues/owners.
[ -z "$(cat "$QUEUE")" ] || fail "NFQUEUE busy"
if pidof nfqws2 >/dev/null 2>&1; then fail "nfqws2 already running"; fi
for cmd in iptables-save ip6tables-save; do
    rules=$("$cmd") || fail "cannot inspect existing rules"
    if printf '%s\n' "$rules" | grep -q -- 'NFQUEUE'; then fail "existing NFQUEUE rules"; fi
done
WORK=$(mktemp -d "$LOCK/session.XXXXXX")
cp "$SOURCE" "$WORK/nfqws2"
chmod 700 "$WORK/nfqws2"
copyhash=$(sha256sum "$WORK/nfqws2")
[ "${copyhash%% *}" = "$HASH" ] || fail "staged binary digest mismatch"
# No Lua, desync options, or debug packet payload logging.
"$WORK/nfqws2" --uid=0:0 --qnum="$Q" --filter-tcp="$PORT" &
PID=$!
sleep 1
n=0
while ! qline >/dev/null; do
    own_process || fail "nfqws2 startup failed (RAW/SELinux/ABI)"
    [ "$n" -lt 8 ] || fail "queue startup timeout"
    sleep 1
    n=$((n+1))
done
own_process || fail "nfqws2 exited"
qline | awk -v pid="$PID" '$2==pid {ok=1} END {exit !ok}' || fail "queue owner mismatch"
echo "RAW=ready (nfqws2 queue startup)"
echo "PID=$PID"
if [ "$MODE" = local ]; then
    RULE=1
    iptables -w 5 -t mangle -I OUTPUT 1 -o lo -s 127.0.0.1/32 -d 127.0.0.1/32 \
        -p tcp --dport "$PORT" -m owner --uid-owner "$OWNER" -m comment --comment "$TAG" \
        -j NFQUEUE --queue-num "$Q" --queue-bypass
fi
echo READY
# Android mksh read timeout: EOF on app death, bounded even if caller stalls.
answer=
if ! read -r -t 30 answer; then echo "STOP: EOF or timeout"; exit 1; fi
if [ "$answer" != DONE ]; then echo "STOP: cancelled"; exit 1; fi
own_process || fail "nfqws2 exited before completion"
stats=$(qline) || fail "queue disappeared"
echo "COUNTERS=$stats"
if [ "$MODE" = local ]; then
    printf '%s\n' "$stats" | awk 'NF>=8 && $3==0 && $6==0 && $7==0 && $8>0 {ok=1} END{exit !ok}' || fail "missing packets or queue drops"
fi
echo "SESSION PASS"
