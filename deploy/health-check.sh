#!/bin/bash
# deploy/health-check.sh - is the deployment healthy right now?
#
#   sudo deploy/health-check.sh [--wait SECONDS] [--restart-backend-once] [--public]
#
# Checks, as the seeded ADMIN over 127.0.0.1:8080, that /actuator/health is UP with ledger, wallet and eventSync
# all UP, and prints every component. --wait keeps trying for that long (boot.sh: 300). --public also checks
# https://$BLOCKEVIDENCE_PUBLIC_HOST (api.blockevidence.me) through Caddy and prints the certificate's issuer and expiry.
# --restart-backend-once: if the components are still not UP when the wait runs out, restart the backend ONCE and
# check again. The event listener reconnects to a restarted peer by itself (EventSyncListener backoff); this is the
# fallback if it is still backing off long after Fabric came back. Never more than one restart, so it cannot loop.
# Always also checks exposure, last (so the application's state is printed first even when exposure fails): nothing
# but SSH (22) and Caddy (80/443) may listen on, or be published to, a non-loopback address (docs/bugs/fabric-ports-on-all-interfaces.md). The security group is the first barrier; this
# checks the second.
# Exit 0 = healthy, 1 = not.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
wait_s=0; restart_once=0; public=0
while (( $# )); do
  case $1 in
    --wait) wait_s=$2; shift 2 ;;
    --restart-backend-once) restart_once=1; shift ;;
    --public) public=1; shift ;;
    *) die "unknown option $1" ;;
  esac
done

stage "backend container"
wait_backend_healthy "$(( wait_s > 60 ? wait_s : 60 ))" || die "the backend container is not healthy"

stage "ADMIN /actuator/health (ledger, wallet, eventSync must be UP)"
if ! health_wait "$wait_s"; then
  (( restart_once )) || die "not every required component is UP"
  info "restarting the backend once"
  dc restart backend
  wait_backend_healthy 300 || die "the backend did not come back after the restart"
  health_wait 180 || die "still not every required component is UP after one restart"
fi

if (( public )); then
  host=$(require_env BLOCKEVIDENCE_PUBLIC_HOST)
  stage "public https://$host (through Caddy)"
  pub_ok() { curl -sS --max-time 10 "https://$host/actuator/health" | jq -e '.status == "UP"'; }
  # A first certificate takes a few seconds to a minute; a renewed one is already on Caddy's volume.
  wait_until 120 10 "https://$host/actuator/health answers UP with a trusted certificate" pub_ok ||
    die "the public URL does not answer. Caddy's view: docker logs --tail 50 ${COMPOSE_PROJECT}-caddy-1"
  cert=$(echo | openssl s_client -servername "$host" -connect "$host:443" 2>/dev/null | openssl x509 -noout -issuer -enddate 2>/dev/null || true)
  info "certificate: $(tr '\n' ' ' <<<"$cert")"
fi
stage "exposure: only 22, 80 and 443 may face the network"
exposed=$(exposed_listeners; exposed_container_ports)
if [ -n "$exposed" ]; then
  while IFS= read -r line; do info "EXPOSED: $line"; done <<<"$exposed"
  die "ports other than 22/80/443 are reachable on a non-loopback address (if they are Fabric's: sudo deploy/fabric-rebind.sh)"
fi
info "listening on non-loopback addresses: $(ss -Htln | awk '{print $4}' | { grep -vE '^(127\.|\[::1\]|\[::ffff:127\.)' || true; } | sort -u | tr '\n' ' ')"

stage "healthy"
