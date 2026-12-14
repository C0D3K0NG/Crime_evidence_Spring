# Bug: fabric-up.sh preflight reports Fabric containers on an empty Docker host

**Found 2026-12-14 by the owner on EC2**, during the first `sudo deploy/fabric-up.sh` on a fresh instance (Ubuntu 22.04,
Docker 29.10.2, Compose 5.8.1), with vm-setup.sh completed. Stage `0/8 preflight` refused: "found: container ca_orderer,
ca_org1, ca_org2, orderer.example.com, peer0.org1.example.com, peer0.org2.example.com". But
`sudo docker ps -a --format 'table {{.Names}}\t{{.Status}}'` printed only the header (no containers). Log on the VM:
`/opt/blockevidence/logs/fabric-up-20261214T130100Z.log`.

## Cause
`deploy/lib.sh` had
```bash
container_state() { docker inspect -f '{{.State.Status}}' "$1" 2>/dev/null || echo missing; }
```
For an object that does not exist, `docker inspect -f ...` **still prints an empty line on stdout**, then writes the
error to stderr and exits 1. So the function's output was `"\nmissing"`, not `"missing"`, and
`[ "$(container_state X)" = missing ]` was false for every absent container. It reproduces on Docker 28.3.2 too, so it
is not new in Docker 29. The local rehearsal (TEST_CHECKLIST EC2-L.4) never exercised it, because the check was only
run on a host where all six containers existed. That is the "found" path, where the bug is invisible.

Measured:
```
$ out=$(docker inspect -f '{{.State.Status}}' no-such-container-xyz 2>/dev/null); echo "rc=$? bytes=${#out}"
rc=1 bytes=0                              # $(...) strips the lone newline...
$ docker inspect -f '{{.State.Status}}' no-such-container-xyz 2>/dev/null | od -c
0000000  \n                               # ...but it is there, so "<that>\nmissing" survives
$ s=$(docker inspect -f '{{.State.Status}}' no-such-container-xyz 2>/dev/null || echo missing); printf '%q\n' "$s"
$'\nmissing'
```

## Every place with the same flaw (all fixed)
| Where | Effect of the bug |
|---|---|
| `fabric-up.sh` preflight `[ "$(container_state c)" = missing ] \|\| leftovers+=` | **false positive**: the reported refusal |
| `fabric-restart.sh` `[ ... = missing ] && missing+=` | **false negative**: a deleted container went unnoticed; the boot then failed later at `docker start` with a less clear message |
| `reset-all.sh` `[ ... != missing ] && docker rm -f` | `rm -f` on absent containers (harmless only because `rm -f` tolerates them) |
| `lib.sh` `wait_backend_healthy`: `$(docker inspect -f RestartCount ... \|\| echo 0)` | `"\n0"` for a missing backend; harmless in `(( ))`, fixed anyway |
| `container_running`, `backend_healthy` | correct by luck (compare with `running`/`healthy`); now built on the fixed function |
| volume/network checks (`docker volume/network inspect >/dev/null`) | correct (exit code only); replaced by exact-name helpers for one consistent rule |
| `stop-all.sh` `docker ps -q --filter name=dev-peer` | intentional substring match (chaincode container names vary); unchanged |

## Fix
`deploy/lib.sh` has exact-name helpers. They list names and compare whole strings, never parsing `docker inspect`
stdout, and never using `--filter name=` (an unanchored regex: `peer0.org1.example.com` also matches
`dev-peer0.org1.example.com-evidence_1.3-...`, and the dots match any character):
- `container_state NAME`: `docker ps -a --format '{{.Names}}\t{{.State}}'` | awk `$1 == n`, else `missing`
- `container_exists`, `container_running`
- `volume_exists`: `docker volume ls -q` | `grep -Fx`
- `network_exists`: `docker network ls --format '{{.Name}}'` | `grep -Fx`
- `require_docker`: dies if the daemon does not answer, so "Docker down" can never read as "clean host"
- `fabric_leftovers`: the preflight's list, now one function, so it can be tested

`fabric-up.sh`, `fabric-restart.sh`, `reset-all.sh` and `backup-identities.sh` use them.

## Test (new): `deploy/tests/container-detection-test.sh`
- `--fake` (no Docker needed): a `docker` shell function serves fixed lists.
  - F1 empty host → nothing found.
  - F2 full network with mixed states → all 11 items, exact states.
  - F3 look-alike names only (`dev-peer0.org1...`, `peer0.org1.example.com.old`, `xca_org1`, `ca_org10`,
    `ordererXexample.com`, `..._backup` volume, `fabric_test2` network) → nothing.
  - F4 look-alikes plus one real container and one real volume → exactly those two.
  - F5 crypto and wallet files.
  - F6 Docker down → fails loudly.
  - F7 the old form shown to yield `$'\nmissing'`.
- `--real`: read-only, against the live daemon. Every answer is cross-checked against the exit code of
  `docker container/volume/network inspect`. On a daemon without Fabric, `fabric_leftovers` must be empty.
- `--real-create`: only on a daemon with no containers. It creates (never starts) `ca_org1` plus look-alikes, checks
  that exactly `ca_org1` is found, and removes them.

## Verified (2026-12-14), actual output
```
# empty Docker 29.10.2 (throwaway docker:29-dind), OLD lib.sh from origin/main 7b8a57a:
daemon: server 29.10.2  containers: 0  volumes: 0
  false positive: container ca_orderer   (container_state=$'\nmissing')
  ... (same for ca_org1, ca_org2, orderer.example.com, peer0.org1.example.com, peer0.org2.example.com)
# same daemon, NEW code:
R3 this daemon has no Fabric objects -> fabric_leftovers must be empty (the reported bug)
  ok    fabric_leftovers
R4 create (not start) a container named exactly ca_org1, plus look-alikes -> only ca_org1 is found
  ok    fabric_leftovers
  ok    container_state peer0.org1.example.com (dev-peer look-alike exists)
  ok    after cleanup: fabric_leftovers
29 passed, 0 failed (--real-create)
25 passed, 0 failed (--fake)
# local daemon WITH the live Fabric network (WSL, root):
26 passed, 0 failed (--real)
# real fabric-up.sh preflight on that host still refuses, listing all 12 items (no false negative), nothing changed:
    found: Docker network fabric_test
    found: container ca_orderer (running)   ... peer0.org2.example.com (running)
    found: volume compose_orderer.example.com ... blockevidence_postgres-data
    found: crypto material in .../test-network/organizations
FAILED at stage "0/8 preflight": a network (or part of one) already exists ...      containers unchanged: yes
# fabric-restart.sh on the same live network (the boot path): exit 0, both channel checks, ledger height 10, evidence 1.3 seq 1
# shellcheck -x -S style on deploy/*.sh + the test: exit 0
```

**Lesson:** a preflight that refuses must also be tested on the host where it must NOT refuse. TEST_CHECKLIST EC2-L.21
now runs the empty-host case.
