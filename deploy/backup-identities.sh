#!/bin/bash
# deploy/backup-identities.sh - everything needed to recover this deployment's identities, in one timestamped file.
#
#   sudo deploy/backup-identities.sh            hot, ~seconds, nothing stops
#   sudo deploy/backup-identities.sh --full     also the ledger, IPFS files and Caddy's certificates (stops the
#                                               backend and Fabric for a minute or two, then starts them again)
#
# Always contains:
#   identities.tar.gz  from /opt/blockevidence: .env (EVERY secret, incl. the F2/F3 master key and the Cloudflare API
#                      token), secrets/ (be-registrar), fabric/ (wallet, service identity, TLS CA)
#   fabric-crypto.tar.gz  from fabric-samples/test-network: organizations/ (all crypto + the three CA databases)
#                      and channel-artifacts/
#   postgres.dump      pg_dump -Fc of the application database (users, cases, projections, audit log)
#   MANIFEST.txt       versions, chaincode definition, ledger height, counts, sha256 of every part
# --full adds volume-*.tar.gz: the orderer's and both peers' ledgers, ipfs-data (the encrypted evidence files), and
# caddy-data. Without --full the ledger and the files themselves are NOT in the backup: a hot copy of a running
# peer's LevelDB is not consistent, so it is only taken with Fabric stopped.
#
# The result goes to /home/<login user>/blockevidence-backups/, owned by that user, 0600, so it can be copied off the
# VM with scp (the command is printed). It holds every secret of the deployment: keep the copy on your laptop private.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
full=0; no_db=0
for a in "$@"; do
  case $a in --full) full=1 ;; --no-db) no_db=1 ;; *) die "unknown option $a (use --full)" ;; esac
done
# IMP-003: BACKUP_AGE_RECIPIENTS in .env holds two or more age public keys (age1...), separated by spaces. When it is
# set, the finished archive is encrypted to all of them and any ONE private key opens it. Empty = off (plain .tar).
read -r -a recipients <<< "$(env_get BACKUP_AGE_RECIPIENTS)"
age_args=()
if (( ${#recipients[@]} > 0 )); then
  (( $(printf '%s\n' "${recipients[@]}" | sort -u | wc -l) >= 2 )) || die "BACKUP_AGE_RECIPIENTS needs at least two different keys"
  command -v age >/dev/null || die "age is not installed (sudo apt-get install -y age)"
  for r in "${recipients[@]}"; do age_args+=(-r "$r"); done
  # Fail on a mistyped key now, before --full stops anything.
  age "${age_args[@]}" </dev/null >/dev/null || die "BACKUP_AGE_RECIPIENTS holds an invalid key"
fi
ts=$(date -u +%Y%m%dT%H%M%SZ)
name=blockevidence-$ts
if (( full )); then name=$name-full; fi
staging=$BE_ROOT/.backup-$ts
install -d -m 0700 "$staging" "$BE_BACKUP_DIR"
chown "$BE_ADMIN_USER:$BE_ADMIN_USER" "$BE_BACKUP_DIR"
restart_needed=0
cleanup() {
  rm -rf "$staging"
  if (( restart_needed )); then
    echo "=== restarting what the --full backup stopped"
    bash "$DEPLOY_DIR/fabric-restart.sh" || warn "Fabric did not restart cleanly - run sudo deploy/fabric-restart.sh"
    dc up -d || warn "the stack did not start - run sudo deploy/boot.sh"
  fi
}
trap cleanup EXIT

stage "Postgres dump"
if container_running "$PG_CONTAINER"; then
  docker exec "$PG_CONTAINER" pg_dump -U blockevidence -d blockevidence -Fc > "$staging/postgres.dump"
  info "$(du -h "$staging/postgres.dump" | cut -f1)"
elif (( no_db )); then
  warn "Postgres is not running; no database dump in this backup (--no-db)"
else
  die "$PG_CONTAINER is not running, so the database cannot be dumped. Start the stack (sudo deploy/boot.sh) or pass --no-db"
fi

stage "identity material, .env and the network's crypto"
tar -C "$BE_ROOT" -czf "$staging/identities.tar.gz" .env secrets fabric
info "identities.tar.gz $(du -h "$staging/identities.tar.gz" | cut -f1): .env secrets/ fabric/"
# Relative to test-network/ (not to BE_ROOT), so the archive restores into whichever fabric-samples is in use.
crypto=()
for d in organizations channel-artifacts; do if [ -d "$TEST_NETWORK/$d" ]; then crypto+=("$d"); fi; done
if (( ${#crypto[@]} > 0 )); then
  tar -C "$TEST_NETWORK" -czf "$staging/fabric-crypto.tar.gz" "${crypto[@]}"
  info "fabric-crypto.tar.gz $(du -h "$staging/fabric-crypto.tar.gz" | cut -f1): ${crypto[*]}"
else
  info "no Fabric crypto at $TEST_NETWORK (no network yet)"
fi

{
  echo "BlockEvidence backup $name"
  echo "created_utc: $ts"
  echo "host: $(env_get BLOCKEVIDENCE_PUBLIC_HOST)"
  # -c safe.directory: root reading a clone owned by the login user is otherwise refused as "dubious ownership".
  echo "repo_commit: $(git -c safe.directory="$REPO_DIR" -C "$REPO_DIR" rev-parse HEAD 2>/dev/null || echo unknown)"
  echo "fabric: $FABRIC_VERSION ca: $FABRIC_CA_VERSION fabric-samples: $FABRIC_SAMPLES_COMMIT"
  if container_running peer0.org1.example.com; then
    fabric_cli
    echo "chaincode: $(peer lifecycle chaincode querycommitted -C "$CHANNEL" -n "$CC_NAME" -O json 2>/dev/null | jq -c '{version, sequence}' || echo unknown)"
    echo "ledger_height: $(peer channel getinfo -c "$CHANNEL" 2>/dev/null | sed -n 's/.*"height":\([0-9]*\).*/\1/p')"
  else
    echo "chaincode/ledger_height: (Fabric not running)"
  fi
  if container_running "$PG_CONTAINER"; then
    echo "users_enabled: $(docker exec "$PG_CONTAINER" psql -U blockevidence -d blockevidence -tAc 'select count(*) from users where enabled' 2>/dev/null)"
    echo "evidence_projection_rows: $(docker exec "$PG_CONTAINER" psql -U blockevidence -d blockevidence -tAc 'select count(*) from evidence_projection' 2>/dev/null || echo '?')"
  fi
  echo "wallet_entries: $(find "$BE_FABRIC_DIR/wallet" -mindepth 1 -maxdepth 1 -type d | wc -l)"
} > "$staging/MANIFEST.txt"

if (( full )); then
  stage "--full: stopping Caddy, backend, peers and orderer for a consistent copy of the ledger"
  restart_needed=1
  dc stop caddy backend >/dev/null 2>&1 || true
  docker stop -t 30 "${FABRIC_PEERS[@]}" "$FABRIC_ORDERER" >/dev/null 2>&1 || true
  for v in "${FABRIC_VOLUMES[@]}" "${COMPOSE_PROJECT}_ipfs-data" "${COMPOSE_PROJECT}_caddy-data"; do
    if volume_exists "$v"; then
      # Read through a throwaway container (the stack's own postgres:16-alpine image, already on the host, has tar)
      # rather than Docker's data directory, which is an implementation detail and not even on this filesystem
      # under Docker Desktop.
      docker run --rm --entrypoint tar -v "$v:/v:ro" -v "$staging:/out" postgres:16-alpine -C /v -czf "/out/volume-$v.tar.gz" .
      info "volume $v: $(du -h "$staging/volume-$v.tar.gz" | cut -f1)"
    else
      info "volume $v: does not exist, skipped"
    fi
  done
fi

stage "packing"
( cd "$staging" && sha256sum -- *.gz postgres.dump 2>/dev/null ) >> "$staging/MANIFEST.txt" || true
if (( ${#age_args[@]} > 0 )); then
  out=$BE_BACKUP_DIR/$name.tar.age
  # Piped straight into age: the combined archive is never on disk unencrypted.
  ( umask 077; tar -C "$staging" -cf - . | age "${age_args[@]}" -o "$out" )
else
  out=$BE_BACKUP_DIR/$name.tar
  tar -C "$staging" -cf "$out" .
fi
chown "$BE_ADMIN_USER:$BE_ADMIN_USER" "$out"; chmod 600 "$out"
info "$out  ($(du -h "$out" | cut -f1), sha256 $(sha256sum "$out" | cut -c1-16)...)"
info "contents: $(ls -A "$staging" | tr '\n' ' ')"

stage "copy it to your laptop NOW (Windows PowerShell, from the folder holding your key)"
host=$(env_get BLOCKEVIDENCE_PUBLIC_HOST)
info "scp -i .\\blockevidence-key.pem ${BE_ADMIN_USER}@${host}:$out ."
info "It contains every secret of this deployment (master key, Cloudflare API token, CA keys): keep it private."
info "Backups on this VM: $(find "$BE_BACKUP_DIR" -name 'blockevidence-*.tar*' | wc -l) file(s), $(du -sh "$BE_BACKUP_DIR" | cut -f1); disk: $(df -h / | awk 'NR==2{print $4 " free of " $2}')"
