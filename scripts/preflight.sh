#!/bin/sh
# Runs the targeted CI-equivalent checks for this branch's changes before the first push.
# Usage: scripts/preflight.sh [--dry-run | --print-commands | --materials-browser BEFORE AFTER].
exec python3 "$(dirname "$0")/preflight.py" "$@"
