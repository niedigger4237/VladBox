#!/bin/bash

chmod -R 777 .build 2>/dev/null
rm -rf .build 2>/dev/null

if [ -z "$GOPATH" ]; then
    GOPATH=$(go env GOPATH)
fi

./sync_gomod.sh || exit 1

# Build both commands from the same checkout, and reuse only matching binaries.
source ../buildScript/lib/core/get_source_env.sh || exit 1
export PATH="$GOPATH/bin:$PATH"
compiler_matches_pin() {
    go version -m "$GOPATH/bin/$1-matsuri" 2>/dev/null |
        awk -v expected="vcs.revision=$GOMOBILE_REVISION" '
            $1 == "build" && $2 == expected { found = 1 }
            END { exit !found }
        '
}
if ! compiler_matches_pin gomobile || ! compiler_matches_pin gobind; then
    (
        set -e
        checkout="$(mktemp -d)"
        trap 'rm -rf "$checkout"' EXIT
        git init -q "$checkout"
        git -C "$checkout" fetch --quiet --depth 1 https://github.com/MatsuriDayo/gomobile.git "$GOMOBILE_REVISION"
        git -C "$checkout" checkout --quiet --detach FETCH_HEAD
        test "$(git -C "$checkout" rev-parse HEAD)" = "$GOMOBILE_REVISION"
        cd "$checkout"
        go build -buildvcs=true -o gomobile-matsuri ./cmd/gomobile
        go build -buildvcs=true -o gobind-matsuri ./cmd/gobind
        mkdir -p "$GOPATH/bin"
        install -m 0755 gomobile-matsuri gobind-matsuri "$GOPATH/bin/"
    ) || exit 1
fi
compiler_matches_pin gomobile && compiler_matches_pin gobind || exit 1
echo "GoMobile and GoBind revision: $GOMOBILE_REVISION"

GOBIND=gobind-matsuri gomobile-matsuri init
