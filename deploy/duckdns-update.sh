#!/bin/bash
# deploy/duckdns-update.sh - points <name>.duckdns.org at this instance's CURRENT public IPv4.
#
#   sudo deploy/duckdns-update.sh [--wait-dns]
#
# Every stop/start of the instance gives it a new public IP (no Elastic IP: it costs credits while the instance is
# stopped). boot.sh runs this first on every boot. The IP comes from the instance metadata service with IMDSv2 (a
# session token first, then the request), so it also works with "IMDSv2 required", the launch setting the runbook uses.
# The DuckDNS token is read from /opt/blockevidence/.env and reaches curl only through stdin: it never appears on a
# command line, in the output, or in the journal.
#
# --wait-dns: afterwards, wait (up to 3 minutes) until DuckDNS's own nameservers answer the new IP, which is what
# Let's Encrypt asks when Caddy renews the certificate. A timeout is a warning, not a failure: Caddy retries by itself.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
wait_dns=0
[ "${1:-}" = --wait-dns ] && wait_dns=1
# Overridable only to exercise this script against stand-ins (deploy/README.md testing notes); never set on the VM.
IMDS=${IMDS_ENDPOINT:-http://169.254.169.254}
DUCKDNS_URL=${DUCKDNS_ENDPOINT:-https://www.duckdns.org/update}

stage "configuration from $BE_ENV_FILE"
host=$(require_env BLOCKEVIDENCE_PUBLIC_HOST)
sub=${host%.duckdns.org}
[ "$sub" != "$host" ] && [[ $sub =~ ^[a-z0-9][a-z0-9-]*$ ]] ||
  die "BLOCKEVIDENCE_PUBLIC_HOST must be <name>.duckdns.org (it is '$host')"
token=$(require_env DUCKDNS_TOKEN)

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

stage "DuckDNS: $host -> $ip"
ok=0
for attempt in 1 2 3 4 5; do
  # curl -K - reads its config, including the URL with the token, from stdin.
  if resp=$(printf 'url = "%s?domains=%s&token=%s&ip=%s"\n' "$DUCKDNS_URL" "$sub" "$token" "$ip" |
            curl -sS --max-time 20 -K - 2>&1) && [ "$resp" = OK ]; then
    ok=1; break
  fi
  # DuckDNS answers a bare "KO" for a wrong token or a subdomain this account does not own: retrying won't help.
  [ "$resp" = KO ] && die "DuckDNS answered KO: the token in $BE_ENV_FILE does not own '$sub' (check both on duckdns.org)"
  info "attempt $attempt failed (${resp:0:80}); retrying in 10 s"
  sleep 10
done
unset token
(( ok )) || die "could not reach DuckDNS after 5 attempts"
info "DuckDNS answered OK"

if (( wait_dns )); then
  stage "waiting for DuckDNS's nameservers to answer $ip"
  ns=$(dig +short NS duckdns.org | head -n1)
  answer() { [ "$(dig +short +time=3 +tries=1 A "$host" ${ns:+@"$ns"} | tail -n1)" = "$ip" ]; }
  if wait_until 180 5 "$host resolves to $ip at ${ns:-the system resolver}" answer; then
    :
  else
    warn "DNS does not answer $ip yet; the update itself succeeded and Caddy retries certificate checks on its own"
  fi
fi
