# Feature: EC2 deployment kit (deploy/) - Phase A

**Scope (owner, 2026-12-14):** everything needed to run the real-Fabric stack on one AWS EC2 instance (ap-south-1,
t3.large, Ubuntu 22.04, DuckDNS, Caddy, stopped when idle), built without access to AWS. The owner runs it and reports
back. Reuses the readiness work (guard, RemoteIpValve, prod overlay, DR.8) unchanged. Phases: A (scripts + runbook,
this file), B (Vercel + live smoke test), C (docs, EC2 checklist, cost note). Decisions D-090..D-095; rollback in
ROLLBACK.md (tag `pre-ec2-deploy`); flow in FLOW.md section 0b; evidence in TEST_CHECKLIST EC2-L.

## What was built

| File | Purpose |
|---|---|
| `deploy/README.md` | the runbook, steps 1-8 + script reference |
| `deploy/lib.sh` | layout, pinned versions (Fabric 2.5.15, CA 1.5.17, fabric-samples `4f70b668`, Go 1.25.0, all SHA-256 pinned), helpers |
| `deploy/vm-setup.sh` | Docker + Compose, daemon.json (127.0.0.1 default bind, log rotation), 4 GiB swap, Go, Fabric, `/opt/blockevidence`, generated `.env` |
| `deploy/fabric-up.sh` | first-time network, channel, chaincode, registrar, backend material, stack, enrollment, health; refuses if anything exists |
| `deploy/fabric-restart.sh` | `docker start` in order + channel/orderer/chaincode checks; never creates |
| `deploy/duckdns-update.sh` | IMDSv2 -> DuckDNS (token via curl stdin) -> optional DNS wait |
| `deploy/boot.sh`, `deploy/stop-all.sh`, `deploy/blockevidence.service` | boot sequence and ordered shutdown under systemd |
| `deploy/health-check.sh` | ADMIN health (ledger/wallet/eventSync), optional public URL + certificate |
| `deploy/smoke-ledger-write.sh` | the checkpoint write: case, evidence, verify, signer via qscc |
| `deploy/backup-identities.sh` | hot (identities, crypto, `.env`, pg_dump) or `--full` (+ ledger, IPFS, Caddy volumes) |
| `deploy/update.sh` | pull, rebuild, recreate backend + Caddy only |
| `deploy/chaincode-upgrade.sh` | tests, backup, typed confirmation, lifecycle upgrade to the next sequence |
| `deploy/reset-all.sh` | typed confirmation, full backup, teardown (keeps the `.env` and Caddy certificates), fresh `fabric-up.sh` |
| `deploy/Caddyfile` | TLS for `BLOCKEVIDENCE_PUBLIC_HOST`, h1/h2 only, HSTS, reverse_proxy backend:8080 |

Changed outside `deploy/`:
- `docker-compose.prod.yml`: a `caddy` service and two volumes (D-091).
- `.env.example`: the two VM variables, commented out.
- `.dockerignore`: `deploy/`.
- `.gitattributes`: LF for `*.sh` and `deploy/**`.

**No application code changed.** `docker-compose.yml`, `Dockerfile`, `scripts/fabric/*`, `chaincode/scripts/*` and the
WSL flow are untouched (EC2-L.15).

## How it was scoped and what was found on the way

- **Facts checked before writing:**
  - Fabric's ledger volumes are named `compose_*`, because test-network's compose files live in `compose/`.
  - `network.sh down` deletes the crypto and CA databases, and pulls `busybox`.
  - test-network's containers have no restart policy, so something has to start them after a reboot.
  - EventSyncListener reconnects with capped backoff, so the backend may safely start before Fabric.
  - The WSL fabric-samples tree has one local edit: IPv6 disabled on `fabric_test`, a Docker Desktop workaround that
    Linux doesn't need.
  - The release tarballs' `peer` and `fabric-ca-client` are byte-identical to the WSL binaries.
  - `caddy:2` locally is exactly `caddy:2.11.9`.
- **AWS Free plan:** AWS's EC2 and Billing docs list t3.large as NOT free-tier eligible for accounts created after
  2025-07-15; m7i-flex.large is eligible. The docs do not say whether the Free plan refuses to launch a non-eligible
  type. The runbook keeps the owner's t3.large and names m7i-flex.large as the drop-in fallback. Also: the Free plan
  lasts 6 months, and the account closes when it ends; that matches the owner's 9 June 2027 date.
- **Defense in depth beyond the brief** (D-092): with Docker's default bind address set to 127.0.0.1, Fabric's ports
  (CA admin `adminpw`) are not on a public interface even if the security group were ever misconfigured.
- **Local rehearsal limits:** Docker Desktop has 4 GB RAM and its disk image is on a 99%-full C: drive, so a second
  full Fabric + build in nested Docker was not safe. Everything that could run against the existing local network ran
  as real root (TEST_CHECKLIST EC2-L).

## What went wrong and was fixed (all found by running, not by reading)

- `backup-identities.sh` assumed fabric-samples under `/opt/blockevidence`; it failed under the local layout. The
  crypto is now its own archive, relative to test-network/.
- MANIFEST `repo_commit: unknown`: root running git in a user-owned clone is refused ("dubious ownership"), and the VM
  has the same setup. Fixed with `git -c safe.directory=...`.
- MANIFEST counted a non-existent `evidence` table; it is `evidence_projection`.
- shellcheck SC2337: `cmd | grep -q` under pipefail can fail a passing check. Fixed in two places.
- `name=...$([ "$full" = 1 ] && echo -full)` would have killed the script under `set -e` for every hot backup. Caught
  by reading before the first run.

## Verified (TEST_CHECKLIST EC2-L, actual output there)

Verified:
- `vm-setup.sh` on Ubuntu 22.04, twice: idempotent, and the token is never printed.
- DuckDNS update against fake IMDSv2 and DuckDNS stand-ins.
- The refusal and confirmation guards.
- The checkpoint write with its signer check.
- Hot and full backups, with a restart after the full one.
- A simulated stop/start through `stop-all.sh` and `boot.sh` on the real local Fabric.
- `update.sh` touching only the backend.
- Caddy over TLS: redirect, headers, and the 60 MB upload rejected with 413 over TLS.
- The unit file and the Caddyfile validated.
- The Compose renders.

## Not verified until it runs on EC2

- `fabric-up.sh` end to end on a fresh host, including crypto generation by the CAs.
- The real systemd boot and shutdown.
- IMDS, DuckDNS and DNS propagation.
- Let's Encrypt issuance.
- Swap.
- Memory headroom on 8 GiB.
- Real client IPs through Docker's port publishing.
- `reset-all.sh` and `chaincode-upgrade.sh` past their confirmations.
- The restore procedure (README section 8, explicitly marked not rehearsed).

These go into the "run on EC2" checklist in Phase C.
