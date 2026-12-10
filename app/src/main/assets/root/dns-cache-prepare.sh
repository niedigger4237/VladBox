#!/system/bin/sh
# Only invoked after verified app-owned ROOT supervisor/boot monitor handoff.
# The native bbolt lock is checked even after shutdown verification.
set -eu
umask 077
# Stable, non-sensitive status tokens; never print paths, scope or shell stderr.
fail() {
    printf 'error:%s\n' "$1"
    exit 1
}
dir="$1"
scope="$2"
base_owner="${3:-0}"
operation="${4:-prepare}"
case "$operation" in prepare) ;; retain) [ -n "$scope" ] || fail invalid_scope ;; *) fail invalid_operation ;; esac
case "$base_owner" in ''|*[!0-9]*) fail invalid_owner;; esac
limit=33554432
[ "$(id -u)" = 0 ] || fail root_required
case "$dir" in /*/nf-dns-cache-v1) ;; *) fail invalid_path ;; esac
case "$scope" in "" ) ;; *[!0-9a-f]* ) fail invalid_scope ;; *) [ "${#scope}" -eq 64 ] || fail invalid_scope ;; esac
base="$(dirname "$dir")"
[ -d "$base" ] && [ ! -L "$base" ] || fail base_directory
[ "$(stat -c %u "$base")" = "$base_owner" ] || fail base_owner
base_mode="$(stat -c %a "$base")" || fail base_stat
# Android mksh need not interpret leading zeroes as octal. Inspect the
# permission digits directly, retaining the no group/other write policy.
case "$base_mode" in
    [0-7][0-7][0-7]|[0-7][0-7][0-7][0-7]) ;;
    *) fail base_mode ;;
esac
case "$base_mode" in
    *[2367]?|*[2367]) fail base_mode ;;
esac
if [ ! -e "$dir" ] && [ ! -L "$dir" ]; then
    if [ "$operation" = retain ]; then echo retained; exit 0; fi
    if [ -z "$scope" ]; then echo memory; exit 0; fi
    mkdir -m 700 "$dir" || fail cache_mkdir
fi
[ -d "$dir" ] && [ ! -L "$dir" ] || fail cache_directory
[ "$(stat -c '%u:%a' "$dir")" = '0:700' ] || fail cache_permissions
command -v flock >/dev/null 2>&1 || fail flock_missing
safe_file() {
    [ -f "$1" ] && [ ! -L "$1" ] &&
        [ "$(stat -c '%u:%a:%h' "$1")" = '0:600:1' ]
}
create_file() {
    (set -C; : > "$1") && safe_file "$1"
}
lease="$dir/lease"
if [ ! -e "$lease" ] && [ ! -L "$lease" ]; then create_file "$lease" || fail lease_create; fi
safe_file "$lease" || fail lease_invalid
(
    flock -n -x 9 || fail lease_lock
    db="$dir/cache.db"
    marker="$dir/scope"
    previous=''
    if [ -e "$marker" ] || [ -L "$marker" ]; then
        safe_file "$marker" || fail marker_invalid
        [ "$(stat -c %s "$marker")" -le 64 ] || fail marker_size
        previous="$(cat "$marker")" || fail marker_read
    fi
    if [ -e "$db" ] || [ -L "$db" ]; then
        safe_file "$db" || fail db_invalid
        (
            flock -n -x 8 || fail db_lock
            size="$(stat -c %s "$db")" || fail db_stat
            if [ -z "$scope" ] || [ "$previous" != "$scope" ] || [ "$size" -gt "$limit" ]; then
                rm -- "$db" || fail db_remove
            fi
        ) 8<>"$db" || exit 1
    fi
    if [ "$operation" = retain ]; then
        # A bypassed profile must not allocate a database or publish a new marker.
        # A changed clear/core fence still invalidates any previous store.
        if [ "$previous" != "$scope" ]; then
            rm -f -- "$marker" || fail marker_remove
        fi
        sync -f "$dir" || fail cache_sync
        echo retained
        exit 0
    fi
    if [ -z "$scope" ]; then
        rm -f -- "$marker" || fail marker_remove
        sync -f "$dir" || fail cache_sync
        echo memory
        exit 0
    fi
    if [ ! -e "$db" ] && [ ! -L "$db" ]; then create_file "$db" || fail db_create; fi
    safe_file "$db" || fail db_invalid
    if [ "$previous" != "$scope" ]; then
        tmp="$dir/scope.new"
        if [ -e "$tmp" ] || [ -L "$tmp" ]; then safe_file "$tmp" || fail temporary_invalid; rm -- "$tmp" || fail temporary_remove; fi
        (set -C; printf '%s' "$scope" > "$tmp") || fail temporary_create
        safe_file "$tmp" || fail temporary_invalid
        mv -f -- "$tmp" "$marker" || fail marker_rename
    fi
    sync -f "$dir" || fail cache_sync
    echo persistent
) 9<>"$lease"
