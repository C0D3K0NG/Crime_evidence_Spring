#!/bin/bash
# Removes everything up.sh and backend.sh started, including the test ledger and database. PERF_DIR itself is kept.
# Only names created by those scripts are touched: compose project "beperf" and chaincode label "evidence_perf".
set -uo pipefail
: "${PERF_DIR:?}"
HERE="$(cd "$(dirname "$0")" && (pwd -W 2>/dev/null || pwd))"
export PERF_DIR DB_PASSWORD=x CA_ADMIN_PW=x   # compose only needs these to parse the file
[ -f "$PERF_DIR/backend.pid" ] && kill "$(cat "$PERF_DIR/backend.pid")" 2>/dev/null && rm "$PERF_DIR/backend.pid"
docker ps -aq --filter name=evidence_perf- | xargs -r docker rm -f >/dev/null   # before the network they are attached to
docker compose -f "$HERE/network/compose.yaml" down -v 2>&1 | tail -2
docker images --format '{{.Repository}}' | grep 'evidence_perf-' | xargs -r docker rmi >/dev/null
echo "left over: $(docker ps -aq --filter name=beperf | wc -l) containers, $(docker volume ls -q --filter name=beperf_ | wc -l) volumes"
