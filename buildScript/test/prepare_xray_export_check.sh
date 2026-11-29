#!/usr/bin/env bash
# Install only pinned upstream release binaries on the CI host, never in the APK.
set -euo pipefail
: "${RUNNER_TEMP:?GitHub Actions runner temp directory required}"
: "${GITHUB_ENV:?GitHub Actions environment file required}"
root="$RUNNER_TEMP/xray-export-check"
mkdir -p "$root"

install_core() {
  local label="$1" tag="$2" expected="$3" dir
  dir="$root/$label"
  mkdir -p "$dir"
  local base="https://github.com/XTLS/Xray-core/releases/download/$tag/Xray-linux-64.zip"
  curl --fail --silent --show-error --location --retry 3 --connect-timeout 20 --max-time 180 "$base" -o "$dir/core.zip"
  # The older release predates GitHub's asset digest metadata. Verify it
  # against the SHA-256 sidecar published alongside the upstream release.
  if [[ -z "$expected" ]]; then
    curl --fail --silent --show-error --location --retry 3 --connect-timeout 20 --max-time 60 "$base.dgst" -o "$dir/core.zip.dgst"
    expected=$(python3 - "$dir/core.zip.dgst" <<'PY'
import re
import sys
from pathlib import Path
lines = Path(sys.argv[1]).read_text().splitlines()
hashes = {
    value.lower() for line in lines
    if re.search(r"sha(?:2[-_ ]?)?[-_ ]?256", line, re.I)
    for value in re.findall(r"(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])", line)
}
if len(hashes) != 1:
    raise SystemExit("Cannot identify unique SHA-256 in upstream digest")
print(hashes.pop())
PY
)
  fi
  printf '%s  %s\n' "$expected" "$dir/core.zip" | sha256sum -c -
  unzip -q -o "$dir/core.zip" xray -d "$dir"
  chmod 0755 "$dir/xray"
  "$dir/xray" version
}
install_core legacy v25.3.6 ""
install_core modern v26.10.31 "e4bd9119f50ae7c41658b1abd0679ae06f98bd864a2907ff33f2f2cf7081b214"
printf 'XRAY_LEGACY_BIN=%s\nXRAY_MODERN_BIN=%s\n' "$root/legacy/xray" "$root/modern/xray" >> "$GITHUB_ENV"
