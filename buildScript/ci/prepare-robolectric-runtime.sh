#!/usr/bin/env bash
# Prime the pinned Robolectric Android 14 or 15 runtime in its Maven layout.
set -euo pipefail
repo="${1:?Local Maven cache directory required}"
version="${2:-14-robolectric-10818077-i7}"
case "$version" in
    14-robolectric-10818077-i7|15-robolectric-12650502-i7) ;;
    *) echo "Unsupported Robolectric runtime version" >&2; exit 2 ;;
esac
relative="org/robolectric/android-all-instrumented/$version"
base="android-all-instrumented-$version"
dir="$repo/$relative"
mkdir -p "$dir"

verified() {
    local file="$1" expected
    [[ -s "$file" && -s "$file.sha512" ]] || return 1
    expected="$(tr -d '[:space:]' < "$file.sha512")"
    [[ "$expected" =~ ^[0-9a-fA-F]{128}$ ]] || return 1
    printf '%s  %s\n' "$expected" "$file" | sha512sum --check --status
}

if verified "$dir/$base.jar" && verified "$dir/$base.pom"; then
    echo "Robolectric $version runtime: verified cache hit"
    exit 0
fi

# Do not leave corrupt JARs visible to Robolectric's local resolver.
rm -f "$dir/$base.jar" "$dir/$base.pom" "$dir/$base.jar.sha512" "$dir/$base.pom.sha512"
tmp="$(mktemp -d "$dir/.download.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
download() {
    local name="$1" host
    for host in https://repo.maven.apache.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do
        rm -f "$tmp/$name"
        if curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
            --connect-timeout 20 --max-time 180 --retry 2 --retry-delay 20 --retry-max-time 240 \
            --output "$tmp/$name" "$host/$relative/$name"; then
            return 0
        fi
    done
    return 1
}
for name in "$base.pom" "$base.jar"; do
    download "$name.sha512"
    download "$name"
    verified "$tmp/$name" || { echo "Robolectric runtime checksum mismatch: $name" >&2; exit 1; }
done
# Publish the JAR last, only after both artifacts were verified.
for name in "$base.pom.sha512" "$base.pom" "$base.jar.sha512" "$base.jar"; do
    mv "$tmp/$name" "$dir/$name"
done
echo "Robolectric $version runtime: verified download"
