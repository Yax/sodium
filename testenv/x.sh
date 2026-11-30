#!/usr/bin/env bash
# Manage a bare X server on the real GPU for running the Minecraft client unattended.
# See testenv/README.md for details.
set -euo pipefail

DISPLAY_NUM="${X_DISPLAY_NUM:-5}"
VT="${X_VT:-3}"
TIMEOUT="${X_TIMEOUT:-7200}"   # seconds; 0 = no automatic shutdown
STATE_DIR="${X_STATE_DIR:-${XDG_RUNTIME_DIR:-/tmp}/sodium-x}"

XAUTH_FILE="$STATE_DIR/xauth"
LOG_FILE="$STATE_DIR/Xorg.$DISPLAY_NUM.log"
OUT_FILE="$STATE_DIR/xorg.out"
PREV_VT_FILE="$STATE_DIR/previous-vt"
LOCK_FILE="/tmp/.X$DISPLAY_NUM-lock"
SOCKET="/tmp/.X11-unix/X$DISPLAY_NUM"

usage() {
    cat <<EOF
Usage: $(basename "$0") <command>

Commands:
  start               Start Xorg on :$DISPLAY_NUM (console $VT) and switch the monitor to it
  stop                Stop it and switch the monitor back to the previous console
  status              Show whether it is running, its PID, console and resolution
  env                 Print shell exports for DISPLAY/XAUTHORITY (use: eval "\$($0 env)")
  screenshot [FILE]   Save a PNG of the whole X screen (default: $STATE_DIR/screenshot-<time>.png)

Environment overrides: X_DISPLAY_NUM ($DISPLAY_NUM), X_VT ($VT), X_TIMEOUT ($TIMEOUT), X_STATE_DIR ($STATE_DIR)
EOF
}

x_pid() {
    [[ -f "$LOCK_FILE" ]] || return 1
    tr -d ' \n' < "$LOCK_FILE"
}

is_running() {
    local pid
    pid="$(x_pid)" || return 1
    [[ -n "$pid" && -d "/proc/$pid" ]]
}

use_display() {
    export DISPLAY=":$DISPLAY_NUM" XAUTHORITY="$XAUTH_FILE"
}

cmd_start() {
    if is_running; then
        echo "X server :$DISPLAY_NUM is already running (PID $(x_pid))."
        return 0
    fi

    # Ask for the sudo password now (if one is needed), not inside the background job.
    sudo -n true 2> /dev/null || sudo -v

    mkdir -p "$STATE_DIR"
    chmod 700 "$STATE_DIR"

    # Remember which console was shown, so 'stop' can switch back to it.
    cat /sys/class/tty/tty0/active > "$PREV_VT_FILE"

    rm -f "$XAUTH_FILE"
    touch "$XAUTH_FILE"
    xauth -q -f "$XAUTH_FILE" add ":$DISPLAY_NUM" . "$(mcookie)"

    local wrapper=()
    if (( TIMEOUT > 0 )); then
        wrapper=(timeout "$TIMEOUT")
    fi

    sudo setsid "${wrapper[@]}" Xorg ":$DISPLAY_NUM" "vt$VT" \
        -auth "$XAUTH_FILE" -nolisten tcp -noreset -logfile "$LOG_FILE" \
        < /dev/null > "$OUT_FILE" 2>&1 &

    local i
    for i in $(seq 1 30); do
        [[ -S "$SOCKET" ]] && is_running && break
        sleep 0.5
    done

    if ! is_running; then
        echo "X server failed to start. Last lines of $OUT_FILE:" >&2
        tail -n 15 "$OUT_FILE" >&2
        return 1
    fi

    # Xorg does not switch the console by itself (it runs without logind integration).
    sudo chvt "$VT"

    use_display
    xset s off -dpms         # no screen saver or monitor power-off during tests
    xsetroot -solid '#2a6f97' # visible background, so an empty X screen is distinguishable from a dead monitor

    echo "X server :$DISPLAY_NUM running (PID $(x_pid)) on console $VT."
    if (( TIMEOUT > 0 )); then
        echo "It will stop automatically after $TIMEOUT seconds (X_TIMEOUT=0 disables this)."
    fi
    echo "To use it in a shell: eval \"\$($0 env)\""
}

cmd_stop() {
    if ! is_running; then
        echo "X server :$DISPLAY_NUM is not running."
        return 0
    fi

    local pid i
    pid="$(x_pid)"
    sudo kill "$pid"
    for i in $(seq 1 20); do
        [[ -d "/proc/$pid" ]] || break
        sleep 0.5
    done
    if [[ -d "/proc/$pid" ]]; then
        echo "X server did not exit after 10 seconds, killing it." >&2
        sudo kill -9 "$pid"
    fi

    # Xorg normally switches back on exit; do it explicitly in case it did not.
    if [[ -f "$PREV_VT_FILE" ]]; then
        local prev
        prev="$(cat "$PREV_VT_FILE")"
        if [[ "$(cat /sys/class/tty/tty0/active)" != "$prev" ]]; then
            sudo chvt "${prev#tty}"
        fi
    fi

    echo "X server :$DISPLAY_NUM stopped. Active console: $(cat /sys/class/tty/tty0/active)."
}

cmd_status() {
    if ! is_running; then
        echo "X server :$DISPLAY_NUM: not running"
        echo "Active console: $(cat /sys/class/tty/tty0/active)"
        return 1
    fi

    use_display
    echo "X server :$DISPLAY_NUM: running (PID $(x_pid))"
    echo "Active console: $(cat /sys/class/tty/tty0/active) (X uses tty$VT)"
    xrandr --query | grep -E ' connected' || true
    xset q | grep -E 'DPMS is|timeout:' | sed 's/^ */  /'
    echo "Log: $LOG_FILE"
}

cmd_env() {
    echo "export DISPLAY=:$DISPLAY_NUM"
    echo "export XAUTHORITY=$XAUTH_FILE"
}

cmd_screenshot() {
    if ! is_running; then
        echo "X server :$DISPLAY_NUM is not running." >&2
        return 1
    fi

    local file="${1:-$STATE_DIR/screenshot-$(date +%Y%m%d-%H%M%S).png}"
    use_display
    python3 -I -c '
import sys
from PIL import ImageGrab
ImageGrab.grab(xdisplay=sys.argv[1]).save(sys.argv[2])
' "$DISPLAY" "$file"
    echo "$file"
}

case "${1:-}" in
    start) cmd_start ;;
    stop) cmd_stop ;;
    status) cmd_status ;;
    env) cmd_env ;;
    screenshot) shift; cmd_screenshot "$@" ;;
    -h|--help|help|"") usage ;;
    *) echo "Unknown command: $1" >&2; usage >&2; exit 2 ;;
esac
