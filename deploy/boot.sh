#!/bin/bash
# deploy/boot.sh - what blockevidence.service runs on every boot (and `sudo systemctl start blockevidence` by hand).
#
# In order:  1 dns-update.sh --wait-dns      point blockevidence.me (Cloudflare A record) at this boot's new public IP
#            2 fabric-restart.sh              start the existing network (never recreates it)
#            3 docker compose up -d           Postgres, IPFS, backend, Caddy (base + prod overlay), no rebuild
#            4 health-check.sh                ADMIN health (ledger/wallet/eventSync UP) and the public https URL
# A failed step does not stop the later ones: a DNS/Cloudflare outage should not keep Fabric down, and a Fabric problem should
# still leave the backend up to REPORT it (ledger DOWN in /actuator/health). The script then exits non-zero, so the
# unit shows "failed" in `systemctl status blockevidence`. The unit has no Restart=, so nothing retries in a loop.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
failed=()

run_step() {
  local name=$1; shift
  stage "$name"
  if "$@"; then info "-> ok"; else failed+=("$name"); warn "$name FAILED - continuing with the remaining steps"; fi
}

run_step "1/4 DNS (Cloudflare)" bash "$DEPLOY_DIR/dns-update.sh" --wait-dns
run_step "2/4 Fabric" bash "$DEPLOY_DIR/fabric-restart.sh"
run_step "3/4 application stack" dc up -d
run_step "4/4 health" bash "$DEPLOY_DIR/health-check.sh" --wait 300 --restart-backend-once --public

stage "boot summary"
if (( ${#failed[@]} > 0 )); then
  printf '    FAILED: %s\n' "${failed[@]}"
  info "details: journalctl -u blockevidence -b ; deploy/README.md troubleshooting"
  exit 1
fi
info "everything is up: https://$(env_get BLOCKEVIDENCE_PUBLIC_HOST)"
