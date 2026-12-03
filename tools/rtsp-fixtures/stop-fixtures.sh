#!/usr/bin/env bash
# Stops the processes start-fixtures.sh started.
LOGS=${1:-"$(cd "$(dirname "$0")/../.." && pwd)/build/fixture-logs"}
[ -f "$LOGS/pids" ] || exit 0
while read -r pid; do
    kill "$pid" 2>/dev/null || true
done < "$LOGS/pids"
rm -f "$LOGS/pids"
