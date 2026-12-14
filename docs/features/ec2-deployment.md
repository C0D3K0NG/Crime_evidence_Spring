# Feature: EC2 deployment kit (deploy/) - Phase A

**Scope (owner, 2026-12-14):** everything needed to run the real-Fabric stack on one AWS EC2 instance (ap-south-1,
m7i-flex.large (D-096; first written for t3.large), Ubuntu 22.04, DuckDNS, Caddy, stopped when idle), built without access to AWS. The owner runs it and reports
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
| `deploy/dns-update.sh` (was `duckdns-update.sh` until D-099) | IMDSv2 -> Cloudflare A record for blockevidence.me, DNS only, TTL 60 (token via curl stdin) -> optional DNS wait |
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
  type. The owner then switched to m7i-flex.large (D-096); t3.large stays as a fallback mention only. Also: the Free plan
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

## Owner follow-ups after Phase A (2026-12-14)

- **Instance type:** m7i-flex.large from the start (D-096). Runbook step 0/1.3, the OOM advice and DEPLOYMENT_DESIGN
  section 6 updated; t3.large is a fallback mention only.
- **CA `adminpw`:** kept and recorded as an accepted demo risk (KNOWN_GAPS B, D-097). It is not simple to change:
  three places in pinned upstream fabric-samples, effective only at CA database creation, plus `bootstrap_registrar.sh`.
  Its exposure is nil off the host: published on 127.0.0.1 only, and not in the security group.

## Phase B: Vercel and the live smoke test

**Scope:** exact Vercel settings, the server-side CORS step, and a post-deploy smoke test on the live URLs (runbook
section 5, D-098).

**Facts checked before writing:**
- `frontend/next.config.ts` already fails a production build without an https `NEXT_PUBLIC_API_URL` (D-07).
- `src/lib/api.ts` uses `${API_BASE_URL}/api/...`, so the URL must have no trailing slash.
- Tokens live in sessionStorage, not cookies, so the cross-site pair (vercel.app and duckdns.org) needs no cookie
  settings.
- CORS allows only `Authorization` and `Content-Type` headers and exact origins.
- The smoke steps use the UI's real labels: "Request Transfer", "Verify Integrity", "Generate Report", "Request
  Disposal", "Approve (JUDGE only)", and Custody → "Accept".
- The case form and the transfer dialog take user UUIDs, so the runbook gives a `psql` one-liner (rehearsed locally)
  and the `/dashboard/<id>` address-bar trick.
- The workflow order respects the chaincode's rules: only the custodian can transfer, and there can be no transfer
  while a disposal is pending. So the order is transfer and accept first, then disposal, then the report.
- Audit IP: on Linux, Docker's published ports DNAT external traffic with the client address preserved, Caddy
  appends it to `X-Forwarded-For`, and RemoteIpValve trusts only 172.30.0.10. So V11 should show the visitor's IP;
  not observable until EC2.

**Verified locally:** EC2-L.16 (frontend production build), EC2-L.17 (the laptop-side commands: V12 413, V13 health,
CORS preflight 200/403).

**Not verified until it runs live:**
- V1-V11 in a browser.
- The Vercel build on Vercel's own infrastructure.
- The real client IP in the audit log (V11).

## Phase C: report-facing docs

- **KNOWN_GAPS section F:** every item that is still unverified until EC2, each with why the local rehearsal could
  differ and the check that closes it. The CA `adminpw` accepted risk is in section B.
- **TEST_CHECKLIST "EC2 — run on the instance":** a tickable owner checklist with commands and pass criteria:
  - R1-R6: launch, setup, DuckDNS, fabric-up, checkpoint write, first backup.
  - R7-R10: exposure, certificate and service, memory, stop/start cycle.
  - R11 plus V1-V13: CORS and the live smoke test.
  - R12-R13: full backup, redeploy.

  Every row asks for pasted output, per CLAUDE.md. The exposure check R7 was added because the "only 22/80/443"
  claim rests on two layers (the security group and Docker's 127.0.0.1 default bind), and neither was observable
  locally.
- **Runbook section 9: cost and the end of the Free plan.** It covers what is billed while running versus stopped,
  rough monthly figures (approximate third-party ap-south-1 prices, labelled as such, with the console pages as the
  source of truth), the warning that 24/7 running can use up the credits and close the account early, and a 9 June 2027
  checklist (full backup downloaded, keep the key, token and results, then upgrade or close, and clean up only the
  `Project=BlockEvidence` resources).

## DNS switch: DuckDNS -> blockevidence.me on Cloudflare (D-099, 2026-12-14)

The owner registered `blockevidence.me` and moved it to Cloudflare. Rollback was written first (ROLLBACK.md, tag
`pre-cloudflare-dns`).

**Changed:**
- `duckdns-update.sh` was renamed to `dns-update.sh` (Cloudflare v4 API).
- `vm-setup.sh` sets `BLOCKEVIDENCE_PUBLIC_HOST=blockevidence.me` and prompts for the Zone ID, plus the token
  through hidden input.
- `boot.sh` step 1, the unit's description, comments, `.env.example`, the compose error message.
- The runbook (step 2 rewritten, every `<name>.duckdns.org` replaced by `blockevidence.me`, new troubleshooting for
  an expired token and a proxied record, domain renewal in the cost table), and the run-on-EC2 checklist R3.

**Kept as written, on purpose:** earlier DuckDNS mentions in DECISIONS D-090..D-098, TEST_CHECKLIST EC2-L.1-17 and
HANDOVER entries, and the history sections above. They record what was decided and run at the time.

**Verified:**
- EC2-L.18: 10 cases against fake IMDS/Cloudflare.
- EC2-L.19: static checks.
- The real delegation of `blockevidence.me` to Cloudflare, seen at 1.1.1.1 and 8.8.8.8.

**One bug found by running:** `dig` missing made the delegation check report "nothing". The script now says dig is
missing instead of misreporting DNS.

**Not verified until EC2:** the real token and zone ID against the real API (R3), and the Let's Encrypt certificate
for blockevidence.me (R8).

