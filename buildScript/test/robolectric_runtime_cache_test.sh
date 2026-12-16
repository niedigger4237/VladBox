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
echo "Robolectric cache policy: 4 scenarios passed"
