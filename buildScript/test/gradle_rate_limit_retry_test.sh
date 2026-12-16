#!/usr/bin/env bash
set -euo pipefail
wrapper="$(cd "$(dirname "$0")/.." && pwd)/ci/gradle-rate-limit-retry.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
mkdir bin
cat > bin/sleep <<'EOF'
#!/usr/bin/env bash
echo "$1" >> delays
EOF
cat > gradlew <<'EOF'
#!/usr/bin/env bash
n=0
[[ ! -f count ]] || read -r n < count
n=$((n + 1))
echo "$n" > count
case "$MODE" in
    success) exit 0 ;;
    recover) if (( n > 1 )); then exit 0; fi ;;
    ordinary) echo "Compilation error"; exit 7 ;;
    mixed) echo "e: Compilation error" ;;
    other429) echo "Could not resolve dependency"; echo "https://example.org/ Received status code 429"; exit 8 ;;
esac
echo "Could not resolve Kotlin dependency"
echo "Could not GET 'https://repo.maven.apache.org/maven2/test.pom'. Received status code 429 from server"
exit 9
EOF
chmod +x gradlew bin/sleep
export PATH="$tmp/bin:$PATH"
check() {
    rm -f count delays
    local code=0
    MODE="$1" bash "$wrapper" task > output 2>&1 || code=$?
    [[ "$code" == "$2" && "$(cat count)" == "$3" ]]
}
check success 0 1
check recover 0 2
[[ "$(cat delays)" == 45 ]]
check permanent 9 3
[[ "$(cat delays)" == $'45\n90' ]]
check ordinary 7 1
check mixed 9 1
check other429 8 1
echo "Gradle retry policy: 6 scenarios passed"
