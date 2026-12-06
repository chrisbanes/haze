#!/bin/sh
# Runs the targeted CI-equivalent checks for this branch's changes before the first push.
# Usage: scripts/preflight.sh [--dry-run | --print-commands]. Mapping rules live in preflight.py.
exec python3 "$(dirname "$0")/preflight.py" "$@"
