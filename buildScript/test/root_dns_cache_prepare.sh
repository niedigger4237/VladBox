#!/bin/sh
# Host-only test of the ROOT cache preflight asset. Run in a root Linux
# container; this does not exercise Android, SELinux or asteriskd itself.
set -eu
[ "$(id -u)" = 0 ] || { echo 'Run in a root Linux test container' >&2; exit 77; }
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)"
P="$ROOT/app/src/main/assets/root/dns-cache-prepare.sh"
TEST_SHELL="${TEST_SHELL:-sh}"
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT HUP INT TERM
D="$T/nf-dns-cache-v1"
A="$(printf '%064d' 1)"
B="$(printf '%064d' 2)"
"$TEST_SHELL" -n "$P"; echo 'PASS syntax'
[ "$("$TEST_SHELL" "$P" "$D" '')" = memory ] && [ ! -e "$D" ]; echo 'PASS empty memory'
[ "$("$TEST_SHELL" "$P" "$D" "$A")" = persistent ]
[ "$(stat -c %a "$D")" = 700 ]; [ "$(stat -c %a "$D/cache.db")" = 600 ]; echo 'PASS create private'
printf saved > "$D/cache.db"
[ "$("$TEST_SHELL" "$P" "$D" "$A")" = persistent ]; [ "$(cat "$D/cache.db")" = saved ]; echo 'PASS same scope'
[ "$("$TEST_SHELL" "$P" "$D" "$A" 0 retain)" = retained ]; [ "$(cat "$D/cache.db")" = saved ]; echo 'PASS bypass retains warm store'
EMPTY="$T/empty/nf-dns-cache-v1"
mkdir -m 700 "$T/empty"
[ "$("$TEST_SHELL" "$P" "$EMPTY" "$A" 0 retain)" = retained ]; [ ! -e "$EMPTY" ]; echo 'PASS bypass does not allocate'
(
    flock -n -x 8
    if "$TEST_SHELL" "$P" "$D" "$B"; then exit 1; fi
    [ "$(cat "$D/cache.db")" = saved ]
) 8<>"$D/cache.db"; echo 'PASS locked DB'
[ "$("$TEST_SHELL" "$P" "$D" "$B" 0 retain)" = retained ]; [ ! -e "$D/cache.db" ]; [ ! -e "$D/scope" ]; echo 'PASS bypass honors clear/core fence'
[ "$("$TEST_SHELL" "$P" "$D" "$A")" = persistent ]; printf saved > "$D/cache.db"
(
    flock -n -x 9
    if "$TEST_SHELL" "$P" "$D" ''; then exit 1; fi
) 9<>"$D/lease"; echo 'PASS locked lease'
[ "$("$TEST_SHELL" "$P" "$D" "$B")" = persistent ]; [ ! -s "$D/cache.db" ]
[ "$(cat "$D/scope")" = "$B" ]; echo 'PASS scope reset'
truncate -s 33554433 "$D/cache.db"
[ "$("$TEST_SHELL" "$P" "$D" "$B")" = persistent ]; [ ! -s "$D/cache.db" ]; echo 'PASS size reset'
[ "$("$TEST_SHELL" "$P" "$D" '')" = memory ]; [ ! -e "$D/cache.db" ]; [ ! -e "$D/scope" ]; echo 'PASS clear'
printf untouched > "$T/foreign"; chmod 600 "$T/foreign"
ln -s "$T/foreign" "$D/cache.db"
if "$TEST_SHELL" "$P" "$D" "$A"; then exit 1; fi
[ "$(cat "$T/foreign")" = untouched ]; echo 'PASS symlink refusal'
rm "$D/cache.db"; ln "$T/foreign" "$D/cache.db"
if "$TEST_SHELL" "$P" "$D" "$A"; then exit 1; fi
[ "$(cat "$T/foreign")" = untouched ]; echo 'PASS hardlink refusal'
if "$TEST_SHELL" "$P" "$D" abc; then exit 1; fi
echo 'PASS invalid scope'

# The migrated parent is app-owned; the cache directory stays root-owned.
mkdir -m 700 "$T/app"
chown 12345 "$T/app"
D2="$T/app/nf-dns-cache-v1"
[ "$("$TEST_SHELL" "$P" "$D2" "$A" 12345)" = persistent ]
[ "$(stat -c '%u:%a' "$D2")" = '0:700' ]
if "$TEST_SHELL" "$P" "$D2" "$A" 12346; then exit 1; fi
echo 'PASS app-owned parent and owner mismatch'

# Diagnostic protocol: only fixed status tokens, and failures remain nonzero.
expect_error() {
    expected="$1"; shift
    if output="$("$TEST_SHELL" "$P" "$@")"; then
        echo "Expected failure: $expected" >&2; exit 1
    fi
    [ "$output" = "error:$expected" ]
}
expect_error base_owner "$D2" "$A" 12346
expect_error invalid_scope "$D2" abc 12345
# Absent disk cache is normal in memory mode.
D3="$T/app/nf-dns-cache-v1"
[ "$("$TEST_SHELL" "$P" "$D3" '' 12345)" = memory ]
[ ! -e "$D3/cache.db" ]
expect_error db_invalid "$D" "$A"
(
    flock -n -x 9
    expect_error lease_lock "$D3" "$A" 12345
) 9<>"$D3/lease"
echo 'PASS non-sensitive status and memory fallback'

# Test permission digits independently of the shell's numeric base convention.
# Exercise Android-style mksh as well as the host POSIX shell in CI.
for mode in 700 750 755 1700 2700; do
    chmod "$mode" "$T/app"
    [ "$("$TEST_SHELL" "$P" "$D2" '' 12345)" = memory ]
done
for mode in 720 702 770 777 1730 2702; do
    chmod "$mode" "$T/app"
    expect_error base_mode "$D2" '' 12345
    expect_error base_mode "$D2" "$A" 12345
done
chmod 700 "$T/app"
echo 'PASS portable parent permission check'
