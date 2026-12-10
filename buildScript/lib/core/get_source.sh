#!/bin/bash
# Fetch immutable snapshots into dedicated directories. Never reset or patch
# another checkout, and never mutate the module cache.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd -P)"
source "$ROOT/buildScript/lib/core/get_source_env.sh"
export GOTOOLCHAIN=local GOWORK=off
fetch_pin() {
  local url="$1" sha="$2" dest="$3" stage
  if [ ! -e "$dest" ]; then
    stage="$(mktemp -d "$(dirname "$dest")/.nf-source.XXXXXX")"
    if ! (git -C "$stage" init -q && git -C "$stage" remote add origin "$url" &&
          git -C "$stage" fetch --depth=1 origin "$sha" &&
          git -C "$stage" checkout --detach -q FETCH_HEAD &&
          test "$(git -C "$stage" rev-parse HEAD)" = "$sha"); then
      rm -rf "$stage"
      return 1
    fi
    mv -T "$stage" "$dest"
  fi
  test -d "$dest/.git"
  test "$(git -C "$dest" remote get-url origin)" = "$url"
  test "$(git -C "$dest" rev-parse HEAD)" = "$sha"
  test -z "$(git -C "$dest" status --porcelain --untracked-files=all)"
}
fetch_pin "$NF_CORE_REPO" "$NF_CORE_COMMIT" "$NF_CORE_CHECKOUT"
bash "$NF_CORE_CHECKOUT/buildScript/december/check-source.sh"
grep -Fx "sing-box-tag=$SING_BOX_TAG" "$NF_CORE_SOURCE/PROVENANCE.txt"
grep -Fx "sing-box=$SING_BOX_COMMIT" "$NF_CORE_SOURCE/PROVENANCE.txt"
grep -Fx "utls=$UTLS_COMMIT" "$NF_CORE_SOURCE/PROVENANCE.txt"
if [ "${NF_HOST_REGRESSION:-0}" != 1 ]; then
  fetch_pin https://github.com/MatsuriDayo/libneko.git "$COMMIT_LIBNEKO" "$NF_LIBNEKO_CHECKOUT"
fi
printf 'Pinned NF-Core %s\n' "$NF_CORE_COMMIT"
