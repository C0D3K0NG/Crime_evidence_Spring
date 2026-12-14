#!/bin/bash
# deploy/fabric-rebind.sh - make a RUNNING Fabric network publish its ports on 127.0.0.1 only, keeping the SAME ledger,
# channel, chaincode, crypto, CA databases and wallet (docs/bugs/fabric-ports-on-all-interfaces.md).
#
#   sudo deploy/fabric-rebind.sh
#
# Why it is needed: a network keeps the port-binding default it was created with. fabric_test was created before
# /etc/docker/daemon.json had "default-network-opts", so its containers publish on 0.0.0.0 and [::]. The option cannot
# be changed on an existing network: the network must be recreated, and with it the containers attached to it.
#
# What it does, in order (each step checked; it stops at the first failure and says what to do):
#   1 preflight     network complete; only known containers attached to fabric_test; nothing to do if already bound
#   2 running       fabric-restart.sh, so the "before" evidence comes from a serving network
#   3 evidence      ledger (height + current block hash), committed chaincode definition, crypto, CA databases, wallet,
#                   the ledger volumes' creation times
#   4 backup        backup-identities.sh (hot); no backup, no change
#   5 stop + daemon Caddy and backend stopped, peers -> orderer -> CAs stopped; daemon.json updated and Docker
#                   restarted if needed; the running daemon must then really give new networks the loopback default
#   6 remove        the backend's and the Fabric containers (NOT their volumes) and the fabric_test network
#   7 recreate      orderer + peers with `network.sh up` (with existing crypto it only runs `docker compose up -d`
#                   against the existing ledger volumes, which creates fabric_test again), then the CAs from
#                   compose/compose-ca.yaml on that network (as fabric-up.sh stage 2), then fabric-restart.sh's
#                   checks; the application services that were running before are started again
#   8 compare       every item from step 3 must be identical; no Fabric port may be published off loopback; health
# Never runs network.sh down, never removes a volume, never touches organizations/ or the wallet.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
mkdir -p "$BE_LOG_DIR"
LOG=$BE_LOG_DIR/fabric-rebind-$(date -u +%Y%m%dT%H%M%SZ).log
exec > >(tee -a "$LOG") 2>&1
info "full log: $LOG"
# Test hook only (TEST_CHECKLIST EC2-L.24, on Docker Desktop, whose daemon config is not /etc/docker/daemon.json and whose
# port forwarder ignores host_binding_ipv4): skip the daemon.json step and report the network's option and the
# bindings instead of requiring them. The loopback binding itself is proven on Docker 29.10.2 + Compose 5.8.1, the VM's
# versions (EC2-L.24 probe). Never set on the VM. (A network pre-created by hand is NOT a substitute: Compose rejects it,
# "needs to be recreated - option ... has changed", because it lacks Compose's own labels.)
skip_daemon=${BE_REBIND_SKIP_DAEMON:-0}

fabric_names=("${FABRIC_CAS[@]}" "$FABRIC_ORDERER" "${FABRIC_PEERS[@]}")
# exposed_container_ports lines start with the container name; keep only Fabric's (exact first field).
fabric_exposed() { exposed_container_ports | awk -v names=" ${fabric_names[*]} " 'index(names, " " $1 " ")' || true; }

stage "1/8 preflight"
require_docker
missing=()
for c in "${fabric_names[@]}"; do if ! container_exists "$c"; then missing+=("container $c"); fi; done
for v in "${FABRIC_VOLUMES[@]}"; do if ! volume_exists "$v"; then missing+=("ledger volume $v"); fi; done
network_exists "$FABRIC_NETWORK" || missing+=("network $FABRIC_NETWORK")
if (( ${#missing[@]} > 0 )); then
  printf '    missing: %s\n' "${missing[@]}"
  die "there is no complete network to rebind (deploy/README.md troubleshooting, \"Fabric didn't come back\")"
fi
# Only containers this deployment owns may be attached; anything else would be removed from under someone.
attached=$(docker network inspect -f '{{range .Containers}}{{.Name}}{{"\n"}}{{end}}' "$FABRIC_NETWORK" | sed '/^$/d')
while IFS= read -r c; do
  [ -n "$c" ] || continue
  case " ${fabric_names[*]} $BACKEND_CONTAINER " in *" $c "*) continue ;; esac
  case "$c" in dev-peer*) continue ;; esac
  die "unexpected container $c is attached to $FABRIC_NETWORK; not touching anything"
done <<<"$attached"
if network_binds_loopback "$FABRIC_NETWORK" && [ -z "$(fabric_exposed)" ]; then
  info "$FABRIC_NETWORK already binds published ports to 127.0.0.1 and no Fabric port is exposed: nothing to do"
  stage "done (no change)"
  exit 0
fi
info "Fabric ports published off loopback now:"
fabric_exposed | sed 's/^/      /'

stage "2/8 make sure the network is running and serving"
bash "$DEPLOY_DIR/fabric-restart.sh"

# evidence FILE: everything this script must leave unchanged, as text, so before/after is a plain diff.
evidence() {
  fabric_cli
  {
    echo "ledger:      $(peer channel getinfo -c "$CHANNEL" 2>/dev/null | sed -n 's/^Blockchain info: //p')"
    echo "chaincode:   $(peer lifecycle chaincode querycommitted -C "$CHANNEL" -n "$CC_NAME" -O json 2>/dev/null | jq -c '{version, sequence}')"
    echo "crypto:      $(find "$TEST_NETWORK/organizations" -type f ! -path '*/fabric-ca/*' -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -c1-16)"
    echo "CA dbs:      $(find "$TEST_NETWORK/organizations/fabric-ca" -name 'fabric-ca-server.db' -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -c1-16)"
    echo "wallet:      $(find "$BE_FABRIC_DIR/wallet" -type f -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -c1-16) ($(find "$BE_FABRIC_DIR/wallet" -name cert.pem | wc -l) entries)"
    local v
    for v in "${FABRIC_VOLUMES[@]}"; do echo "volume:      $v created $(docker volume inspect -f '{{.CreatedAt}}' "$v")"; done
  } > "$1"
}

stage "3/8 evidence before"
before=$BE_ROOT/.rebind-before.txt after=$BE_ROOT/.rebind-after.txt
evidence "$before"
sed 's/^/    /' "$before"
grep -q '"height"' "$before" || die "could not read the ledger before the change; not touching anything"

stage "4/8 backup (must succeed)"
bash "$DEPLOY_DIR/backup-identities.sh" || die "the backup failed; nothing was changed"

stage "5/8 stop the application and Fabric; Docker daemon defaults"
app_running=$(dc ps --services --status running 2>/dev/null | tr '\n' ' ')
info "application services running now: ${app_running:-none}"
dc stop caddy backend >/dev/null 2>&1 || true
docker stop -t 30 "${FABRIC_PEERS[@]}" >/dev/null
docker stop -t 30 "$FABRIC_ORDERER" >/dev/null
docker stop -t 10 "${FABRIC_CAS[@]}" >/dev/null
mapfile -t devpeers < <(docker ps -aq --filter name=dev-peer)   # chaincode containers; the peer relaunches them
if (( ${#devpeers[@]} > 0 )); then docker stop "${devpeers[@]}" >/dev/null; fi
if (( skip_daemon )); then
  warn "BE_REBIND_SKIP_DAEMON=1 (test only): daemon.json not checked or changed"
else
  if daemon_json_current; then
    info "/etc/docker/daemon.json already current"
  else
    write_daemon_json
    info "/etc/docker/daemon.json updated (previous copy: /etc/docker/daemon.json.bak.*)"
  fi
  # Also covers "written earlier but Docker never restarted": the file alone changes nothing until dockerd reloads it.
  # Everything of ours is stopped at this point; Postgres and IPFS (restart: unless-stopped) come back by themselves.
  if ! daemon_binds_loopback; then
    systemctl restart docker
    require_docker
    info "Docker restarted to load it"
  fi
  daemon_binds_loopback ||
    die "the running Docker daemon does not give new networks host_binding_ipv4=127.0.0.1 (docker $(docker version --format '{{.Server.Version}}')). Nothing was removed yet: sudo deploy/fabric-restart.sh brings the network back as it was"
  info "verified: new networks bind published ports to 127.0.0.1"
fi

stage "6/8 remove the Fabric containers and $FABRIC_NETWORK (volumes, crypto, CA databases and wallet stay)"
dc rm -sf backend >/dev/null 2>&1 || true
docker rm "${fabric_names[@]}" >/dev/null
mapfile -t devpeers < <(docker ps -aq --filter name=dev-peer)
if (( ${#devpeers[@]} > 0 )); then docker rm "${devpeers[@]}" >/dev/null; fi
docker network rm "$FABRIC_NETWORK" >/dev/null
for v in "${FABRIC_VOLUMES[@]}"; do volume_exists "$v" || die "ledger volume $v disappeared - stop and restore from $BE_BACKUP_DIR"; done
info "containers and network removed; the three ledger volumes are still there"

stage "7/8 recreate with the same volumes"
# With organizations/ present, network.sh up generates nothing and starts no CA: it runs `docker compose up -d` for
# the orderer and peers, which reattaches the existing compose_* volumes (same project "compose", same names).
( cd "$TEST_NETWORK" && ./network.sh up -s leveldb ) || die "network.sh up failed - its output is above and in $LOG"
# network.sh ignores docker compose's exit status (it only runs `docker ps -a` afterwards), so check the result here.
for c in "$FABRIC_ORDERER" "${FABRIC_PEERS[@]}"; do
  container_exists "$c" || die "network.sh up did not create $c (read the docker compose message above). Volumes are intact: deploy/ROLLBACK.md"
done
if (( skip_daemon )); then
  info "test mode: $FABRIC_NETWORK host_binding_ipv4=[$(docker network inspect -f '{{index .Options "com.docker.network.bridge.host_binding_ipv4"}}' "$FABRIC_NETWORK")]"
else
  network_binds_loopback "$FABRIC_NETWORK" || die "$FABRIC_NETWORK was recreated without host_binding_ipv4=127.0.0.1"
  info "$FABRIC_NETWORK recreated with host_binding_ipv4=127.0.0.1"
fi
# The CAs' state is in organizations/fabric-ca/<org>/ (bind mounts), so a new container serves the same database.
printf 'networks:\n  test:\n    external: true\n    name: %s\n' "$FABRIC_NETWORK" > "$BE_ROOT/ca-external-net.yaml"
( cd "$TEST_NETWORK" && docker compose -f compose/compose-ca.yaml -f "$BE_ROOT/ca-external-net.yaml" up -d ) ||
  die "could not start the CAs"
for v in "${FABRIC_VOLUMES[@]}"; do volume_exists "$v" || die "ledger volume $v is missing after the recreate"; done
bash "$DEPLOY_DIR/fabric-restart.sh"
if [ -n "$app_running" ]; then
  # shellcheck disable=SC2086  # a list of service names
  dc up -d $app_running
fi

stage "8/8 compare with the evidence from before"
evidence "$after"
if diff -u "$before" "$after" >/dev/null; then
  sed 's/^/    same  /' "$after"
else
  diff -u "$before" "$after" | sed 's/^/    /'
  die "something differs from before (lines above); the backup from step 4 is in $BE_BACKUP_DIR"
fi
if (( skip_daemon )); then
  info "test mode: Fabric bindings now:"; fabric_exposed | sed 's/^/      /'
else
  [ -z "$(fabric_exposed)" ] || { fabric_exposed | sed 's/^/      /'; die "Fabric ports are still published off loopback"; }
  info "no Fabric port is published off loopback"
fi
rm -f "$before" "$after"
if [[ " $app_running " == *" backend "* ]]; then
  # The application's checks only; the full health-check.sh (with its exposure stage) is the operator's next command.
  wait_backend_healthy 300 || die "the network is rebound and unchanged, but the backend is not healthy: docker logs $BACKEND_CONTAINER"
  health_wait 300 || die "the network is rebound and unchanged, but not every component is UP yet: sudo deploy/health-check.sh"
  info "backend healthy; ledger, wallet and eventSync UP"
fi
if (( skip_daemon )); then
  stage "done (test mode): recreated; ledger, chaincode, crypto, CA databases and wallet unchanged; bindings not enforced"
else
  stage "done: Fabric publishes on 127.0.0.1 only; ledger, chaincode, crypto, CA databases and wallet unchanged"
fi
