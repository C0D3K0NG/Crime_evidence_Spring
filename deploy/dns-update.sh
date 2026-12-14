#!/bin/bash
# deploy/dns-update.sh - points BLOCKEVIDENCE_PUBLIC_HOST (api.blockevidence.me, the backend) at this instance's
# CURRENT public IPv4, through the Cloudflare API (D-099, D-102).
#
# It reads and writes ONLY the records named exactly BLOCKEVIDENCE_PUBLIC_HOST. It refuses to run for the apex or
# www.<apex> (lib.sh backend_host_problem): those records belong to the frontend on Vercel and are maintained by hand
# in the Cloudflare dashboard, never by this script.
#
#   sudo deploy/dns-update.sh [--wait-dns]
#
# Every stop/start of the instance gives it a new public IP (no Elastic IP: it costs credits while the instance is
# stopped), so boot.sh runs this first on every boot. The IP comes from the instance metadata service with IMDSv2 (a
# session token first, then the request), which also works with "IMDSv2 required", the launch setting the runbook uses.
#
# The record it keeps: exactly ONE `A` record for the host, proxied=false ("DNS only", grey cloud) and TTL 60.
#   - proxied=false: Caddy terminates TLS itself and Let's Encrypt's HTTP-01 check must reach port 80 of THIS
#     instance. Behind Cloudflare's proxy, the browser would see Cloudflare's certificate, and the client IP in the audit
#     log would be Cloudflare's.
#   - TTL 60: after a start, resolvers forget the previous boot's address within a minute.
#   It never deletes records. More than one A record for the host is an error for the operator to fix in the
#   dashboard. An AAAA record is warned about (the instance has no IPv6, and Let's Encrypt prefers IPv6).
#
# Secrets: CLOUDFLARE_API_TOKEN (scoped: Zone -> DNS -> Edit on this one zone) and CLOUDFLARE_ZONE_ID come from
# /opt/blockevidence/.env. The token reaches curl only through stdin (curl -K -): it never appears on a command line, in
# the output, or in the journal. Cloudflare's error messages are printed; they never contain the token.
#
# --wait-dns: afterwards, wait (up to 3 minutes) until public resolvers answer the new IP. That is what Let's Encrypt
# effectively sees when Caddy asks for or renews the certificate. A timeout is a warning, not a failure: Caddy retries
# on its own. It also reports whether the domain's delegation to Cloudflare is live yet (the nameserver change made at
# the registrar can take hours to activate).
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
wait_dns=0
[ "${1:-}" = --wait-dns ] && wait_dns=1
# Overridable only to exercise this script against stand-ins (TEST_CHECKLIST EC2-L.3 / EC2-L.18); never set on the VM.
IMDS=${IMDS_ENDPOINT:-http://169.254.169.254}
CF_API=${CLOUDFLARE_API_ENDPOINT:-https://api.cloudflare.com/client/v4}
RESOLVERS=${DNS_CHECK_RESOLVERS:-1.1.1.1 8.8.8.8}
DNS_WAIT=${DNS_WAIT_SECONDS:-180}

stage "configuration from $BE_ENV_FILE"
host=$(require_env BLOCKEVIDENCE_PUBLIC_HOST)
problem=$(backend_host_problem "$host")
[ -z "$problem" ] || die "BLOCKEVIDENCE_PUBLIC_HOST='$host' $problem. Nothing was sent to Cloudflare"
zone=$(require_env CLOUDFLARE_ZONE_ID)
[[ $zone =~ ^[0-9a-f]{32}$ ]] ||
  die "CLOUDFLARE_ZONE_ID is not 32 hex characters (Cloudflare dashboard -> blockevidence.me -> Overview -> API -> Zone ID)"
token=$(require_env CLOUDFLARE_API_TOKEN)
# Format check only, so a mangled paste fails here with a clear message; the value is never shown.
[[ $token =~ ^[A-Za-z0-9_-]{30,}$ ]] ||
  die "CLOUDFLARE_API_TOKEN in $BE_ENV_FILE does not look like a Cloudflare API token (value not shown; check for quotes or spaces)"
info "host $host, zone ${zone:0:6}..."

# cf METHOD PATH [JSON]: one Cloudflare API call; prints the response body. The bearer header travels in curl's config
# on stdin. Retries transport failures (no answer, or an answer that is not JSON) up to 5 times. An API error
# ({"success":false}) is returned at once: a bad token or zone id does not get better by retrying.
cf() {
  local method=$1 path=$2 body=${3:-} resp attempt
  local args=(-sS --max-time 20 -X "$method" -H 'Content-Type: application/json')
  [ -n "$body" ] && args+=(--data-binary "$body")
  for attempt in 1 2 3 4 5; do
    if resp=$(printf 'header = "Authorization: Bearer %s"\n' "$token" | curl "${args[@]}" -K - "$CF_API$path" 2>&1) &&
       jq -e 'has("success")' >/dev/null 2>&1 <<<"$resp"; then
      printf '%s' "$resp"; return 0
    fi
    info "Cloudflare API attempt $attempt failed (${resp:0:80}); retrying in 5 s" >&2
    sleep 5
  done
  die "could not reach the Cloudflare API ($CF_API) after 5 attempts"
}
cf_ok() { jq -e '.success == true' >/dev/null 2>&1 <<<"$1"; }
# Turns an API error into a message naming the likely cause; Cloudflare's own codes and messages are included.
cf_die() {
  local what=$1 resp=$2 errs
  errs=$(jq -r '[.errors[]? | "\(.code) \(.message)"] | join("; ")' <<<"$resp" 2>/dev/null)
  case "$errs" in
    *10000*|*9109*|*6003*|*"Invalid access token"*|*Authentication*)
      die "$what: Cloudflare refused the token ($errs). It is wrong, expired, or not allowed to edit DNS in this zone: it needs Zone -> DNS -> Edit for blockevidence.me" ;;
    *7003*|*7000*|*1001*|*"Invalid zone"*|*"Could not route"*)
      die "$what: Cloudflare does not know zone ${zone:0:6}... ($errs). Check CLOUDFLARE_ZONE_ID" ;;
    *) die "$what: Cloudflare answered an error: ${errs:-${resp:0:200}}" ;;
  esac
}

stage "public IPv4 from the instance metadata service (IMDSv2)"
ip=""
for _ in $(seq 1 12); do      # right after boot the metadata service can take a few seconds to answer
  if imds_token=$(curl -sf --max-time 3 -X PUT -H 'X-aws-ec2-metadata-token-ttl-seconds: 60' "$IMDS/latest/api/token") &&
     ip=$(curl -sf --max-time 3 -H "X-aws-ec2-metadata-token: $imds_token" "$IMDS/latest/meta-data/public-ipv4"); then
    break
  fi
  sleep 5
done
[[ $ip =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] ||
  die "no public IPv4 from the metadata service. Is 'Auto-assign public IP' enabled on the instance's subnet/launch settings?"
info "$ip"

stage "Cloudflare: current records for $host"
resp=$(cf GET "/zones/$zone/dns_records?type=A&name=$host")
cf_ok "$resp" || cf_die "reading the A record" "$resp"
count=$(jq '.result | length' <<<"$resp")
(( count <= 1 )) ||
  die "$count A records exist for $host; delete all but one in the Cloudflare dashboard (DNS -> Records). This script never deletes records"
aaaa=$(cf GET "/zones/$zone/dns_records?type=AAAA&name=$host")
if cf_ok "$aaaa" && [ "$(jq '.result | length' <<<"$aaaa")" -gt 0 ]; then
  warn "an AAAA (IPv6) record exists for $host, but this instance has no IPv6: Let's Encrypt and some browsers will try it first and fail. Delete it in the Cloudflare dashboard"
fi

body=$(jq -nc --arg n "$host" --arg ip "$ip" '{type: "A", name: $n, content: $ip, ttl: 60, proxied: false}')
if (( count == 1 )); then
  id=$(jq -r '.result[0].id' <<<"$resp")
  cur=$(jq -r '.result[0] | "\(.content) proxied=\(.proxied) ttl=\(.ttl)"' <<<"$resp")
  info "existing: $cur"
  if [ "$cur" = "$ip proxied=false ttl=60" ]; then
    stage "Cloudflare: A $host -> $ip already correct"
  else
    stage "Cloudflare: update A $host -> $ip (DNS only, TTL 60)"
    out=$(cf PUT "/zones/$zone/dns_records/$id" "$body")
    cf_ok "$out" || cf_die "updating the A record" "$out"
  fi
else
  stage "Cloudflare: create A $host -> $ip (DNS only, TTL 60)"
  out=$(cf POST "/zones/$zone/dns_records" "$body")
  cf_ok "$out" || cf_die "creating the A record" "$out"
fi
if [ -n "${out:-}" ]; then
  [ "$(jq -r '.result | "\(.content) \(.proxied)"' <<<"$out")" = "$ip false" ] ||
    die "Cloudflare accepted the change but answered a different record: $(jq -c '.result | {content, proxied, ttl}' <<<"$out")"
fi
unset token
info "Cloudflare record OK: $host A $ip (DNS only, TTL 60)"

if (( wait_dns )); then
  stage "public DNS: delegation and propagation"
  # Without dig every check below would read as "DNS not ready", which is misleading; vm-setup.sh installs dnsutils.
  command -v dig >/dev/null || { warn "dig is not installed (sudo apt-get install -y dnsutils); skipped the DNS checks"; exit 0; }
  apex=$(awk -F. '{print $(NF-1)"."$NF}' <<<"$host")   # only to READ the delegation (NS); never written
  ns=$(dig +short +time=3 +tries=2 NS "$apex" @1.1.1.1 2>/dev/null | tr '\n' ' ' || true)
  if [[ $ns == *ns.cloudflare.com* ]]; then
    info "$apex is delegated to Cloudflare: $ns"
  else
    warn "public DNS does not show Cloudflare's nameservers for $apex yet (it shows: ${ns:-nothing}). The nameserver change at the registrar is not active yet; until it is, $host does not resolve to this instance and Let's Encrypt cannot issue the certificate. The record itself is saved in Cloudflare"
  fi
  answers() {
    local r
    for r in $RESOLVERS; do
      [ "$(dig +short +time=3 +tries=1 A "$host" @"$r" 2>/dev/null | tail -n1)" = "$ip" ] || return 1
    done
  }
  if wait_until "$DNS_WAIT" 5 "$host resolves to $ip at $RESOLVERS" answers; then
    :
  else
    warn "public resolvers do not answer $ip for $host yet; the Cloudflare record is set and Caddy retries the certificate on its own"
  fi
fi
