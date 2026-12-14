#!/bin/bash
# deploy/update.sh - routine redeploy after you push new code: pull, rebuild the backend, recreate backend + Caddy.
#
#   sudo deploy/update.sh             git pull (fast-forward only) + rebuild + restart + health check
#   sudo deploy/update.sh --no-pull   just apply a changed /opt/blockevidence/.env (e.g. the CORS origin) or rebuild
#
# Touches ONLY the backend and Caddy (`up -d --no-deps`): Postgres, IPFS and Fabric keep running, nothing is deleted.
# It never upgrades the chaincode; if the pull changed chaincode/, it says so and you run chaincode-upgrade.sh on
# purpose. The frontend is not here: Vercel redeploys it from GitHub on its own.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
pull=1
[ "${1:-}" = --no-pull ] && pull=0

if (( pull )); then
  owner=$(stat -c %U "$REPO_DIR")
  stage "git pull in $REPO_DIR (as $owner, fast-forward only)"
  # As the clone's owner, not root: a root-run git in a user's clone trips git's "dubious ownership" check and would
  # leave root-owned files behind.
  before=$(sudo -u "$owner" git -C "$REPO_DIR" rev-parse HEAD)
  sudo -u "$owner" git -C "$REPO_DIR" pull --ff-only
  after=$(sudo -u "$owner" git -C "$REPO_DIR" rev-parse HEAD)
  if [ "$before" = "$after" ]; then
    info "already up to date at ${after:0:7}"
  else
    sudo -u "$owner" git -C "$REPO_DIR" log --oneline "$before..$after" | sed 's/^/    /'
    changed=$(sudo -u "$owner" git -C "$REPO_DIR" diff --name-only "$before" "$after")
    if grep -q '^chaincode/evidence/' <<<"$changed"; then
      warn "the chaincode source changed. This script does NOT upgrade it: review, then sudo deploy/chaincode-upgrade.sh --version <new>"
    fi
    if grep -q '^deploy/blockevidence.service$' <<<"$changed"; then
      warn "the systemd unit changed: sudo cp deploy/blockevidence.service /etc/systemd/system/ && sudo systemctl daemon-reload"
    fi
    if grep -q '^frontend/' <<<"$changed"; then info "frontend/ changed: Vercel redeploys it from GitHub, nothing to do here"; fi
  fi
fi

stage "build the backend image"
dc build backend

stage "recreate backend and Caddy (Postgres, IPFS and Fabric untouched)"
dc up -d --no-deps backend caddy
# The Caddyfile is a bind mount, so an edited file does not recreate the container; reload it explicitly (no downtime).
dc exec -T caddy caddy reload --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null 2>&1 ||
  warn "Caddy did not reload its config (docker logs ${COMPOSE_PROJECT}-caddy-1)"
docker image prune -f >/dev/null 2>&1 || true   # old backend images otherwise pile up on the 30 GB disk

stage "health"
bash "$DEPLOY_DIR/health-check.sh" --wait 300 --public
