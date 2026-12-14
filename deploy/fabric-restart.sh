#!/bin/bash
# deploy/fabric-restart.sh - brings the EXISTING Fabric network back after an instance stop/start or a reboot.
#
#   sudo deploy/fabric-restart.sh          (boot.sh runs it on every boot; safe to run by hand any time)
#
# Only ever `docker start`s the containers network.sh created, in the order FABRIC_RUNBOOK section 2 uses (CAs,
# orderer, peers). It never runs network.sh, never runs Compose for Fabric, and never removes anything, so the ledger
# volumes, the CA databases, the crypto and the wallet are exactly as they were. Already-running containers are left
# alone. test-network's containers have no restart policy, which is why this script exists: Docker does not bring them
# back on its own after a reboot.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root

stage "the network must already exist (this script never creates one)"
missing=()
for c in "${FABRIC_CAS[@]}" "$FABRIC_ORDERER" "${FABRIC_PEERS[@]}"; do
  [ "$(container_state "$c")" = missing ] && missing+=("container $c")
done
for v in "${FABRIC_VOLUMES[@]}"; do
  docker volume inspect "$v" >/dev/null 2>&1 || missing+=("ledger volume $v")
done
if (( ${#missing[@]} > 0 )); then
  printf '    missing: %s\n' "${missing[@]}"
  die "there is no complete network to restart. First time on this VM: sudo deploy/fabric-up.sh. If it existed before, something removed it: see deploy/README.md troubleshooting (\"Fabric didn't come back\") before running anything else."
fi
info "all six containers and the three ledger volumes exist"

stage "certificate authorities"
docker start "${FABRIC_CAS[@]}" >/dev/null
wait_until 60 2 "ca_org1 answers on 127.0.0.1:7054" ca_answers || die "ca_org1 did not come up: docker logs --tail 50 ca_org1"

stage "orderer"
docker start "$FABRIC_ORDERER" >/dev/null
wait_until 30 2 "$FABRIC_ORDERER running" container_running "$FABRIC_ORDERER" || die "docker logs --tail 50 $FABRIC_ORDERER"

stage "peers"
docker start "${FABRIC_PEERS[@]}" >/dev/null
for p in "${FABRIC_PEERS[@]}"; do
  wait_until 30 2 "$p running" container_running "$p" || die "docker logs --tail 50 $p"
done

stage "channel $CHANNEL answers (the orderer can take ~10-30 s to elect a leader after a start)"
fabric_cli
peer_ok() { peer channel getinfo -c "$CHANNEL"; }
# Fetching the latest config block goes through the ORDERER, so this proves new transactions can be ordered too,
# not just that the peer can read its own copy of the ledger.
orderer_ok() {
  peer channel fetch config "$BE_ROOT/.restart-config.pb" -c "$CHANNEL" -o localhost:7050 \
    --ordererTLSHostnameOverride orderer.example.com --tls --cafile "$ORDERER_CA"
}
wait_until 120 5 "peer0.org1 serves $CHANNEL" peer_ok || die "peer0.org1 does not answer for $CHANNEL: docker logs --tail 50 peer0.org1.example.com"
wait_until 120 5 "the orderer serves $CHANNEL" orderer_ok || die "the orderer does not serve $CHANNEL: docker logs --tail 50 $FABRIC_ORDERER"
rm -f "$BE_ROOT/.restart-config.pb"
committed=$(peer lifecycle chaincode querycommitted -C "$CHANNEL" -n "$CC_NAME" -O json 2>/dev/null) ||
  die "chaincode $CC_NAME is not committed on $CHANNEL"
height=$(peer channel getinfo -c "$CHANNEL" 2>/dev/null | sed -n 's/.*"height":\([0-9]*\).*/\1/p')
info "ledger height $height; $CC_NAME $(jq -r '"\(.version) sequence \(.sequence)"' <<<"$committed")"
info "chaincode containers (dev-peer*) are started by the peers on the first transaction"
