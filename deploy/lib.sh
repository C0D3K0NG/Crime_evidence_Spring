#!/bin/bash
# shellcheck disable=SC2034  # file-wide: the names defined here are used by the scripts that source this file
# deploy/lib.sh - shared by every deploy/*.sh script. Sourced, never run on its own.
#
# One place for the VM layout, the pinned versions and the few helpers every script needs, so the scripts cannot
# drift apart on a path or a container name. Everything here assumes the layout deploy/vm-setup.sh creates
# (deploy/README.md, "What lives where"). Nothing in this file prints a secret: values from the production .env are
# read into variables and handed to child processes through the environment or stdin, never on a command line
# (a command line is visible to every user in `ps`).

set -Eeuo pipefail

# ---- layout on the VM (deploy/README.md "What lives where") --------------------------------------------------------
# BE_ROOT is overridable only so the scripts can be exercised against a scratch directory; the runbook never sets it.
BE_ROOT=${BE_ROOT:-/opt/blockevidence}
BE_ENV_FILE=$BE_ROOT/.env                      # production .env: root:root 0600, the only copy of every secret
BE_FABRIC_DIR=$BE_ROOT/fabric                  # = FABRIC_HOST_DIR: tls/, service/, wallet/ (mounted read-only)
BE_SECRETS_DIR=$BE_ROOT/secrets                # 0700: be-registrar's secret (D-085's durable home, now on the VM)
BE_REGISTRAR_SECRET_FILE=$BE_SECRETS_DIR/be-registrar-secret
BE_LOG_DIR=$BE_ROOT/logs                       # full output of fabric-up / reset-all runs
FSAMPLES=${FSAMPLES:-$BE_ROOT/fabric-samples}  # pinned fabric-samples + Fabric binaries + the network's crypto and CA DBs
TEST_NETWORK=$FSAMPLES/test-network
# The repo this copy of lib.sh lives in. /opt/blockevidence/repo is a symlink to it (vm-setup.sh), which is the path the
# systemd unit uses, so the unit does not need to know where the repo was cloned.
REPO_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)
DEPLOY_DIR=$REPO_DIR/deploy
# The login user who runs `sudo deploy/...` (ubuntu on the EC2 Ubuntu AMI). Backups are handed to this user so they
# can be copied off the VM with scp without loosening anything under BE_ROOT.
BE_ADMIN_USER=${BE_ADMIN_USER:-${SUDO_USER:-ubuntu}}
BE_BACKUP_DIR=${BE_BACKUP_DIR:-/home/$BE_ADMIN_USER/blockevidence-backups}

# ---- names that must match docker-compose*.yml and fabric-samples/test-network --------------------------------------
COMPOSE_PROJECT=blockevidence                  # fixed, so container names do not depend on the clone's folder name
PG_CONTAINER=${COMPOSE_PROJECT}-postgres-1
BACKEND_CONTAINER=${COMPOSE_PROJECT}-backend-1
BACKEND_URL=http://127.0.0.1:8080              # the base compose file publishes the backend on 127.0.0.1 only
FABRIC_NETWORK=fabric_test
FABRIC_CAS=(ca_orderer ca_org1 ca_org2)
FABRIC_ORDERER=orderer.example.com
FABRIC_PEERS=(peer0.org1.example.com peer0.org2.example.com)
# test-network's compose files live in test-network/compose/, so Compose names the project "compose" and prefixes the
# ledger volumes with it (seen on the real network, FABRIC_RUNBOOK 2b).
FABRIC_VOLUMES=(compose_orderer.example.com compose_peer0.org1.example.com compose_peer0.org2.example.com)
CHANNEL=crimechannel
CC_NAME=evidence
CC_INITIAL_VERSION=1.3                         # the A2-enforcing chaincode (FABRIC_RUNBOOK 8), sequence 1 on a new channel
BE_ADMIN_EMAIL=${BE_ADMIN_EMAIL:-admin@blockevidence.local}   # DevUserSeeder's ADMIN (TESTING_GUIDE.md)

# ---- pinned versions: exactly what FABRIC_RUNBOOK 2b / TEST_CHECKLIST DR.8 ran (binaries byte-identical) ------------
FABRIC_VERSION=2.5.15
FABRIC_CA_VERSION=1.5.17
FABRIC_CCENV_TAG=2.5                           # peers build chaincode with fabric-ccenv:<two-digit version> (core.yaml)
FABRIC_SAMPLES_COMMIT=4f70b668aa04865f610a61c966460a62e8514c43
FABRIC_TGZ_SHA256=c0f58626ff73b15bfc9ab0cf2b78a7e60dda3c53051a1032f32ffb3111df677f
FABRIC_CA_TGZ_SHA256=839287630fa6f89c8490a424a38b821c1cfe696f2322522ddca5825e61b458e6
GO_VERSION=1.25.0                              # chaincode/evidence/go.mod says `go 1.25.0`; deploy_cc.sh runs `go mod vendor`
GO_TGZ_SHA256=2852af0cb20a13139b3448992e69b868e50ed0f8a1e5940ee1de9e19a123b613

export PATH=/usr/local/go/bin:$FSAMPLES/bin:$PATH
export FSAMPLES

# ---- output ------------------------------------------------------------------------------------------------------------
STAGE=start
stage() { STAGE=$1; printf '\n=== [%s] %s\n' "$(date -u +%H:%M:%SZ)" "$1"; }
info()  { printf '    %s\n' "$*"; }
warn()  { printf 'WARNING: %s\n' "$*" >&2; }
die()   { printf '\nFAILED at stage "%s": %s\n' "$STAGE" "$*" >&2; exit 1; }
# Any command that fails outside an `if` stops the script here, naming the stage and the command TEXT. BASH_COMMAND is
# the command as written (unexpanded), so a secret held in a variable never appears in this message.
on_err() {
  local rc=$?
  printf '\nFAILED at stage "%s" (exit %s): %s  [%s:%s]\n' "$STAGE" "$rc" "$BASH_COMMAND" \
    "$(basename "${BASH_SOURCE[1]:-?}")" "${BASH_LINENO[0]:-?}" >&2
}
trap on_err ERR

require_root() { [ "$(id -u)" -eq 0 ] || { echo "Run this with sudo: sudo $0" >&2; exit 1; }; }

# ---- the production .env ----------------------------------------------------------------------------------------------
# Read one KEY's value. The file is DATA: it is never sourced, so a stray `$(...)` in a value can never execute.
env_get() {
  [ -r "$BE_ENV_FILE" ] || die "$BE_ENV_FILE does not exist - run sudo deploy/vm-setup.sh first"
  local line
  line=$(grep -E "^$1=" "$BE_ENV_FILE" | tail -n1 || true)
  line=${line#*=}
  line=${line%\"}; line=${line#\"}; line=${line%\'}; line=${line#\'}
  printf '%s' "$line"
}
require_env() {
  local v; v=$(env_get "$1")
  [ -n "$v" ] || die "$1 is not set in $BE_ENV_FILE"
  printf '%s' "$v"
}

# Docker Compose with the production layering, always the same project name, env file and files.
dc() {
  docker compose --project-name "$COMPOSE_PROJECT" --project-directory "$REPO_DIR" --env-file "$BE_ENV_FILE" \
    -f "$REPO_DIR/docker-compose.yml" -f "$REPO_DIR/docker-compose.prod.yml" "$@"
}

# ---- containers -------------------------------------------------------------------------------------------------------
# --- Exact-name existence checks (docs/bugs/fabric-up-preflight-false-positive.md) ---
# Each check lists names and compares whole strings (awk `$1 == n`, `grep -Fx`). Two forms are NOT used here:
#   - `docker inspect -f '{{...}}' X || echo missing`: for an object that does not exist, docker inspect -f still
#     prints an empty line on stdout before exiting 1, so it yielded "\nmissing", never "missing". On an empty host,
#     fabric-up's preflight then saw every container as a leftover, and fabric-restart missed missing ones.
#   - `docker ps --filter name=X`: an unanchored regex; peer0.org1.example.com would also match the chaincode
#     container dev-peer0.org1.example.com-evidence_1.3-<hash>.
# If Docker itself does not answer, these die instead of reporting "missing" (callers check require_docker first,
# because die inside $(...) only ends that subshell).
require_docker() {
  docker info >/dev/null 2>&1 || die "the Docker daemon does not answer (sudo systemctl status docker)"
}
# container_state NAME -> running | exited | created | paused | restarting | removing | dead | missing
container_state() {
  local list
  list=$(docker ps -a --format '{{.Names}}	{{.State}}') || die "cannot list Docker containers"
  awk -F'\t' -v n="$1" '$1 == n { print $2; found = 1; exit } END { if (!found) print "missing" }' <<<"$list"
}
container_exists()  { [ "$(container_state "$1")" != missing ]; }
container_running() { [ "$(container_state "$1")" = running ]; }
volume_exists() {
  local list
  list=$(docker volume ls -q) || die "cannot list Docker volumes"
  grep -Fxq -- "$1" <<<"$list"
}
network_exists() {
  local list
  list=$(docker network ls --format '{{.Name}}') || die "cannot list Docker networks"
  grep -Fxq -- "$1" <<<"$list"
}

# Prints one line per piece of an existing Fabric network or application database; prints NOTHING on a clean host.
# fabric-up.sh refuses to run unless it is empty; deploy/tests/container-detection-test.sh exercises it.
fabric_leftovers() {
  require_docker
  local c v
  if network_exists "$FABRIC_NETWORK"; then echo "Docker network $FABRIC_NETWORK"; fi
  for c in "${FABRIC_CAS[@]}" "$FABRIC_ORDERER" "${FABRIC_PEERS[@]}"; do
    if container_exists "$c"; then echo "container $c ($(container_state "$c"))"; fi
  done
  for v in "${FABRIC_VOLUMES[@]}" "${COMPOSE_PROJECT}_postgres-data"; do
    if volume_exists "$v"; then echo "volume $v"; fi
  done
  if [ -d "$TEST_NETWORK/organizations/peerOrganizations" ]; then echo "crypto material in $TEST_NETWORK/organizations"; fi
  if [ -n "$(ls -A "$BE_FABRIC_DIR/wallet" 2>/dev/null)" ]; then echo "wallet entries in $BE_FABRIC_DIR/wallet"; fi
  return 0
}

# wait_until SECONDS INTERVAL "description" command...  - polls the command until it succeeds; returns 1 on timeout.
wait_until() {
  local timeout=$1 interval=$2 what=$3; shift 3
  local start=$SECONDS
  until "$@" >/dev/null 2>&1; do
    if (( SECONDS - start >= timeout )); then info "timed out after ${timeout}s waiting for: $what"; return 1; fi
    sleep "$interval"
  done
  info "$what (after $(( SECONDS - start ))s)"
}

# ---- Fabric CLI as Org1's admin (the same fab_env.sh the WSL flow uses, pointed at the VM's fabric-samples) ----------
fabric_cli() {
  # shellcheck source=../chaincode/scripts/fab_env.sh
  . "$REPO_DIR/chaincode/scripts/fab_env.sh"
  org1
}
ca_answers() { grep -q '"success":true' <<<"$(curl -sk --max-time 3 https://127.0.0.1:7054/cainfo)"; }

# The backend image runs as uid/gid 10001 (Dockerfile, D-04) and mounts BE_FABRIC_DIR read-only. Owner root, group
# 10001, directories 0750, files 0640: the app can read, nobody else on the host can (DEPLOYMENT_READINESS ops notes;
# the guard refused exactly this in DR.8 until it was done). Re-run after anything writes into BE_FABRIC_DIR.
fix_fabric_perms() {
  chown -R root:10001 "$BE_FABRIC_DIR"
  find "$BE_FABRIC_DIR" -type d -exec chmod 0750 {} +
  find "$BE_FABRIC_DIR" -type f -exec chmod 0640 {} +
}

# ---- backend API (localhost only) -------------------------------------------------------------------------------------
# Prints an access token for a seeded user. The shared seed password reaches jq through the environment and curl
# through stdin, so it never appears on a command line.
api_login() {
  local pw; pw=$(require_env BLOCKEVIDENCE_DEV_SEED_PASSWORD)
  PW="$pw" jq -n --arg e "$1" '{email: $e, password: env.PW}' |
    curl -sS --max-time 20 -X POST "$BACKEND_URL/api/auth/login" -H 'Content-Type: application/json' --data-binary @- |
    jq -r '.accessToken // empty'
}
# api TOKEN METHOD PATH [curl args...] - the bearer token is passed as a header FILE (process substitution), not argv.
api() {
  local token=$1 method=$2 path=$3; shift 3
  curl -sS --max-time 60 -X "$method" -H @<(printf 'Authorization: Bearer %s\n' "$token") "$@" "$BACKEND_URL$path"
}

backend_healthy() { [ "$(docker inspect -f '{{.State.Health.Status}}' "$BACKEND_CONTAINER" 2>/dev/null)" = healthy ]; }

# Waits for the backend container's own HEALTHCHECK. A container that keeps restarting is almost always the
# RealLedgerGuard refusing a wrong deployment: stop waiting and show its message instead of timing out blindly.
wait_backend_healthy() {
  local timeout=$1 start=$SECONDS restarts
  until backend_healthy; do
    # Same docker-inspect pitfall as container_state: take the value only on success, and only if it is a number.
    restarts=$(docker inspect -f '{{.RestartCount}}' "$BACKEND_CONTAINER" 2>/dev/null) || restarts=0
    [[ $restarts =~ ^[0-9]+$ ]] || restarts=0
    if (( restarts >= 2 )); then
      info "the backend container has restarted $restarts times; its last refusal:"
      docker logs --tail 200 "$BACKEND_CONTAINER" 2>&1 | grep -A12 'not a valid real-ledger deployment' | tail -n 13 | sed 's/^/      /' || true
      docker logs --tail 15 "$BACKEND_CONTAINER" 2>&1 | sed 's/^/      /'
      return 1
    fi
    if (( SECONDS - start >= timeout )); then
      info "backend not healthy after ${timeout}s; last log lines:"
      docker logs --tail 15 "$BACKEND_CONTAINER" 2>&1 | sed 's/^/      /'
      return 1
    fi
    sleep 5
  done
  info "backend container healthy"
}

# ADMIN's view of /actuator/health (components are shown to ADMIN only, application.yml).
backend_health_json() {
  local t; t=$(api_login "$BE_ADMIN_EMAIL")
  [ -n "$t" ] || return 1
  api "$t" GET /actuator/health
}
# Prints one line per component; succeeds only if overall, ledger, wallet and eventSync are all UP.
health_report() {
  local json
  json=$(backend_health_json) || { info "could not sign in as ADMIN or reach $BACKEND_URL"; return 1; }
  jq -r '"    overall: \(.status)",
         (.components // {} | to_entries[] |
           "    \(.key): \(.value.status)\(if (.value.details? // {} | type) == "object" and .value.details.detail then " - \(.value.details.detail)" else "" end)")' \
    <<<"$json"
  jq -e '.status == "UP" and .components.ledger.status == "UP" and .components.wallet.status == "UP"
         and .components.eventSync.status == "UP"' <<<"$json" >/dev/null
}
health_wait() {
  local timeout=$1 start=$SECONDS
  until health_report >/dev/null 2>&1; do
    if (( SECONDS - start >= timeout )); then health_report || true; return 1; fi
    sleep 10
  done
  health_report
}
