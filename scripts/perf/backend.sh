#!/bin/bash
# Starts the backend against the network from up.sh and enrols its users, then waits until a real write is possible.
#   PERF_DIR=... JAR=<built backend jar> bash scripts/perf/backend.sh
set -euo pipefail
export MSYS_NO_PATHCONV=1
: "${PERF_DIR:?}" "${JAR:?path to target/backend-*.jar}"
set -a; . "$PERF_DIR/secrets.env"
O1=$PERF_DIR/organizations/peerOrganizations/org1.example.com
SERVER_PORT=18080
DB_URL=jdbc:postgresql://localhost:5543/blockevidence
IPFS_API_URL=http://localhost:5501
SPRING_PROFILES_ACTIVE=dev
FABRIC_TLS_CERT_PATH=$O1/peers/peer0.org1.example.com/tls/ca.crt
FABRIC_CERT_PATH=$O1/users/User1@org1.example.com/msp/signcerts
FABRIC_KEY_PATH=$O1/users/User1@org1.example.com/msp/keystore
FABRIC_WALLET_DIR=$PERF_DIR/wallet
# Measurement settings. The limiter (120 requests/min per user) would cap the result, and the scheduled sweep would
# compete with it. Everything else is the default.
BLOCKEVIDENCE_RATE_LIMIT_ENABLED=false
BLOCKEVIDENCE_INTEGRITY_SWEEP_ENABLED=false
JWT_ACCESS_TTL=2h
set +a
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -Xmx1g -jar "$JAR" > "$PERF_DIR/backend.log" 2>&1 &
echo $! > "$PERF_DIR/backend.pid"
up=0
for i in $(seq 1 90); do
  # Our process must be alive too: another program on the same port could answer instead.
  kill -0 "$(cat "$PERF_DIR/backend.pid")" 2>/dev/null || { echo "backend stopped, see backend.log" >&2; exit 1; }
  curl -sf http://localhost:18080/actuator/health | grep -q '"status":"UP"' && { up=1; break; }; sleep 1
done
[ $up = 1 ] || { echo "backend not healthy after 90 s" >&2; exit 1; }
curl -s http://localhost:18080/actuator/health; echo

# A2: one certificate per user, carrying the role the chaincode checks. Same attributes as scripts/fabric/enroll_users.sh.
docker exec beperf-postgres psql -U blockevidence -d blockevidence -tAF, -c "select id, role from users where enabled" > "$PERF_DIR/users.csv"
docker exec -i beperf-ca sh -c '
  export FABRIC_CA_CLIENT_HOME=/tmp/adm; fabric-ca-client enroll -u "http://admin:$CA_ADMIN_PW@localhost:7054" >/dev/null 2>&1 || exit 1
  while IFS=, read -r id role; do
    s=$(head -c 16 /dev/urandom | od -An -tx1 | tr -d " \n")
    FABRIC_CA_CLIENT_HOME=/tmp/adm fabric-ca-client register --id.name $id --id.secret $s --id.type client \
      --id.affiliation org1.department1 --id.attrs "role=$role:ecert" </dev/null >/dev/null 2>&1 || exit 2
    FABRIC_CA_CLIENT_HOME=/tmp/w/$id fabric-ca-client enroll -u "http://$id:$s@localhost:7054" \
      --enrollment.attrs "role,hf.EnrollmentID" </dev/null >/dev/null 2>&1 || exit 3
    mkdir -p /tmp/wallet/$id; cp /tmp/w/$id/msp/signcerts/*.pem /tmp/wallet/$id/cert.pem; cp /tmp/w/$id/msp/keystore/*_sk /tmp/wallet/$id/key.pem
  done' < "$PERF_DIR/users.csv"
docker cp beperf-ca:/tmp/wallet/. "$PERF_DIR/wallet" >/dev/null
echo "users: $(wc -l < "$PERF_DIR/users.csv"), wallet entries: $(ls "$PERF_DIR/wallet" | wc -l)"
