#!/bin/bash
# deploy/tests/exposure-test.sh - proves deploy/lib.sh's exposure checks (exposed_listeners, exposed_container_ports)
# flag every non-loopback listener/binding except SSH and Caddy, and nothing on loopback.
# Regression test for docs/bugs/fabric-ports-on-all-interfaces.md.
#
#   bash deploy/tests/exposure-test.sh --fake    no Docker, no ss needed; changes nothing
#   bash deploy/tests/exposure-test.sh --real    prints what the real host reports (read-only), no pass/fail on content
#
# --fake replaces `ss` and `docker` with shell functions that print fixed output in the exact formats the checks parse
# (`ss -Htlnp`; `docker ps --format '{{.Names}}'`; `docker port NAME`), taken from the VM's report (0.0.0.0 and [::]
# bindings of every Fabric port) plus edge cases: systemd-resolved's 127.0.0.53%lo, [::1], IPv4-mapped loopback,
# "*" (all addresses), a specific interface address, Caddy's allowed 80/443 and a non-Caddy container on 80.
set -uo pipefail
mode=${1:-}
case "$mode" in --fake|--real) ;; *) echo "usage: $0 --fake | --real" >&2; exit 2;; esac

here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
export BE_ROOT=$work/opt FSAMPLES=$work/fabric-samples
mkdir -p "$BE_ROOT" "$FSAMPLES/test-network"
# shellcheck source=SCRIPTDIR/../lib.sh
. "$here/../lib.sh"
set +e
trap - ERR
trap 'rm -rf "$work"' EXIT

if [ "$mode" = --real ]; then
  echo "exposed_listeners:";       exposed_listeners       | sed 's/^/  /'
  echo "exposed_container_ports:"; exposed_container_ports | sed 's/^/  /'
  echo "(empty lists = nothing but 22/80/443 faces the network)"
  exit 0
fi

pass=0 fail=0
expect_eq() {   # expect_eq DESCRIPTION EXPECTED ACTUAL
  if [ "$2" = "$3" ]; then pass=$((pass + 1)); printf '  ok    %s\n' "$1"
  else fail=$((fail + 1)); printf '  FAIL  %s\n        expected: %s\n        got:      %s\n' "$1" "$2" "$3"; fi
}
sorted() { sort | tr '\n' ' ' | sed 's/ $//'; }

echo "== exposed_listeners (ss -Htlnp)"
SS_OUT=""
ss() { printf '%s' "$SS_OUT"; }
SS_OUT='LISTEN 0 4096 0.0.0.0:22 0.0.0.0:* users:(("sshd",pid=801,fd=3))
LISTEN 0 4096 [::]:22 [::]:* users:(("sshd",pid=801,fd=4))
LISTEN 0 4096 127.0.0.53%lo:53 0.0.0.0:* users:(("systemd-resolve",pid=500,fd=14))
LISTEN 0 4096 127.0.0.1:8080 0.0.0.0:* users:(("docker-proxy",pid=9001,fd=7))
LISTEN 0 4096 [::1]:5432 [::]:*
LISTEN 0 4096 [::ffff:127.0.0.1]:5001 *:*
'
expect_eq "fixed VM after the fix: only 22 public, rest loopback" "" "$(exposed_listeners | sorted)"
SS_OUT+='LISTEN 0 4096 0.0.0.0:7051 0.0.0.0:* users:(("docker-proxy",pid=9101,fd=7))
LISTEN 0 4096 [::]:7051 [::]:* users:(("docker-proxy",pid=9108,fd=7))
LISTEN 0 4096 0.0.0.0:17054 0.0.0.0:* users:(("docker-proxy",pid=9201,fd=7))
LISTEN 0 4096 *:9443 *:*
LISTEN 0 4096 172.31.5.10:9444 0.0.0.0:*
LISTEN 0 4096 0.0.0.0:80 0.0.0.0:* users:(("docker-proxy",pid=9301,fd=7))
LISTEN 0 4096 [::]:443 [::]:* users:(("docker-proxy",pid=9302,fd=7))
'
expect_eq "VM as reported: every Fabric port on 0.0.0.0 / [::] / * / an interface address is flagged; 22/80/443 are not" \
  '*:9443  0.0.0.0:17054 users:(("docker-proxy",pid=9201,fd=7)) 0.0.0.0:7051 users:(("docker-proxy",pid=9101,fd=7)) 172.31.5.10:9444  [::]:7051 users:(("docker-proxy",pid=9108,fd=7))' \
  "$(exposed_listeners | sorted)"
SS_OUT=""
expect_eq "nothing listening at all" "" "$(exposed_listeners | sorted)"

echo "== exposed_container_ports (docker ps + docker port)"
declare -A PORTS
docker() {
  case "$1" in
    ps)   printf '%s\n' "${!PORTS[@]}" ;;
    port) printf '%s' "${PORTS[$2]-}" ;;
    *)    return 1 ;;
  esac
}
PORTS=(
  [peer0.org1.example.com]=$'7051/tcp -> 0.0.0.0:7051\n7051/tcp -> [::]:7051\n9444/tcp -> 0.0.0.0:9444\n9444/tcp -> [::]:9444\n'
  [ca_org1]=$'7054/tcp -> 0.0.0.0:7054\n17054/tcp -> 0.0.0.0:17054\n'
  [blockevidence-caddy-1]=$'80/tcp -> 0.0.0.0:80\n443/tcp -> 0.0.0.0:443\n443/udp -> 0.0.0.0:443\n'
  [blockevidence-postgres-1]=$'5432/tcp -> 127.0.0.1:5432\n'
  [someone-else-web]=$'80/tcp -> 0.0.0.0:80\n'
  [dev-peer0.org1.example.com-evidence_1.3-abc]=''
)
expect_eq "VM as reported: Fabric's 0.0.0.0/[::] bindings and a non-Caddy container on 80 are flagged; Caddy 80/443 and loopback are not" \
  'ca_org1 17054/tcp -> 0.0.0.0:17054 ca_org1 7054/tcp -> 0.0.0.0:7054 peer0.org1.example.com 7051/tcp -> 0.0.0.0:7051 peer0.org1.example.com 7051/tcp -> [::]:7051 peer0.org1.example.com 9444/tcp -> 0.0.0.0:9444 peer0.org1.example.com 9444/tcp -> [::]:9444 someone-else-web 80/tcp -> 0.0.0.0:80' \
  "$(exposed_container_ports | sorted)"
PORTS=(
  [peer0.org1.example.com]=$'7051/tcp -> 127.0.0.1:7051\n9444/tcp -> 127.0.0.1:9444\n'
  [ca_org1]=$'7054/tcp -> 127.0.0.1:7054\n17054/tcp -> 127.0.0.1:17054\n'
  [blockevidence-caddy-1]=$'80/tcp -> 0.0.0.0:80\n443/tcp -> 0.0.0.0:443\n'
)
expect_eq "after fabric-rebind.sh: nothing flagged" "" "$(exposed_container_ports | sorted)"
PORTS=()
expect_eq "no containers" "" "$(exposed_container_ports | sorted)"

echo
echo "$pass passed, $fail failed"
(( fail == 0 ))
