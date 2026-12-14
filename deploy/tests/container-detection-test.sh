#!/bin/bash
# deploy/tests/container-detection-test.sh - proves deploy/lib.sh's existence checks (container_state, container_exists,
# volume_exists, network_exists, fabric_leftovers) have no false positive and no false negative.
# Regression test for docs/bugs/fabric-up-preflight-false-positive.md.
#
#   bash deploy/tests/container-detection-test.sh --fake         no Docker needed; changes nothing
#   bash deploy/tests/container-detection-test.sh --real         against the real daemon, read-only; on a daemon with no
#                                                                Fabric objects it also requires fabric_leftovers to be empty
#   bash deploy/tests/container-detection-test.sh --real-create  as --real, then creates (never starts) a container named
#                                                                exactly ca_org1 plus look-alikes, checks, and removes them.
#                                                                Only on a daemon with NO containers (it refuses otherwise)
#
# --fake replaces `docker` with a shell function that answers `ps -a`, `volume ls`, `network ls` and `info` from
# fixed lists. That is the exact interface the checks use, so every edge case can be written down without a daemon:
# empty host, full network, look-alike names only, a mix, a daemon that does not answer.
# --real cross-checks each answer against `docker container/volume/network inspect`'s EXIT CODE (reliable; only its
# stdout on a missing object is not, which was the bug).
# Exit 0 = every check passed; the last line says how many ran.
set -uo pipefail
mode=${1:-}
case "$mode" in --fake|--real|--real-create) ;; *) echo "usage: $0 --fake | --real | --real-create" >&2; exit 2;; esac

here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
# lib.sh reads only paths from these; empty temp dirs = no crypto and no wallet on this "host".
export BE_ROOT=$work/opt FSAMPLES=$work/fabric-samples
mkdir -p "$BE_ROOT/fabric/wallet" "$FSAMPLES/test-network/organizations"
# shellcheck source=SCRIPTDIR/../lib.sh
. "$here/../lib.sh"
set +e          # lib.sh turns errexit on; this test counts failures itself instead.
trap - ERR
trap 'rm -rf "$work"' EXIT

pass=0 fail=0
ok()  { pass=$((pass + 1)); printf '  ok    %s\n' "$*"; }
bad() { fail=$((fail + 1)); printf '  FAIL  %s\n' "$*"; }
expect_eq() {   # expect_eq DESCRIPTION EXPECTED ACTUAL
  if [ "$2" = "$3" ]; then ok "$1"; else bad "$1: expected [$2], got [$3]"; fi
}
all_names=("${FABRIC_CAS[@]}" "$FABRIC_ORDERER" "${FABRIC_PEERS[@]}")
# Names that differ from a real one by a prefix, a suffix, or a regex metacharacter (the dots in orderer.example.com).
lookalike_containers=(dev-peer0.org1.example.com-evidence_1.3-f45751eb peer0.org1.example.com.old xca_org1 ca_org10
                      ordererXexample.com orderer-example-com peer0Xorg2.example.com)
lookalike_volumes=(compose_peer0.org1.example.com_backup xcompose_orderer.example.com blockevidence_postgres-data-old)
lookalike_networks=(fabric_test2 xfabric_test fabric-test)

if [ "$mode" = --fake ]; then
  FAKE_PS="" FAKE_VOLUMES="" FAKE_NETWORKS="" FAKE_DOWN=0
  docker() {
    if (( FAKE_DOWN )); then echo "Cannot connect to the Docker daemon" >&2; return 1; fi
    case "$1 ${2:-}" in
      "info "*)       return 0 ;;
      "ps -a")        [ -n "$FAKE_PS" ] && printf '%s\n' "$FAKE_PS"; return 0 ;;
      "volume ls")    [ -n "$FAKE_VOLUMES" ] && printf '%s\n' "$FAKE_VOLUMES"; return 0 ;;
      "network ls")   [ -n "$FAKE_NETWORKS" ] && printf '%s\n' "$FAKE_NETWORKS"; return 0 ;;
      *) echo "fake docker: unexpected call: docker $*" >&2; return 1 ;;
    esac
  }
  tab=$'\t'
  lines() { local IFS=$'\n'; echo "$*"; }

  echo "F1 empty host (no containers, volumes or networks) -> nothing found"
  FAKE_NETWORKS=$(lines bridge host none)
  for c in "${all_names[@]}"; do expect_eq "container_state $c" missing "$(container_state "$c")"; done
  expect_eq "fabric_leftovers" "" "$(fabric_leftovers)"

  echo "F2 complete network, mixed states -> everything found, states exact"
  FAKE_PS=$(lines "ca_orderer${tab}running" "ca_org1${tab}running" "ca_org2${tab}exited" "orderer.example.com${tab}running" \
                  "peer0.org1.example.com${tab}created" "peer0.org2.example.com${tab}running" "blockevidence-backend-1${tab}running")
  FAKE_VOLUMES=$(lines compose_orderer.example.com compose_peer0.org1.example.com compose_peer0.org2.example.com \
                       blockevidence_postgres-data blockevidence_ipfs-data)
  FAKE_NETWORKS=$(lines bridge host none fabric_test blockevidence_default)
  expect_eq "container_state ca_org2" exited "$(container_state ca_org2)"
  expect_eq "container_state peer0.org1.example.com" created "$(container_state peer0.org1.example.com)"
  expect_eq "container_running orderer.example.com" yes "$(container_running orderer.example.com && echo yes || echo no)"
  expect_eq "container_running ca_org2 (exited)" no "$(container_running ca_org2 && echo yes || echo no)"
  expect_eq "fabric_leftovers" "$(lines "Docker network fabric_test" "container ca_orderer (running)" "container ca_org1 (running)" \
      "container ca_org2 (exited)" "container orderer.example.com (running)" "container peer0.org1.example.com (created)" \
      "container peer0.org2.example.com (running)" "volume compose_orderer.example.com" "volume compose_peer0.org1.example.com" \
      "volume compose_peer0.org2.example.com" "volume blockevidence_postgres-data")" "$(fabric_leftovers)"

  echo "F3 look-alike names only -> nothing found (no false positive)"
  FAKE_PS=$(for n in "${lookalike_containers[@]}"; do echo "$n${tab}running"; done)
  FAKE_VOLUMES=$(lines "${lookalike_volumes[@]}")
  FAKE_NETWORKS=$(lines bridge host none "${lookalike_networks[@]}")
  for c in "${all_names[@]}"; do expect_eq "container_state $c" missing "$(container_state "$c")"; done
  expect_eq "volume_exists compose_peer0.org1.example.com" no "$(volume_exists compose_peer0.org1.example.com && echo yes || echo no)"
  expect_eq "network_exists fabric_test" no "$(network_exists fabric_test && echo yes || echo no)"
  expect_eq "fabric_leftovers" "" "$(fabric_leftovers)"

  echo "F4 look-alikes plus one real container and one real volume -> exactly those two (no false negative)"
  FAKE_PS=$(lines "$FAKE_PS" "ca_org2${tab}created")
  FAKE_VOLUMES=$(lines "$FAKE_VOLUMES" compose_orderer.example.com)
  expect_eq "fabric_leftovers" "$(lines "container ca_org2 (created)" "volume compose_orderer.example.com")" "$(fabric_leftovers)"

  echo "F5 files: crypto and wallet entries on an otherwise empty host"
  FAKE_PS="" FAKE_VOLUMES="" FAKE_NETWORKS=$(lines bridge host none)
  mkdir -p "$TEST_NETWORK/organizations/peerOrganizations"; : > "$BE_FABRIC_DIR/wallet/some-user.id"
  expect_eq "fabric_leftovers" "$(lines "crypto material in $TEST_NETWORK/organizations" "wallet entries in $BE_FABRIC_DIR/wallet")" "$(fabric_leftovers)"
  rm -rf "$TEST_NETWORK/organizations/peerOrganizations" "$BE_FABRIC_DIR/wallet/some-user.id"

  echo "F6 Docker does not answer -> fabric_leftovers FAILS (never reports a clean host)"
  FAKE_DOWN=1
  if out=$(fabric_leftovers 2>&1); then bad "fabric_leftovers succeeded with Docker down: [$out]"
  else expect_eq "error names the daemon" yes "$([[ $out == *"Docker daemon does not answer"* ]] && echo yes || echo no)"; fi
  FAKE_DOWN=0

  echo "F7 the old check, for the record: docker inspect -f ... || echo missing on a missing object"
  # The real Docker CLI prints an empty line on stdout for a missing object; reproduce that and show the old form breaks.
  old_inspect() { echo ""; return 1; }
  old_state=$(old_inspect 2>/dev/null || echo missing)
  expect_eq "old form yields a two-line value, not 'missing'" yes "$([ "$old_state" != missing ] && [ "$old_state" = $'\nmissing' ] && echo yes || echo no)"
else
  require_docker
  echo "R1 every Fabric name: container_exists agrees with the exit code of docker container inspect"
  for c in "${all_names[@]}" "${lookalike_containers[@]}" "be-test-no-such-$RANDOM$RANDOM"; do
    truth=no; docker container inspect "$c" >/dev/null 2>&1 && truth=yes
    expect_eq "container $c" "$truth" "$(container_exists "$c" && echo yes || echo no)"
  done
  echo "R2 volumes and networks agree with docker volume/network inspect"
  for v in "${FABRIC_VOLUMES[@]}" "${COMPOSE_PROJECT}_postgres-data" "${lookalike_volumes[@]}"; do
    truth=no; docker volume inspect "$v" >/dev/null 2>&1 && truth=yes
    expect_eq "volume $v" "$truth" "$(volume_exists "$v" && echo yes || echo no)"
  done
  for n in "$FABRIC_NETWORK" "${lookalike_networks[@]}"; do
    truth=no; docker network inspect "$n" >/dev/null 2>&1 && truth=yes
    expect_eq "network $n" "$truth" "$(network_exists "$n" && echo yes || echo no)"
  done
  any_fabric=no
  for c in "${all_names[@]}"; do docker container inspect "$c" >/dev/null 2>&1 && any_fabric=yes; done
  for v in "${FABRIC_VOLUMES[@]}" "${COMPOSE_PROJECT}_postgres-data"; do docker volume inspect "$v" >/dev/null 2>&1 && any_fabric=yes; done
  docker network inspect "$FABRIC_NETWORK" >/dev/null 2>&1 && any_fabric=yes
  if [ "$any_fabric" = no ]; then
    echo "R3 this daemon has no Fabric objects -> fabric_leftovers must be empty (the reported bug)"
    expect_eq "fabric_leftovers" "" "$(fabric_leftovers)"
  else
    echo "R3 this daemon has Fabric objects -> fabric_leftovers must list them"
    expect_eq "fabric_leftovers is not empty" yes "$([ -n "$(fabric_leftovers)" ] && echo yes || echo no)"
  fi
  if [ "$mode" = --real-create ]; then
    echo "R4 create (not start) a container named exactly ca_org1, plus look-alikes -> only ca_org1 is found"
    if [ -n "$(docker ps -aq)" ]; then
      bad "--real-create needs a daemon with no containers (this one has $(docker ps -aq | wc -l)); nothing was created"
    else
      docker pull -q busybox:1.36 >/dev/null
      for n in ca_org1 xca_org1 ca_org10 dev-peer0.org1.example.com-evidence_1.3-test; do
        docker create --name "$n" busybox:1.36 true >/dev/null
      done
      expect_eq "fabric_leftovers" "container ca_org1 (created)" "$(fabric_leftovers)"
      expect_eq "container_state peer0.org1.example.com (dev-peer look-alike exists)" missing "$(container_state peer0.org1.example.com)"
      docker rm -f ca_org1 xca_org1 ca_org10 dev-peer0.org1.example.com-evidence_1.3-test >/dev/null
      expect_eq "after cleanup: fabric_leftovers" "" "$(fabric_leftovers)"
    fi
  fi
fi

echo "$pass passed, $fail failed ($mode)"
(( fail == 0 ))
