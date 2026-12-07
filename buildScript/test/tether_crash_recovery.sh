#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
SCRIPT="$ROOT/app/src/main/assets/root/tether-crash-recovery.sh"
D=$(mktemp -d)
trap 'rm -rf "$D"' EXIT
boot=$(cat /proc/sys/kernel/random/boot_id)
valid() { sh "$SCRIPT" --validate "$D/record"; }
reject() { if valid; then echo "Invalid record accepted" >&2; exit 1; fi; }
printf 'route 4 %s abcdef012345 17900 17902 tun0\ndown wlan2 192.168.43.0/24\n' "$boot" > "$D/record"
valid
printf 'route 6 %s abcdef012345 17900 17902 tun0\ndown wlan2 fd00::/64\n' "$boot" > "$D/record"
valid
printf 'guard NFV_G_abcdef012345 null\niface wlan2\n' > "$D/record"
valid
printf 'route 4 %s abcdef012345 254 17902 tun0\ndown wlan2 192.168.43.0/24\n' "$boot" > "$D/record"
reject
printf 'guard NFV_G_abcdef012345 0\niface wlan2;id\n' > "$D/record"
reject
printf 'route 4 %s abcdef012345 17900 17902 tun0\ndown wlan2 192.168.43.256/24\n' "$boot" > "$D/record"
reject
printf 'guard NFV_G_abcdef012345 0\niface wlan2\niface wlan2\n' > "$D/record"
reject
printf 'guard NFV_G_abcdef012345 0\niface asterisk0\n' > "$D/record"
reject
printf 'route 6 %s abcdef012345 17900 17902 tun0\ndown wlan2 fd00::/129\n' "$boot" > "$D/record"
reject
printf 'route 4 %s abcdef012345 17900 17902 tun0\n' "$boot" > "$D/record"
reject

# Exercise the cleanup executor against fakes, never the host firewall.
mkdir "$D/bin"
export MOCK_LOG="$D/commands" MOCK_SETTING="$D/setting" MOCK_BUSY="$D/busy"
export MOCK_RULE="$D/rule" MOCK_IP_FAIL="$D/ip-fail" MOCK_FW_FAIL="$D/fw-fail"
export MOCK_GUARD="$D/guard" MOCK_SETTING_FAIL="$D/setting-fail" MOCK_SETTING_STUCK="$D/setting-stuck"
cat > "$D/bin/ip" <<'EOF'
#!/bin/sh
printf 'ip %s\n' "$*" >> "$MOCK_LOG"
case "$*" in
    *"rule show")
        [ ! -f "$MOCK_IP_FAIL" ] || exit 1
        if [ -f "$MOCK_RULE" ]; then echo "17901: from all lookup 17900"; fi ;;
    *"route show table "*) if [ -f "$MOCK_BUSY" ]; then echo "192.0.2.0/24 dev foreign0"; fi ;;
esac
exit 0
EOF
cat > "$D/bin/iptables" <<'EOF'
#!/bin/sh
printf 'firewall %s\n' "$*" >> "$MOCK_LOG"
case " $* " in
    *" -C "*) exit 1;;
    *" -S NFV"*) exit 1;;
    *" -S "*)
        [ ! -f "$MOCK_FW_FAIL" ] || exit 1
        if [ -f "$MOCK_GUARD" ]; then echo "-A FORWARD -i wlan2 -m comment --comment NFV_G_abcdef012345 -j DROP"; fi ;;
esac
exit 0
EOF
cp "$D/bin/iptables" "$D/bin/ip6tables"
cat > "$D/bin/settings" <<'EOF'
#!/bin/sh
printf 'settings %s\n' "$*" >> "$MOCK_LOG"
case "$1" in
    get) [ ! -f "$MOCK_SETTING_FAIL" ] || exit 1; cat "$MOCK_SETTING";;
    delete) if [ ! -f "$MOCK_SETTING_STUCK" ]; then echo null > "$MOCK_SETTING"; fi;;
    put) if [ ! -f "$MOCK_SETTING_STUCK" ]; then printf '%s\n' "$4" > "$MOCK_SETTING"; fi;;
    *) exit 1;;
esac
EOF
chmod +x "$D/bin/"*
recover() { PATH="$D/bin:$PATH" sh "$SCRIPT" --recover "$D/record"; }
: > "$MOCK_LOG"
printf 'route 4 %s abcdef012345 17900 17902 tun0\ndown wlan2 192.168.43.0/24\n' "$boot" > "$D/record"
recover
grep -Fx 'ip -4 route del default dev tun0 table 17900' "$MOCK_LOG"
grep -Fx 'ip -4 rule del pref 17902 iif wlan2 lookup 17900' "$MOCK_LOG"
if grep -q 'ip .*flush' "$MOCK_LOG"; then exit 1; fi
touch "$MOCK_BUSY"
if recover; then echo "Accepted remaining foreign route" >&2; exit 1; fi
rm "$MOCK_BUSY"
printf 'route 6 %s abcdef012345 17900 17902 tun0\ndown wlan2 fd00::/64\n' "$boot" > "$D/record"
recover
grep -Fx 'ip -6 route del fd00::/64 dev wlan2 table 17900' "$MOCK_LOG"
printf 'guard NFV_G_abcdef012345 null\niface wlan2\n' > "$D/record"
echo 1 > "$MOCK_SETTING"
recover
test "$(cat "$MOCK_SETTING")" = null
grep -Fx 'settings delete global tether_offload_disabled' "$MOCK_LOG"
# A changed setting is not overwritten.
echo 0 > "$MOCK_SETTING"
recover
test "$(cat "$MOCK_SETTING")" = 0
# Missing proof of cleanup is a failure, not evidence of an empty table.
expect_failure() {
    if recover; then echo "Unconfirmed cleanup accepted: $1" >&2; exit 1; fi
}
printf 'route 4 %s abcdef012345 17900 17902 tun0\ndown wlan2 192.168.43.0/24\n' "$boot" > "$D/record"
touch "$MOCK_RULE"
expect_failure "remaining rule at adjacent priority"
rm "$MOCK_RULE"
touch "$MOCK_IP_FAIL"
expect_failure "rule listing failed"
rm "$MOCK_IP_FAIL"
touch "$MOCK_FW_FAIL"
expect_failure "firewall listing failed"
rm "$MOCK_FW_FAIL"
recover

# A record from a previous boot must not mutate the current kernel.
oldboot=00000000-0000-0000-0000-000000000000
if [ "$boot" = "$oldboot" ]; then oldboot=11111111-1111-1111-1111-111111111111; fi
printf 'route 4 %s abcdef012345 17900 17902 tun0\ndown wlan2 192.168.43.0/24\n' "$oldboot" > "$D/record"
: > "$MOCK_LOG"
recover
test ! -s "$MOCK_LOG"

# Restore offload only after both firewall families have been verified.
printf 'guard NFV_G_abcdef012345 0\niface wlan2\n' > "$D/record"
echo 1 > "$MOCK_SETTING"
touch "$MOCK_GUARD"
: > "$MOCK_LOG"
expect_failure "guard still present"
test "$(cat "$MOCK_SETTING")" = 1
if grep -q '^settings ' "$MOCK_LOG"; then exit 1; fi
rm "$MOCK_GUARD"
touch "$MOCK_SETTING_FAIL"
expect_failure "offload read failed"
rm "$MOCK_SETTING_FAIL"
echo unexpected > "$MOCK_SETTING"
expect_failure "invalid offload setting"
echo 1 > "$MOCK_SETTING"
touch "$MOCK_SETTING_STUCK"
expect_failure "offload restore not verified"
rm "$MOCK_SETTING_STUCK"
recover
test "$(cat "$MOCK_SETTING")" = 0
printf 'guard NFV_G_abcdef012345 1\niface wlan2\n' > "$D/record"
: > "$MOCK_LOG"
recover
if grep -q '^settings ' "$MOCK_LOG"; then exit 1; fi

# The full input is validated before any command is executed.
printf 'route 4 %s abcdef012345 17900 17902 tun0\ndown wlan2 192.168.43.0/24\ndown wlan2 192.168.43.0/24\n' "$boot" > "$D/record"
: > "$MOCK_LOG"
reject
expect_failure "duplicate route record"
test ! -s "$MOCK_LOG"
printf 'route 6 %s abcdef012345 17900 17902 tun0\niface wlan2\n' "$boot" > "$D/record"
reject
printf 'guard NFV_G_abcdef012345 0\niface wlan2\n' > "$D/record"
awk 'BEGIN {for (i=0;i<65536;i++) printf " "}' >> "$D/record"
reject

echo "Tether recovery record and mocked cleanup fixtures passed"

