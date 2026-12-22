#!/usr/bin/env bash
set -uo pipefail

api_pid=""
worker_pid=""

shutdown() {
    local status="${1:-0}"
    trap - TERM INT

    for pid in "$api_pid" "$worker_pid"; do
        if [[ -n "$pid" ]]; then
            kill -TERM "$pid" 2>/dev/null || true
        fi
    done

    for pid in "$api_pid" "$worker_pid"; do
        if [[ -n "$pid" ]]; then
            wait "$pid" 2>/dev/null || true
        fi
    done

    exit "$status"
}

trap 'shutdown 143' TERM
trap 'shutdown 130' INT

# Keep both JVM heaps bounded so they share the Render container memory safely.
java "-XX:MaxRAMPercentage=${API_MAX_RAM_PERCENTAGE:-35.0}" \
    "-Dserver.port=${PORT:-8080}" -jar /app/api.jar &
api_pid=$!

java "-XX:MaxRAMPercentage=${WORKER_MAX_RAM_PERCENTAGE:-35.0}" \
    -jar /app/worker.jar --spring.main.web-application-type=none &
worker_pid=$!

set +e
wait -n "$api_pid" "$worker_pid"
status=$?
echo "API or worker process exited (status ${status}); stopping the other process."
shutdown "$status"
