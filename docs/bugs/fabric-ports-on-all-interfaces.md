# Bug: Fabric's ports published on 0.0.0.0 and [::] on EC2, despite daemon.json "ip": "127.0.0.1"

**Found 2026-12-14 by the owner on EC2**, after the FABRIC CHECKPOINT. `docker ps` showed every Fabric port on all
interfaces: peer0.org1 0.0.0.0:7051/9444, peer0.org2 9051/9445, orderer 7050/7053/9443, ca_org1 7054/17054,
ca_org2 8054/18054, ca_orderer 9054/19054, each also on [::]. The backend, Postgres and IPFS were on 127.0.0.1. The
security group (22/80/443 only) kept them off the internet, but the second barrier that `vm-setup.sh` promised was missing.

## Cause (measured on Docker 29.10.2 + Compose v5.8.1, the VM's versions, in docker:29-dind)
The candidate causes the owner listed, checked one by one:
- **"ip" not applied / Docker not restarted?** No. It was applied, but it only covers Docker's built-in `bridge`
  network. Probe A, with vm-setup's daemon.json: a container on the default bridge with `-p 7001:7001` gives
  `127.0.0.1:7001`; a container on a user-defined network, and a Compose service on `fabric_test`, give
  `0.0.0.0:7051 [::]:7051` and `0.0.0.0:9051 [::]:9051`.
- **The compose files' port mappings?** They are the trigger. test-network publishes `"7051:7051"` etc. without a
  host address, so the network's own default applies, and user-defined networks have no loopback default.
- **IPv6 ignoring it?** IPv6 gets its own listener on the same network-level default. Fixing the default removes both.

`vm-setup.sh`'s comment ("every published port without an address binds to 127.0.0.1") was wrong for every network
except the default bridge. The backend's and Postgres's own ports were safe only because the prod overlay writes
`127.0.0.1:` explicitly.

## Fix
1. **daemon.json** (lib.sh `DOCKER_DAEMON_JSON`, written by vm-setup.sh) gains
   `"default-network-opts": {"bridge": {"com.docker.network.bridge.host_binding_ipv4": "127.0.0.1"}}`. Every network
   created after the daemon loads it binds unaddressed ports to 127.0.0.1 only, with no [::] listener (probe B). It
   also merges with a compose file's own `driver_opts` (probe C). Compose accepts such a network in every order that
   fabric-up.sh and the rebuild use: CA file first, then the peers, and a second `up` (probe 3). Caddy's explicit
   `0.0.0.0:80/443` stays public.
2. **vm-setup.sh** no longer restarts Docker under running containers. It warns and points to fabric-rebind.sh. When
   it does restart Docker, it verifies that the running daemon applies the option (probe network).
3. **fabric-up.sh** refuses to create a network on a daemon without the loopback default (preflight), and checks
   `fabric_test`'s option after stage 1.
4. **health-check.sh** gains a last stage, "exposure". It fails if `ss -Htlnp` shows a listener off loopback on any
   port but 22/80/443, or if `docker port` shows a published port off loopback (Caddy's 80/443 excepted). Covered by
   `deploy/tests/exposure-test.sh --fake`, which uses the VM's reported bindings plus edge cases.
5. **fabric-rebind.sh** (new) repairs a running network in place. An existing network keeps its options, so
   `fabric_test` and the containers on it must be recreated. The script:
   - preflights: a complete network, and no foreign container attached;
   - runs `fabric-restart.sh`;
   - records evidence: ledger height and block hashes, committed definition, crypto, CA DB and wallet hashes, and
     ledger volume creation times;
   - takes a backup (mandatory);
   - stops cleanly, updates daemon.json, restarts Docker if needed, and verifies the daemon;
   - removes only the containers and the network;
   - runs `network.sh up` (existing crypto = `compose up -d` on the same `compose_*` volumes), then the CAs with the
     external-network override as fabric-up.sh stage 2 does, then fabric-restart.sh's checks, then the application
     again;
   - compares the evidence, which must be identical;
   - requires that no Fabric port is published off loopback.

**The backend's path is unaffected:** it reaches `peer0.org1.example.com:7051` over the `fabric_test` Docker network,
never through a host port (docker-compose.prod.yml `FABRIC_PEER_ENDPOINT`). Host tools use `127.0.0.1`/`localhost`.

## What went wrong on the way (kept for the record)
- **The first local rebuild failed at step 7.** Its test hook pre-created `fabric_test` by hand, with the option and
  Compose's labels. Compose rejected it: `Network "fabric_test" needs to be recreated - option
  "com.docker.network.bridge.host_binding_ipv4" has changed`, because a hand-made network lacks Compose's own
  config-hash.
  - `network.sh` ignores Compose's exit status, so the orderer and peers were simply missing. fabric-restart.sh
    caught that.
  - The script now checks for the orderer and peers itself, right after network.sh.
  - The test hook no longer pre-creates the network.
  - The production path never pre-creates; the daemon default does it, and probe 3 shows Compose accepts that.
- **The local network was recovered** with the ROLLBACK.md path "fails at/after step 6": remove the CA containers and
  the network, `network.sh up -s leveldb`, the CAs with the external override. The ledger after recovery was
  `{"height":10,"currentBlockHash":"1jfxErwRqQmDw0A0yFFgu0O+q6vxjob13enhKjzxrDg=",...}`, identical to before.
- **Docker Desktop (the local machine) ignores `host_binding_ipv4`** even when it is set on the network (probe D:
  `0.0.0.0:19051 [::]:19051`). Locally the rebuild therefore proves that the data is preserved; the binding itself is
  proven on Docker 29.10.2.
- **`localhost`:** busybox wget in the Alpine-based dind host resolved `localhost` to `::1` first and did not fall
  back. On Ubuntu (WSL, and the EC2 image's `/etc/hosts` template), `localhost` is `127.0.0.1` only: Go
  (`peer`, `fabric-ca-client`) resolves `[127.0.0.1]` and connects. curl tries `::1`, is refused, and connects to
  127.0.0.1. Rebind step 7 re-runs the `peer` CLI checks on the VM after the change, so a failure there would stop it.

## Verified (2026-12-14), actual output
```
# Probes, docker:29-dind = Docker 29.10.2, Docker Compose v5.8.1
A daemon.json as vm-setup wrote it:   on-default 7001/tcp -> 127.0.0.1:7001
                                      on-userdef 7051/tcp -> 0.0.0.0:7051 7051/tcp -> [::]:7051
                                      compose-p-1 (fabric_test) 9051/tcp -> 0.0.0.0:9051 9051/tcp -> [::]:9051
B + default-network-opts:             fabric_test options {"com.docker.network.bridge.host_binding_ipv4":"127.0.0.1"}
                                      on-userdef 127.0.0.1:7051, compose-p-1 127.0.0.1:9051; sockets 127.0.0.1 only, no :::
C compose network with driver_opts:   options merged, binding 127.0.0.1:9051
3 CA file creates, peer file joins, second up: exit 0 / 0 / 0, bindings 127.0.0.1:7054 127.0.0.1:7051 (plain and driver_opts)
4 backend path: container on fabric_test -> peer0.org1.example.com:7051: peer-ok
  host -> 127.0.0.1:7051: peer-ok;  outside -> 172.17.0.2:7051 (own interface): Connection refused
# deploy/tests/exposure-test.sh --fake: 6 passed, 0 failed;  container-detection-test.sh --fake: 25 passed, 0 failed
# exposure-test.sh --real on the local machine before the fix: *:7050 *:7051 ... *:19054, ca_org1 7054/tcp -> 0.0.0.0:7054 ...
# fabric-rebind.sh on the local network (BE_REBIND_SKIP_DAEMON=1, Docker Desktop):
N1 foreign container be-intruder on fabric_test -> exit=1 "unexpected container be-intruder ...; not touching anything",
   fingerprints unchanged
P1 exit=0 in 1m41s: 1/8 .. 8/8, then
    same  ledger:      {"height":10,"currentBlockHash":"1jfxErwRqQmDw0A0yFFgu0O+q6vxjob13enhKjzxrDg=","previousBlockHash":"EZXo..."}
    same  chaincode:   {"version":"1.3","sequence":1}
    same  crypto / CA dbs / wallet (6 entries) / 3 ledger volumes (created 2026-12-14T08:45:29Z)
    backend healthy; ledger, wallet and eventSync UP
   outside fingerprint: container ids and network id changed (recreated); crypto+CA dbs, wallet, ledger identical
   then smoke-ledger-write.sh: CHECKPOINT WRITE PASSED, ledger height now 11
shellcheck -x -S style deploy/*.sh deploy/tests/*.sh: exit 0
```
**Not yet run:** fabric-rebind.sh on the VM itself (TEST_CHECKLIST R6b). Its pass conditions: the `same` lines,
`done: Fabric publishes on 127.0.0.1 only`, then `health-check.sh`'s exposure stage and `ss -tlnp` with only 22 public.
