#!/usr/bin/env bash
# Launch the Fabric dev client on the bare X server started by testenv/x.sh.
# Usage: testenv/run-client.sh [opengl|vulkan|default] [extra Gradle arguments...]
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(dirname "$SCRIPT_DIR")"
OPTIONS_FILE="$REPO_DIR/fabric/run/options.txt"

API="${1:-default}"
case "$API" in
    opengl|vulkan|default) shift || true ;;
    *) echo "Unknown graphics API '$API' (expected opengl, vulkan or default)." >&2; exit 2 ;;
esac

if ! "$SCRIPT_DIR/x.sh" status > /dev/null; then
    echo "X server is not running. Start it with: testenv/x.sh start" >&2
    exit 1
fi
eval "$("$SCRIPT_DIR/x.sh" env)"

# Set the graphics API in the dev client's options.txt, keeping any other options.
mkdir -p "$(dirname "$OPTIONS_FILE")"
touch "$OPTIONS_FILE"
set_option() {
    local key="$1" value="$2"
    if grep -q "^$key:" "$OPTIONS_FILE"; then
        sed -i "s|^$key:.*|$key:$value|" "$OPTIONS_FILE"
    else
        echo "$key:$value" >> "$OPTIONS_FILE"
    fi
}
set_option preferredGraphicsBackend "\"$API\""
set_option onboardAccessibility false   # skip the first-launch accessibility screen
set_option pauseOnLostFocus false       # there is no window manager to give the window focus

echo "Launching Fabric client with graphics API '$API' on $DISPLAY..."
cd "$REPO_DIR"
exec ./gradlew :fabric:runClient --console=plain "$@"
