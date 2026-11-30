#!/system/bin/sh
# Called only after migration, verified old STOPPED/no state, new ROOT readiness
# and publication of the new boot snapshot. Delete only enumerated owned files.
set -eu
umask 077
old=$1
new=$2
[ "$(id -u)" = 0 ] || exit 1
[ "$old" = /data/adb/nekobox ] || exit 1
case "$new" in /*/files/niefiggerhub) ;; *) exit 1;; esac
if [ ! -e "$old" ] && [ ! -L "$old" ]; then echo retired; exit 0; fi
[ -d "$old" ] && [ ! -L "$old" ] && [ "$(stat -c %u "$old")" = 0 ] || exit 1
[ -f "$new/recovery/.legacy-recovery-v1" ] || exit 1
# Do not remove files if a legacy binary or monitor still has an old path
# as a command-line argument. Never signal or kill those processes.
for proc in /proc/[0-9]*/cmdline; do
    # The cleanup process itself receives the old path as an argument.
    [ "$proc" != "/proc/$$/cmdline" ] || continue
    [ -r "$proc" ] || continue
    if tr '\000' '\n' < "$proc" 2>/dev/null | awk -v p="$old" '$0==p || index($0,p"/")==1 {found=1} END{exit !found}'; then exit 1; fi
done
# Validate all directories before touching any entries.
for d in run run/logs bin boot tether-recovery nf-dns-cache-v1 cores; do
    dir="$old/$d"
    if [ -e "$dir" ] || [ -L "$dir" ]; then
        [ -d "$dir" ] && [ ! -L "$dir" ] && [ "$(stat -c %u "$dir")" = 0 ] || exit 1
    fi
done
[ ! -e "$old/boot/ready" ] && [ ! -L "$old/boot/ready" ] || exit 1
for f in ipv4 ipv6 guard; do
    [ ! -e "$old/tether-recovery/$f" ] && [ ! -L "$old/tether-recovery/$f" ] || exit 1
done
safe_file() {
    [ -f "$1" ] && [ ! -L "$1" ] && [ "$(stat -c '%u:%h' "$1")" = '0:1' ]
}
remove_known() {
    for f in "$@"; do
        if [ -e "$f" ] || [ -L "$f" ]; then
            safe_file "$f" && rm -- "$f" || return 1
        fi
    done
}
# Hold all existing legacy locks throughout retirement. Use read-only opens,
# never recreate an old directory or a missing lock.
for lock in "$old/boot/monitor.lock" "$old/tether-recovery/lock" "$old/nf-dns-cache-v1/lease" "$old/nf-dns-cache-v1/cache.db"; do
    if [ -e "$lock" ] || [ -L "$lock" ]; then safe_file "$lock" || exit 1; fi
done
bootlock="$old/boot/monitor.lock"; [ -f "$bootlock" ] || bootlock=/dev/null
watchlock="$old/tether-recovery/lock"; [ -f "$watchlock" ] || watchlock=/dev/null
cachelock="$old/nf-dns-cache-v1/lease"; [ -f "$cachelock" ] || cachelock=/dev/null
dblock="$old/nf-dns-cache-v1/cache.db"; [ -f "$dblock" ] || dblock=/dev/null
(
    [ "$bootlock" = /dev/null ] || flock -n -x 9 || exit 1
    [ "$watchlock" = /dev/null ] || flock -n -x 8 || exit 1
    [ "$cachelock" = /dev/null ] || flock -n -x 7 || exit 1
    [ "$dblock" = /dev/null ] || flock -n -x 6 || exit 1
    [ ! -e "$old/boot/ready" ] || exit 1
    for f in ipv4 ipv6 guard; do [ ! -e "$old/tether-recovery/$f" ] || exit 1; done
    # Never recursively delete the tree. Leave unknown journals and files.
    for f in "$old/run"/asteriskd.state "$old/run"/config.json "$old/run"/asteriskd.json; do
        if [ -e "$f" ]; then safe_file "$f" || exit 1; fi
    done
    for n in sing-box.log asteriskd.log error.log tun2socks.log asteriskd.out boot.out boot-tether.log; do
        remove_known "$old/run/logs/$n" || exit 1
    done
    for n in config.json asteriskd.json runtime-config.json runtime-asteriskd.json tun-template.json daemon-template.json tether-policy downstream-status manual-owner; do
        remove_known "$old/boot/$n" || exit 1
    done
    for n in libasteriskd.so libhevtun.so libbpf2socks.so libbpf-matcher.so libsingbox.so boot-tether-monitor.sh tether-crash-watchdog.sh tether-crash-recovery.sh; do
        remove_known "$old/bin/$n" || exit 1
    done
    for n in lease ready release complete incomplete recovered-ipv4 recovered-ipv6 recovered-guard; do
        remove_known "$old/tether-recovery/$n" || exit 1
    done
    remove_known "$old/nf-dns-cache-v1/cache.db" "$old/nf-dns-cache-v1/scope" || exit 1
    # Preserve unmatched downloaded cores; only retire exact copies.
    for dir in "$old/cores/"*; do
        [ -d "$dir" ] && [ ! -L "$dir" ] || continue
        label=${dir##*/}
        case "$label" in ''|[!A-Za-z0-9]*|*[!A-Za-z0-9._-]*) continue;; esac
        src="$dir/sing-box"; dst="$new/cores/$label/sing-box"
        if safe_file "$src" && safe_file "$dst" && cmp -s "$src" "$dst"; then
            rm -- "$src"; rmdir "$dir" 2>/dev/null || true
        fi
    done
    for n in current previous; do
        src="$old/$n"; dst="$new/$n"
        if safe_file "$src" && safe_file "$dst" && cmp -s "$src" "$dst"; then rm -- "$src"; fi
    done
    # Obsolete consent is no longer authoritative; remove it only once
    # no downloaded legacy core/selection remains.
    if [ ! -e "$old/current" ] && [ ! -e "$old/previous" ] &&
        { [ ! -d "$old/cores" ] || [ -z "$(ls -A "$old/cores")" ]; }; then
        remove_known "$old/external-opt-in-v1" || exit 1
    fi
    # Keep state/config when unrecognized runtime recovery artifacts exist.
    if [ -d "$old/run" ]; then
        unknown=0
        for f in "$old/run/"* "$old/run/".*; do
            [ -e "$f" ] || [ -L "$f" ] || continue
            case "${f##*/}" in .|..|logs|config.json|asteriskd.json|asteriskd.state) ;; *) unknown=1;; esac
        done
        if [ "$unknown" = 0 ]; then
            remove_known "$old/run/config.json" "$old/run/asteriskd.json" "$old/run/asteriskd.state" || exit 1
        fi
    fi
    # Old paths are retired and cannot be armed by the new app.
    remove_known "$old/boot/monitor.lock" "$old/tether-recovery/lock" "$old/nf-dns-cache-v1/lease" || exit 1
) 9<"$bootlock" 8<"$watchlock" 7<"$cachelock" 6<"$dblock"
for d in run/logs run boot bin tether-recovery nf-dns-cache-v1 cores; do
    rmdir "$old/$d" 2>/dev/null || true
done
if rmdir "$old" 2>/dev/null; then echo retired; else echo retained; fi
