#!/usr/bin/env bash
# Retry only a Maven Central dependency-resolution rate limit in CI.
set -euo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3; do
    set +e
    ./gradlew "$@" 2>&1 | tee "$log"
    status=${PIPESTATUS[0]}
    set -e
    if (( status == 0 )); then exit 0; fi
    if [[ "${GITHUB_REF:-}" == refs/heads/experiment/wireguard-handshake-detour || "${GITHUB_REF:-}" == refs/heads/experiment/masque-handshake-detour ]]; then
        grep -E '^e: file:.*(kt|java):[0-9]+:|\.java:[0-9]+: error:' "$log" | head -15 | cut -c1-260 |
            while read -r line; do echo "::error title=Compile::$line"; done || true
    fi
    if (( attempt == 3 )); then exit "$status"; fi
    # Do not retry a source/compiler/test failure, even alongside an unrelated warning.
    if ! grep -Eq 'Could not resolve|Could not get resource' "$log" ||
       ! grep -Eq 'https://repo\.maven\.apache\.org/.*Received status code 429' "$log" ||
       grep -Eq '^e: |Compilation error|There were failing tests|[0-9]+ tests completed, [1-9][0-9]* failed| > .* FAILED' "$log"; then
        exit "$status"
    fi
    delay=$((attempt * 45))
    echo "Maven Central rate limit; retry $((attempt + 1))/3 after ${delay}s" >&2
    sleep "$delay"
done
