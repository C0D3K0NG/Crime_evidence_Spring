#!/bin/bash
# deploy/smoke-ledger-write.sh - the FABRIC CHECKPOINT's ledger write (deploy/README.md step 3), the same sequence as
# TEST_CHECKLIST DR.8, run on the VM against 127.0.0.1:8080 (no Caddy, no browser needed):
#   case (prosecutor) -> register evidence (collector) -> verify -> ledger history -> the transaction's signer, read
#   straight from the peer with qscc, must be the collector's own enrolled certificate with role COLLECTOR (A2).
#
#   sudo deploy/smoke-ledger-write.sh
#
# THE WRITE IS PERMANENT: a ledger record cannot be deleted (C-02, and Fabric itself). It is marked with case number
# EC2-CHECK-<UTC timestamp> so it is recognisable as a test record in every list and report.
# shellcheck source=lib.sh
. "$(dirname "$0")/lib.sh"
require_root
ts=$(date -u +%Y%m%dT%H%M%SZ)
case_no="EC2-CHECK-$ts"
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT

stage "sign in (collector, prosecutor)"
ct=$(api_login collector@blockevidence.local); pt=$(api_login prosecutor@blockevidence.local)
[ -n "$ct" ] && [ -n "$pt" ] || die "login failed - is the backend up (sudo deploy/health-check.sh)?"
collector_id=$(api "$ct" GET /api/auth/me | jq -r .id)
info "collector user id $collector_id"

stage "create case $case_no (prosecutor)"
jq -n --arg c "$case_no" --arg l "$collector_id" \
  '{caseNumber: $c, title: "EC2 deployment checkpoint (test record)", leadOfficerId: $l}' > "$work/case.json"
code=$(api "$pt" POST /api/cases -H 'Content-Type: application/json' --data-binary @"$work/case.json" -o "$work/case.out" -w '%{http_code}')
[ "$code" = 201 ] || die "case creation answered HTTP $code: $(head -c 300 "$work/case.out")"
info "HTTP 201"

stage "register evidence (collector) - the real ledger write"
printf 'EC2 deployment checkpoint %s\n' "$ts" > "$work/evidence.txt"
jq -n --arg c "$case_no" '{caseId: $c, type: "DIGITAL", description: "EC2 deployment checkpoint (test record)"}' > "$work/meta.json"
code=$(api "$ct" POST /api/evidence -F "metadata=@$work/meta.json;type=application/json" \
  -F "file=@$work/evidence.txt;type=text/plain" -o "$work/reg.json" -w '%{http_code}')
[ "$code" = 201 ] || die "registration answered HTTP $code: $(head -c 300 "$work/reg.json")"
eid=$(jq -r .evidenceId "$work/reg.json")
info "HTTP 201, $eid, version $(jq -r .version "$work/reg.json")"

stage "verify (re-hash the file and metadata, compare with the ledger)"
status=$(api "$ct" GET "/api/evidence/$eid/verify" | jq -r .status)
[ "$status" = VERIFIED ] || die "verify answered '$status', expected VERIFIED"
info "VERIFIED"

stage "ledger history"
tx=$(api "$ct" GET "/api/evidence/$eid/history" | jq -r '.[0].txId')
[[ $tx =~ ^[0-9a-f]{64}$ ]] || die "no transaction id in the history: '$tx'"
info "v1 tx $tx"

stage "who signed it, read from the peer itself (qscc), not from the backend"
fabric_cli
peer chaincode query -C "$CHANNEL" -n qscc -c "{\"Args\":[\"GetTransactionByID\",\"$CHANNEL\",\"$tx\"]}" > "$work/tx.bin" 2>/dev/null ||
  die "qscc could not find $tx on $CHANNEL"
# The first PEM certificate inside the processed transaction is the creator's (the signer's).
python3 -I -c '
import re, sys
m = re.search(rb"-----BEGIN CERTIFICATE-----.+?-----END CERTIFICATE-----", open(sys.argv[1], "rb").read(), re.S)
sys.stdout.write(m.group(0).decode() + "\n" if m else "")' "$work/tx.bin" > "$work/signer.pem"
[ -s "$work/signer.pem" ] || die "no signer certificate found in the transaction"
cn=$(openssl x509 -in "$work/signer.pem" -noout -subject | sed -n 's/.*CN *= *\([^,/]*\).*/\1/p')
role=$(openssl x509 -in "$work/signer.pem" -noout -text | grep -o '"role":"[A-Z_]*"' | head -n1 | cut -d'"' -f4)
info "signer CN=$cn role=$role"
[ "$cn" = "$collector_id" ] && [ "$role" = COLLECTOR ] ||
  die "the transaction was not signed by the collector's own identity (A2): CN=$cn role=$role"

stage "CHECKPOINT WRITE PASSED"
info "case $case_no, evidence $eid, tx $tx: written to Fabric, verified, signed by the collector's own certificate"
info "ledger height now $(peer channel getinfo -c "$CHANNEL" 2>/dev/null | sed -n 's/.*"height":\([0-9]*\).*/\1/p')"
