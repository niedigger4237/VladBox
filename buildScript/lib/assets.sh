#!/bin/bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
ASSET_DIR="$ROOT/app/src/main/assets/sing-box"
RULESET_DIR="$ASSET_DIR/rule-set"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

# Hub 1.1 reuses the SRS bytes from the physically accepted S22 Preview.
# Preview and subsequent releases keep the normal rolling sources.
SRS_SNAPSHOT=""
release_version="${HUB_SRS_RELEASE_VERSION:-}"
if [[ "${release_version#v}" == 1.1 ]]; then
  SRS_SNAPSHOT="$ROOT/buildScript/rules/release/1.1.tsv"
  test -s "$SRS_SNAPSHOT"
fi

snapshot_revision() {
  awk -F '\t' -v repo="$1" '
    index($2, "/" repo "/") {
      if (revision != "" && revision != $3) exit 1
      revision = $3
    }
    END { if (revision == "") exit 1; print revision }
  ' "$SRS_SNAPSHOT"
}

mkdir -p "$ASSET_DIR" "$RULESET_DIR"

record_source() {
  printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$TMP_DIR/srs-sources.tsv"
}

# Download only official binary sing-box Rule Sets (.srs). No legacy MMDB databases.
clone_rule_sets() { # <repo> <prefix>
  local repo="$1"
  local prefix="$2"
  local checkout="$TMP_DIR/${prefix}-source"
  local commit

  if [[ -n "$SRS_SNAPSHOT" ]]; then
    commit="$(snapshot_revision "SagerNet/$repo")"
    git init -q "$checkout"
    git -C "$checkout" fetch --quiet --depth 1 "https://github.com/SagerNet/$repo.git" "$commit"
    git -C "$checkout" checkout --quiet --detach FETCH_HEAD
    test "$(git -C "$checkout" rev-parse HEAD)" = "$commit"
  else
    git clone --quiet --depth 1 --single-branch --branch rule-set \
      "https://github.com/SagerNet/$repo.git" "$checkout"
    commit="$(git -C "$checkout" rev-parse HEAD)"
  fi

  shopt -s nullglob
  local files=("$checkout"/*.srs)
  shopt -u nullglob
  if (( ${#files[@]} == 0 )); then
    echo "No .srs files found in SagerNet/$repo rule-set branch" >&2
    return 1
  fi

  # Bundle only a small, predictable offline starter set. Additional SRS
  # files can be downloaded on demand from the Assets screen.
  local wanted=()
  if [[ "$prefix" == geoip ]]; then
    wanted=(geoip-ru.srs geoip-private.srs)
  else
    wanted=(geosite-category-gov-ru.srs geosite-private.srs geosite-category-ads-all.srs
            geosite-yandex.srs geosite-mailru.srs geosite-vk.srs
            geosite-google.srs geosite-youtube.srs geosite-telegram.srs
            geosite-discord.srs geosite-openai.srs)
  fi

  for name in "${wanted[@]}"; do
    if [[ ! -f "$checkout/$name" ]]; then
      if [[ "$name" == "geoip-ru.srs" ]]; then
        echo "Missing required RU Rule Set: $repo/$name" >&2
        return 1
      fi
      echo "Optional starter Rule Set unavailable: $repo/$name" >&2
      continue
    fi
    local file="$checkout/$name"
    local base
    base="$(basename "$file")"
    [[ "$base" == "$prefix-"*.srs ]] || {
      echo "Unexpected Rule Set name: $base" >&2
      return 1
    }
    [[ "$(git hash-object --no-filters "$file")" == "$(git -C "$checkout" rev-parse "$commit:$base")" ]] || {
      echo "SRS differs from upstream Git blob: $repo/$base" >&2
      return 1
    }
    record_source "$base" "https://raw.githubusercontent.com/SagerNet/$repo/$commit/$base" "$commit"
    install -m 0644 "$file" "$RULESET_DIR/$base"
    printf '%s\n' "https://raw.githubusercontent.com/SagerNet/$repo/rule-set/$base" > "$RULESET_DIR/${base%.srs}.source-url.txt"
    printf 'SagerNet @ %s\n' "$commit" > "$RULESET_DIR/${base%.srs}.version.txt"
  done
  printf '%s' "$commit"
}

# Additional RU categories published as binary SRS by RunetFreedom.
# Keep category-ru (Russian services), blocked domains, and RU-only services
# distinct: these lists have different routing semantics.
fetch_runetfreedom_srs() { # <kind> <name>
  local kind="$1" name="$2"
  local path="sing-box/rule-set-$kind/$name"
  local target="$RULESET_DIR/$name"
  local source="$RUNET_RAW/$RUNET_COMMIT/$path"
  curl --fail --location --silent --show-error --retry 3 --retry-delay 2 \
    --proto '=https' --proto-redir '=https' --connect-timeout 10 --max-time 60 \
    --max-redirs 5 --max-filesize 33554432 \
    "$source" -o "$target"
  [[ -s "$target" && "$(head -c 3 "$target")" == "SRS" ]] || {
    echo "Missing or invalid RunetFreedom SRS: $name" >&2
    return 1
  }
  record_source "$name" "$source" "$RUNET_COMMIT"
  printf '%s\n' "$RUNET_RAW/release/$path" > "$RULESET_DIR/${name%.srs}.source-url.txt"
  printf 'RunetFreedom (release branch)\n' > "$RULESET_DIR/${name%.srs}.version.txt"
}

fetch_runetfreedom_ru_sets() {
  local name kind
  local ru_sets=(
    "geosite:geosite-category-ru.srs"
    "geosite:geosite-ru-blocked.srs"
    "geosite:geosite-ru-blocked-all.srs"
    "geosite:geosite-ru-available-only-inside.srs"
    "geoip:geoip-ru-blocked.srs"
    "geoip:geoip-ru-blocked-community.srs"
  )
  for item in "${ru_sets[@]}"; do
    kind="${item%%:*}"
    name="${item#*:}"
    echo "Fetching required RU Rule Set: $name"
    fetch_runetfreedom_srs "$kind" "$name"
  done
}

# Ensure all Default Route SRS assets are packaged by the existing RU pipeline.
fetch_default_route_sets() {
  local entry kind name target
  local required=(
    "geosite:geosite-category-ads-all.srs"
    "geoip:geoip-ru.srs"
    "geoip:geoip-private.srs"
    "geosite:geosite-category-gov-ru.srs"
    "geosite:geosite-category-ru.srs"
    "geosite:geosite-yandex.srs"
    "geosite:geosite-mailru.srs"
    "geosite:geosite-vk.srs"
    "geosite:geosite-private.srs"
  )
  for entry in "${required[@]}"; do
    kind="${entry%%:*}"
    name="${entry#*:}"
    target="$RULESET_DIR/$name"
    if [[ -s "$target" && "$(head -c 3 "$target")" == "SRS" ]]; then continue; fi
    echo "Fetching missing Default SRS: $name"
    fetch_runetfreedom_srs "$kind" "$name"
  done
}

# Compile NieFigger Hub's mandatory Russian TLD rule set into a genuine sing-box SRS.
# The JSON source is kept in git; the binary is built for each APK.
compile_ru_suffixes() {
  local path="buildScript/rules/geosite-ru-suffixes.json"
  local source="$ROOT/$path"
  local revision
  revision="$(git -C "$ROOT" rev-parse HEAD)"
  [[ "$(git hash-object --no-filters "$source")" == "$(git -C "$ROOT" rev-parse "$revision:$path")" ]] || {
    echo "Commit $path before building its SRS so the source revision is verifiable" >&2
    return 1
  }
  local output="$RULESET_DIR/geosite-ru-suffixes.srs"
  command -v go >/dev/null || {
    echo "Go is required to compile the mandatory RU suffix SRS" >&2
    return 1
  }
  (
    cd "$TMP_DIR"
    GOBIN="$TMP_DIR/bin" go install github.com/sagernet/sing-box/cmd/sing-box@v1.12.0
  )
  "$TMP_DIR/bin/sing-box" rule-set compile --output "$output" "$source"
  record_source "geosite-ru-suffixes.srs" "https://github.com/niedigger4237/VladBox/blob/$revision/$path" "$revision"
  printf 'Local build (RU suffixes)\n' > "$RULESET_DIR/geosite-ru-suffixes.version.txt"
  [[ -s "$output" && "$(head -c 3 "$output")" == "SRS" ]] || {
    echo "Failed to compile valid geosite-ru-suffixes.srs" >&2
    return 1
  }
}

# Remove stale legacy databases and old SRS files before packaging a clean snapshot.
rm -f "$ASSET_DIR/geoip.db" "$ASSET_DIR/geosite.db" \
  "$ASSET_DIR/geoip.db.xz" "$ASSET_DIR/geosite.db.xz" \
  "$ASSET_DIR/geoip.version.txt" "$ASSET_DIR/geosite.version.txt"
rm -f "$RULESET_DIR"/*.srs "$RULESET_DIR"/*.source-url.txt "$RULESET_DIR"/*.version.txt "$RULESET_DIR/manifest.txt" \
  "$RULESET_DIR/checksums.txt" "$RULESET_DIR/version.txt" "$RULESET_DIR/provenance.tsv"

GEOIP_COMMIT="$(clone_rule_sets sing-geoip geoip)"
GEOSITE_COMMIT="$(clone_rule_sets sing-geosite geosite)"
RUNET_REPO="runetfreedom/russia-v2ray-rules-dat"
RUNET_RAW="https://raw.githubusercontent.com/$RUNET_REPO"
if [[ -n "$SRS_SNAPSHOT" ]]; then
  RUNET_COMMIT="$(snapshot_revision "$RUNET_REPO")"
else
  RUNET_COMMIT="$(git ls-remote --exit-code "https://github.com/$RUNET_REPO.git" refs/heads/release | cut -f1)"
fi
[[ "$RUNET_COMMIT" =~ ^[0-9a-f]{40}$ ]] || {
  echo "Unable to resolve RunetFreedom release revision" >&2
  exit 1
}
fetch_runetfreedom_ru_sets
fetch_default_route_sets
compile_ru_suffixes
python3 "$ROOT/buildScript/test/check_srs_envelope.py" "$RULESET_DIR"/*.srs
(
  cd "$RULESET_DIR"
  find . -maxdepth 1 -type f -name '*.srs' -printf '%f\n' | sort > manifest.txt
  sha256sum ./*.srs | sed 's#  ./#  #' > checksums.txt
)
printf 'geoip=%s\ngeosite=%s\nrunetfreedom=release\n' "$GEOIP_COMMIT" "$GEOSITE_COMMIT" > "$RULESET_DIR/version.txt"
python3 "$ROOT/buildScript/test/verify_srs_manifest.py" prepare "$RULESET_DIR" "$TMP_DIR/srs-sources.tsv"
if [[ -n "$SRS_SNAPSHOT" ]]; then
  # The source revision of our local JSON may advance. Compare the complete
  # set of payload names, hashes and sizes to the accepted APK.
  diff -u <(cut -f1,4,5 "$SRS_SNAPSHOT" | LC_ALL=C sort) \
    <(cut -f1,4,5 "$RULESET_DIR/provenance.tsv" | LC_ALL=C sort)
fi
echo "Packaged $(wc -l < "$RULESET_DIR/manifest.txt") SRS files"
