#!/bin/bash
# Runs inside beperf-cli: creates the channel, joins both peers, deploys the evidence chaincode.
set -euo pipefail
O=/work/organizations; CH=crimechannel
OT=$O/ordererOrganizations/example.com/orderers/orderer.example.com/tls
export CORE_PEER_TLS_ENABLED=true
org() { export CORE_PEER_LOCALMSPID=Org$1MSP CORE_PEER_ADDRESS=peer0.org$1.example.com:$2 \
  CORE_PEER_TLS_ROOTCERT_FILE=$O/peerOrganizations/org$1.example.com/peers/peer0.org$1.example.com/tls/ca.crt \
  CORE_PEER_MSPCONFIGPATH=$O/peerOrganizations/org$1.example.com/users/Admin@org$1.example.com/msp; }
retry() { local i; for i in $(seq 1 20); do "$@" >/tmp/out 2>&1 && return 0; sleep 1; done; cat /tmp/out >&2; return 1; }
ORD="-o orderer.example.com:7050 --tls --cafile $OT/ca.crt"
P1="--peerAddresses peer0.org1.example.com:7051 --tlsRootCertFiles $O/peerOrganizations/org1.example.com/peers/peer0.org1.example.com/tls/ca.crt"
P2="--peerAddresses peer0.org2.example.com:9051 --tlsRootCertFiles $O/peerOrganizations/org2.example.com/peers/peer0.org2.example.com/tls/ca.crt"

retry osnadmin channel join --channelID $CH --config-block /work/channel.block -o orderer.example.com:7053 \
  --ca-file $OT/ca.crt --client-cert $OT/server.crt --client-key $OT/server.key
org 1 7051; retry peer channel join -b /work/channel.block
org 2 9051; retry peer channel join -b /work/channel.block
echo "both peers joined $CH"

cp -r /work/cc /tmp/cc
peer lifecycle chaincode package /tmp/evidence.tar.gz --path /tmp/cc --lang golang --label evidence_perf
PKG=$(peer lifecycle chaincode calculatepackageid /tmp/evidence.tar.gz)
# Both peers build the same image, so doing it at the same time halves the wait.
(org 1 7051; peer lifecycle chaincode install /tmp/evidence.tar.gz >/tmp/i1 2>&1) & a=$!
(org 2 9051; peer lifecycle chaincode install /tmp/evidence.tar.gz >/tmp/i2 2>&1) & b=$!
wait $a || { tail -5 /tmp/i1; exit 1; }; wait $b || { tail -5 /tmp/i2; exit 1; }
DEF="--channelID $CH --name evidence --version 1.3 --sequence 1"
org 1 7051; retry peer lifecycle chaincode approveformyorg $ORD $DEF --package-id "$PKG"
org 2 9051; retry peer lifecycle chaincode approveformyorg $ORD $DEF --package-id "$PKG"
retry peer lifecycle chaincode commit $ORD $DEF $P1 $P2
peer lifecycle chaincode querycommitted --channelID $CH --name evidence
