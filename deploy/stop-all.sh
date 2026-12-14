#!/bin/bash
# deploy/stop-all.sh - stops everything in a safe order. blockevidence.service runs it on shutdown (ExecStop), so
# stopping the instance from the console goes through it; `sudo systemctl stop blockevidence` runs it by hand.
#
# Order matters: Caddy and the backend first (the backend gets its 40 s grace to finish in-flight uploads and ledger
# submits), THEN the peers, orderer and CAs those submits need, and Postgres/IPFS last. Left to itself, Docker's own
# shutdown stops every container at once. Nothing is removed: these are plain stops, and boot.sh starts it all again.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root

stage "Caddy and backend"
dc stop caddy backend || warn "could not stop caddy/backend cleanly"
stage "peers, orderer, CAs"
docker stop -t 30 "${FABRIC_PEERS[@]}" >/dev/null 2>&1 || true
docker stop -t 30 "$FABRIC_ORDERER" >/dev/null 2>&1 || true
docker stop -t 10 "${FABRIC_CAS[@]}" >/dev/null 2>&1 || true
docker ps -q --filter name=dev-peer | xargs -r docker stop >/dev/null 2>&1 || true
stage "Postgres and IPFS"
dc stop postgres ipfs || warn "could not stop postgres/ipfs cleanly"
info "stopped"
