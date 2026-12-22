#!/bin/bash
# Builds a fresh two-org Fabric network plus Postgres and IPFS for measuring. See README.md.
#   PERF_DIR=<empty dir outside the repo> bash scripts/perf/up.sh
set -euo pipefail
export MSYS_NO_PATHCONV=1   # Git Bash would rewrite /work/... arguments
HERE="$(cd "$(dirname "$0")" && (pwd -W 2>/dev/null || pwd))"
: "${PERF_DIR:?set PERF_DIR to a directory OUTSIDE the repo}"
[ ! -e "$PERF_DIR/organizations" ] || { echo "$PERF_DIR already holds a network; run down.sh and use an empty directory" >&2; exit 1; }
mkdir -p "$PERF_DIR/cc" "$PERF_DIR/wallet"
cp "$HERE"/network/{crypto-config,configtx}.yaml "$HERE"/network/channel.sh "$PERF_DIR/"
rnd() { openssl rand -base64 32 | tr -d '\n'; }
# C-07: every secret is random, for this run only, and stays in PERF_DIR.
if [ ! -f "$PERF_DIR/secrets.env" ]; then
  printf 'DB_PASSWORD=%s\nCA_ADMIN_PW=%s\nBLOCKEVIDENCE_JWT_SECRET=%s\nBLOCKEVIDENCE_ENCRYPTION_MASTER_KEY=%s\nBLOCKEVIDENCE_DEV_SEED_PASSWORD=%s\n' \
    "$(openssl rand -hex 16)" "$(openssl rand -hex 16)" "$(rnd)" "$(rnd)" "$(openssl rand -hex 16)" > "$PERF_DIR/secrets.env"
fi
set -a; . "$PERF_DIR/secrets.env"; set +a
export PERF_DIR
dc() { docker compose -f "$HERE/network/compose.yaml" "$@"; }

echo "### identities and channel block"
docker run --rm -v "$PERF_DIR:/work" -w /work hyperledger/fabric-tools:2.5.12 sh -c \
  'cryptogen generate --config=crypto-config.yaml --output=organizations >/dev/null &&
   FABRIC_CFG_PATH=/work configtxgen -profile PerfChannel -outputBlock channel.block -channelID crimechannel 2>&1 | tail -1'

echo "### chaincode source (vendored; the peers compile it)"
cp "$HERE"/../../chaincode/evidence/{*.go,go.mod,go.sum} "$PERF_DIR/cc/"
rm -f "$PERF_DIR"/cc/*_test.go
# The 2.5.12 build image ships Go 1.23. Lowering the directive in this copy avoids downloading a newer toolchain
# inside both peers' builds; the chaincode source itself is unchanged.
(cd "$PERF_DIR/cc" && go mod vendor && go mod edit -go=1.23.0 -toolchain=none)

echo "### start"
dc up -d --quiet-pull 2>&1 | tail -3
docker exec beperf-cli bash /work/channel.sh
