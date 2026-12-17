#!/usr/bin/env bash
set -euo pipefail
script="$(cd "$(dirname "$0")/.." && pwd)/ci/prepare-robolectric-runtime.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/bin" "$tmp/source"
export FIXTURE="$tmp/source" CALLS="$tmp/calls"
base=android-all-instrumented-14-robolectric-10818077-i7
for ext in jar pom; do
    printf 'test fixture %s\n' "$ext" > "$FIXTURE/$base.$ext"
    sha512sum "$FIXTURE/$base.$ext" | cut -d ' ' -f1 > "$FIXTURE/$base.$ext.sha512"
done
cat > "$tmp/bin/curl" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
out=""
url=""
while (( $# )); do
    case "$1" in
        --output) out="$2"; shift 2 ;;
        https://*) url="$1"; shift ;;
        *) shift ;;
    esac
done
printf '%s\n' "$url" >> "$CALLS"
if [[ "${MIRROR_ONLY:-0}" == 1 && "$url" == https://repo.maven.apache.org/* ]]; then exit 22; fi
cp "$FIXTURE/${url##*/}" "$out"
EOF
chmod +x "$tmp/bin/curl"
export PATH="$tmp/bin:$PATH"
repo="$tmp/maven"
dir="$repo/org/robolectric/android-all-instrumented/14-robolectric-10818077-i7"
bash "$script" "$repo"
[[ "$(wc -l < "$CALLS")" == 4 ]]
bash "$script" "$repo"
[[ "$(wc -l < "$CALLS")" == 4 ]]
printf corrupt > "$dir/$base.jar"
MIRROR_ONLY=1 bash "$script" "$repo"
[[ "$(wc -l < "$CALLS")" == 12 ]]
cmp "$dir/$base.jar" "$FIXTURE/$base.jar"
rm "$dir/$base.jar"
printf corrupt > "$FIXTURE/$base.jar"
if bash "$script" "$repo"; then echo "Expected checksum failure" >&2; exit 1; fi
[[ ! -e "$dir/$base.jar" ]]
# The Android 15 fixture uses the same downloader and verification path.
version15=15-robolectric-12650502-i7
base15=android-all-instrumented-$version15
for ext in jar pom; do
    printf 'Android 15 test fixture %s\n' "$ext" > "$FIXTURE/$base15.$ext"
    sha512sum "$FIXTURE/$base15.$ext" | cut -d ' ' -f1 > "$FIXTURE/$base15.$ext.sha512"
done
before="$(wc -l < "$CALLS")"
bash "$script" "$repo" "$version15"
[[ "$(wc -l < "$CALLS")" == "$((before+4))" ]]
dir15="$repo/org/robolectric/android-all-instrumented/$version15"
cmp "$dir15/$base15.jar" "$FIXTURE/$base15.jar"
bash "$script" "$repo" "$version15"
[[ "$(wc -l < "$CALLS")" == "$((before+4))" ]]
if bash "$script" "$repo" unsupported; then echo "Expected version rejection" >&2; exit 1; fi
echo "Robolectric cache policy: 7 scenarios passed"
