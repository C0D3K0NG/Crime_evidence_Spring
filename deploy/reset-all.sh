#!/bin/bash
# deploy/reset-all.sh - DESTROYS the ledger and the application database and builds a fresh network (e.g. a clean
# ledger for the final demo, or starting over after a failed first fabric-up.sh).
#
#   sudo deploy/reset-all.sh
#
# This and nothing else in deploy/ runs `network.sh down` or deletes data volumes. Order:
#   1 typed confirmation
#   2 automatic FULL backup (backup-identities.sh --full); if it fails, nothing is touched
#   3 the app stack is stopped and removed; the postgres-data and ipfs-data volumes are deleted. Caddy's certificate
#     volume is KEPT on purpose: Let's Encrypt limits how often the same name can be issued a new certificate.
#   4 network.sh down: Fabric containers, ledger volumes, crypto, CA databases and chaincode images are deleted
#   5 the backend's copies of the old identities and the old registrar secret are deleted
#   6 deploy/fabric-up.sh builds the new network, seeds the users and enrolls them
# Kept: /opt/blockevidence/.env (same secrets, same seed password, same public name and Cloudflare token), the installed software.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
mkdir -p "$BE_LOG_DIR"
LOG=$BE_LOG_DIR/reset-all-$(date -u +%Y%m%dT%H%M%SZ).log
exec > >(tee -a "$LOG") 2>&1

stage "1/6 confirm"
cat <<EOF
    This permanently deletes:
      - the Fabric ledger (every evidence record and custody event), the crypto and the CA databases
      - every user's Fabric identity (wallet) and the be-registrar identity
      - the application database (users, cases, audit log, notifications) and every evidence file in IPFS
    A full backup is taken first and must succeed. Afterwards a new network is built and the six users are re-seeded
    (new user ids) and enrolled. Keep the backup if you may ever want the old data back.
EOF
read -r -p "    Type DESTROY LEDGER to continue: " answer
[ "$answer" = "DESTROY LEDGER" ] || die "not confirmed; nothing was changed"

stage "2/6 full backup (must succeed)"
if docker volume inspect "${COMPOSE_PROJECT}_postgres-data" >/dev/null 2>&1; then
  dc up -d postgres >/dev/null
  pg_ready() { docker exec "$PG_CONTAINER" pg_isready -U blockevidence -d blockevidence; }
  wait_until 60 2 "Postgres ready for the dump" pg_ready || die "Postgres did not start; not resetting"
  bash "$DEPLOY_DIR/backup-identities.sh" --full || die "the backup failed; NOTHING was reset"
else
  bash "$DEPLOY_DIR/backup-identities.sh" --full --no-db || die "the backup failed; NOTHING was reset"
fi

stage "3/6 application stack down; postgres-data and ipfs-data deleted (caddy-data kept)"
dc down --remove-orphans
for v in "${COMPOSE_PROJECT}_postgres-data" "${COMPOSE_PROJECT}_ipfs-data"; do
  if docker volume inspect "$v" >/dev/null 2>&1; then docker volume rm "$v" >/dev/null; info "deleted $v"; fi
done

stage "4/6 Fabric teardown (network.sh down)"
if [ -x "$TEST_NETWORK/network.sh" ]; then
  ( cd "$TEST_NETWORK" && ./network.sh down ) || warn "network.sh down reported an error; checking what is left"
fi
# network.sh down removes the ledger volumes through `compose down --volumes`; make sure nothing survived.
for c in "${FABRIC_CAS[@]}" "$FABRIC_ORDERER" "${FABRIC_PEERS[@]}"; do
  if [ "$(container_state "$c")" != missing ]; then docker rm -f "$c" >/dev/null; fi
done
for v in "${FABRIC_VOLUMES[@]}"; do
  if docker volume inspect "$v" >/dev/null 2>&1; then docker volume rm "$v" >/dev/null; fi
done
if docker network inspect "$FABRIC_NETWORK" >/dev/null 2>&1; then docker network rm "$FABRIC_NETWORK" >/dev/null; fi
[ ! -d "$TEST_NETWORK/organizations/peerOrganizations" ] || die "network.sh down left the crypto in place - stopping before fabric-up"
info "no Fabric containers, volumes, network or crypto left"

stage "5/6 the backend's copies of the old identities"
[ -n "$BE_FABRIC_DIR" ] && [ "$BE_FABRIC_DIR" != / ] || die "BE_FABRIC_DIR is not set"
rm -rf "${BE_FABRIC_DIR:?}/tls/"* "${BE_FABRIC_DIR:?}/service/signcerts/"* "${BE_FABRIC_DIR:?}/service/keystore/"* "${BE_FABRIC_DIR:?}/wallet/"*
rm -f "$BE_REGISTRAR_SECRET_FILE"
info "wallet, service identity, TLS CA and registrar secret removed (they belong to the deleted CA)"

stage "6/6 fresh network: deploy/fabric-up.sh"
bash "$DEPLOY_DIR/fabric-up.sh"

stage "RESET DONE"
info "Next: sudo deploy/smoke-ledger-write.sh, then sudo systemctl restart blockevidence (brings Caddy back too)"
info "      then a new backup: sudo deploy/backup-identities.sh (and scp it to your laptop)"
info "Full log: $LOG"
