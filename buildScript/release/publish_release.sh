#!/usr/bin/env bash
# Publish only artifacts verified by the caller. Never delete a release or tag.
set -euo pipefail
: "${TAG:?}" "${GITHUB_SHA:?}" "${RELEASE_TITLE:?}" "${REPLACE_EXISTING:?}"
ref="refs/tags/$TAG"
# Read the exact remote ref; a nonzero transport error must not mean "missing".
remote=$(git ls-remote --refs origin "$ref")
old=""
if [[ -n "$remote" ]]; then
  old=$(cut -f1 <<< "$remote")
  [[ "$REPLACE_EXISTING" == true || "$old" == "$GITHUB_SHA" ]] ||
    { echo "Refusing to move an existing tag without explicit replacement" >&2; exit 1; }
fi
# The other spelling of this version must not exist.
other="v${TAG#v}"
[[ "$other" != "$TAG" ]] || other="${TAG#v}"
[[ -z "$(git ls-remote --refs origin "refs/tags/$other")" ]] ||
  { echo "Conflicting tag spelling: $other" >&2; exit 1; }

# Discover drafts as well as published releases, and fail on API errors.
find_release() {
  gh api --paginate "repos/$GITHUB_REPOSITORY/releases?per_page=100" |
    jq -s -c --arg tag "$TAG" '[.[][] | select(.tag_name == $tag)] |
      if length > 1 then error("Duplicate release records") else .[0] // null end'
}
record=$(find_release)
if [[ "$record" != null ]]; then
  [[ "$REPLACE_EXISTING" == true ]] ||
    { echo "Release exists; enable replace_existing" >&2; exit 1; }
  [[ "$(jq -r '.immutable // false' <<< "$record")" != true ]] ||
    { echo "GitHub immutable release cannot be replaced" >&2; exit 1; }
fi

# Compare-and-swap the tag only after the build and artifact checks succeeded.
# The explicit replacement flag permits moving it to the new built commit.
if [[ "$old" != "$GITHUB_SHA" ]]; then
  git push --force-with-lease="$ref:$old" origin "$GITHUB_SHA:$ref"
fi
notes=(--generate-notes)
if [[ -f "docs/release-${TAG#v}.md" ]]; then
  notes=(--notes-file "docs/release-${TAG#v}.md")
fi

# Create a draft first; if the API returns an ambiguous error, recover the draft
# rather than issuing another blind create request.
if [[ "$record" == null ]]; then
  if ! gh release create "$TAG" --draft --verify-tag --title "$RELEASE_TITLE" "${notes[@]}"; then
    record=$(find_release)
    [[ "$record" != null && "$(jq -r .draft <<< "$record")" == true ]] ||
      { echo "Release creation failed; no recoverable draft found" >&2; exit 1; }
  fi
fi
# Existing assets may be replaced only when the user explicitly enabled it.
upload_flags=()
if [[ "$REPLACE_EXISTING" == true ]]; then upload_flags=(--clobber); fi
gh release upload "$TAG" "$@" "${upload_flags[@]}"
# Compare every uploaded release asset against the local SHA-256 where available.
record=$(find_release)
[[ "$record" != null ]]
for file in "$@"; do
  name=$(basename "$file")
  size=$(wc -c < "$file" | tr -d ' ')
  digest="sha256:$(sha256sum "$file" | cut -d' ' -f1)"
  jq -e --arg name "$name" --argjson size "$size" --arg digest "$digest" \
    'any(.assets[]; .name == $name and .size == $size and .state == "uploaded" and
      (.digest == null or .digest == $digest))' <<< "$record" >/dev/null
done
gh release edit "$TAG" --title "$RELEASE_TITLE" --draft=false --latest
