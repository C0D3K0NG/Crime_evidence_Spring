# Rollback

## Encrypted identity backups (IMP-003), written 2026-12-22 BEFORE the change

- **Revert target:** `7dd6b9d` (`main` before this change). Committed directly on `main` by owner decision.
- **Undo:** `git log --oneline 7dd6b9d..main` lists the commits; `git revert <commit>` the one titled "Encrypt identity
  backups". No history is rewritten.
- **Switch off without a revert:** remove `BACKUP_AGE_RECIPIENTS` from the server's `.env`; backups are plain `.tar` again.
- **Files:** `deploy/backup-identities.sh`, `deploy/README.md`, `.env.example`. No application code, migration or ledger change.
- **Cannot be undone by a revert:** a `.tar.age` already made still needs one of its private keys. Keep the keys.
- **Re-check after a rollback:** `sudo deploy/backup-identities.sh` exits 0 and writes a `.tar`.

## Role governance Phase 0 (design only), 2026-12-20

Docs only, no code or ledger changes, so this is not a risky edit. Rollback: delete branch `design/role-governance`. Each
later phase has its own rollback plan in `docs/ROLE_GOVERNANCE_DESIGN.md` §8, including what cannot be rolled back
(ledger writes, the genesis record, CA revocations). Those will be copied here before each phase starts.

## Retest follow-ups (dashboard redirect, case-record scope, sweep on demand), written 2026-12-20

Written after the edits, not before. They were small and additive, but CLAUDE.md asks for this first: noted honestly.
- **Revert target:** `origin/main` at 11067f6 (security review 2 merged). Branch `fix/retest-followups` holds all of it.
- **No runtime switch for D-116** (case scope). Roll back by image: `git -C /opt/blockevidence/repo checkout 11067f6`,
  then `sudo deploy/update.sh --no-pull`.
- **Sweep:** `BLOCKEVIDENCE_INTEGRITY_SWEEP_ENABLED=false` still stops the timer. The on-demand endpoint stays and runs
  one sweep per click. `BLOCKEVIDENCE_INTEGRITY_SWEEP_INITIAL_DELAY=10m` restores the old first-run delay.
- **Re-check after a rollback:** GET /api/cases as a FORENSIC_ANALYST lists every case again (the old behaviour);
  /actuator/health shows `integritySweep`.

## Security review 2 (A5 case-scoped reads, C5 integrity sweep, XFF test, threat model), written 2026-12-20 BEFORE the change

**Revert target:** local tag `pre-security-review-2` (= `f77f22c`, the live-audit commit; branch `fix/security-review-2`
starts there). `git switch fix/live-audit-hardening` or `git reset --hard pre-security-review-2` on this branch.
**What changes:** a new `service/EvidenceAccessService` called by every evidence read AND write path (EvidenceService,
CustodyService, StatusService, ReportService, CaseService.evidence, SearchService, DashboardService, ActivityService,
NotificationService); controller signatures gain `@AuthenticationPrincipal`; new repository queries (no Flyway migration);
a new `@Scheduled` integrity sweep (`integrity/` package) with a Postgres advisory lock, a health component and
`GET /api/admin/integrity`; tamper alerts now also go to AUDITOR and ADMIN users. No chaincode, Fabric or dependency change.
**Risky parts and how to undo each:**
- A5 hides items from COLLECTOR / FORENSIC_ANALYST / PROSECUTOR outside their scope (404). If a demo flow breaks in production
  and a code rollback is too slow: there is no runtime switch for A5 by design (a switch that disables an access rule is a
  bypass). Roll back the backend image: on the server `git -C /opt/blockevidence/repo checkout <previous commit>` then
  `sudo deploy/update.sh --no-pull`.
- The sweep writes (projection re-sync, notifications, audit rows) but never touches IPFS pins or the ledger. Turn it off
  without a rebuild: `BLOCKEVIDENCE_INTEGRITY_SWEEP_ENABLED=false` in /opt/blockevidence/.env, then `sudo deploy/update.sh --no-pull`.
  Rows it wrote: `audit_log` / `notifications` rows with type TAMPER_ALERT; nothing else to clean up.
**Re-check after a rollback:** `./mvnw test` green; GET /api/evidence/search as each role returns the pre-A5 counts;
`/actuator/health` UP without an `integritySweep` component.

## Live-audit hardening (rate limiting, Swagger off, frontend headers, content-key access, UX), written 2026-12-20 BEFORE the change

**Revert target:** local tag `pre-audit-hardening` (= `e087b27`, branch `fix/live-audit-hardening` starts there). Changes:
a new servlet filter in the Spring Security chain (`security/RateLimitFilter`, `ClientIpResolver`, `RateLimitProperties`),
a new `AuditAction.RATE_LIMITED` (stored as a string in `audit_log.action VARCHAR(40)`, no migration), springdoc
enabled flags in `application*.yml` + `docker-compose.prod.yml`, `frontend/next.config.ts` `headers()`, `CaseService`
create/addMember, `EvidenceService.requestDisposal` (extra best-effort key wraps), a new read-only
`GET /api/users`, an `EvidenceResponse.metadataUnavailableReason` field, and frontend page edits. No Flyway migration,
no chaincode change, no Fabric change, no new dependency.
**Risky parts and how to undo each:**
- **Rate limiter locks real users out** (wrong IP resolution = every user shares the proxy's bucket): set
  `BLOCKEVIDENCE_RATE_LIMIT_ENABLED=false` in the server `.env` and restart the backend container. That needs no code rollback.
- **CSP breaks the frontend** (blank page, blocked scripts): in Vercel, redeploy the previous production deployment
  ("Promote to Production" on the last good one), or `git revert` the next.config.ts commit and push.
- **Extra content-key wraps** only ADD `evidence_content_keys` rows. A rollback of the code leaves them, so those users keep
  read access. To withdraw one: remove the member from the case team (existing F3 revoke path). Never delete evidence (C-02).
Undo all of it: `git checkout main` / `git revert` the branch's commits, rebuild the backend
(`docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build backend`), redeploy Vercel.
**Re-check after a rollback:** `./mvnw test` green; `curl -s https://api.blockevidence.me/actuator/health` -> UP;
login works from the frontend; `curl -sI https://blockevidence.me` shows the headers expected for the restored version.

## Privacy Policy page, footer links and privacy notice (frontend only), written 2026-12-14 BEFORE the change

**Revert target:** local tag `pre-privacy-policy` (= `bf0ea9c`). Frontend-only: new `src/app/privacy/page.tsx`,
`src/components/site/*` (header, footer, notice), `src/lib/site.ts`; edits to `app/layout.tsx` (mounts the notice),
`app/page.tsx` (nav + footer moved into the shared components), `app/login/page.tsx` (link), the dashboard layout
(footer). No backend file, no dependency, no API call path changes. Undo: `git revert` the feature commits (or
`git checkout pre-privacy-policy -- frontend/src`), push; Vercel redeploys main.
**Re-check after a rollback:** `npm run lint`, `npx tsc --noEmit`, `npm run build` in `frontend/`; open `/`, `/login`,
a dashboard page. A visitor who dismissed the notice keeps a harmless `be.privacyNoticeDismissed` localStorage key.

## Backend on api.blockevidence.me, frontend on the apex (Vercel), written 2026-12-14 BEFORE the change

**Revert target (code):** local tag `pre-api-subdomain` (= origin/main `df0241b`). Changes: `dns-update.sh` (refuses
the apex and www, manages only the backend host's A record), `Caddyfile` + `docker-compose.prod.yml` (optional
`BLOCKEVIDENCE_LEGACY_HOSTS`, served alongside during the switch), `vm-setup.sh` defaults (host
`api.blockevidence.me`, CORS = apex + www), lib.sh host check, comments, runbook, `.env.example`. No application code.
Undo: `git revert` the commit, then on the VM `git pull`.
**The risky part is the switch-over on the VM and in Cloudflare.** Rollback by stage:
- **After the .env edit / restart, before touching the apex record:** put the old values back in
  `/opt/blockevidence/.env` (`BLOCKEVIDENCE_PUBLIC_HOST=blockevidence.me`, the previous CORS line, remove
  `BLOCKEVIDENCE_LEGACY_HOSTS`), `git checkout pre-api-subdomain` in `~/blockevidence` (the new dns-update.sh refuses
  the apex), `sudo systemctl restart blockevidence`. The `api` A record can stay; it is harmless.
- **After the apex A record was changed to Vercel:** in Cloudflare, edit the apex A record back to the instance's
  current IP (`curl -s https://checkip.amazonaws.com` on the VM), DNS only, TTL 60; then as above. Caddy still has the
  apex certificate on the caddy-data volume, so HTTPS works again as soon as DNS points back.
- **Never** delete the zone, change the nameservers, or turn the proxy (orange cloud) on for any record.
**Re-check after a rollback:** `sudo deploy/health-check.sh --public` (certificate for the host in .env), the CORS
preflight from runbook 5.2 with the old origin, `dig +short <host> @1.1.1.1`.

## Fabric ports on 127.0.0.1 only: daemon.json default-network-opts + deploy/fabric-rebind.sh, written 2026-12-14 BEFORE running it

**Revert target (code):** local tag `pre-port-binding-fix` (= `60b6120`, origin/main once pushed). Changes: `lib.sh`
(DOCKER_DAEMON_JSON + exposure helpers), `vm-setup.sh` (writes it; no longer restarts Docker under running containers),
`fabric-up.sh` (refuses to create fabric_test on a daemon without the loopback default), `health-check.sh` (exposure
stage), new `fabric-rebind.sh` and `tests/exposure-test.sh`. Undo: `git revert` the fix commit.
**The risky part is running fabric-rebind.sh** (locally for the test, then on the VM): it stops Fabric and removes the
Fabric containers, chaincode containers, the backend container and the fabric_test network, then recreates them. It
never removes a volume, organizations/ (crypto, CA sqlite DBs) or the wallet, and it takes a backup first
(backup-identities.sh) and refuses to continue without one.
- **If it fails before step 6** (nothing removed): `sudo deploy/fabric-restart.sh`, then `sudo systemctl restart
  blockevidence` (VM) or `docker compose ... up -d backend` (local). The network is exactly as before.
- **If it fails at/after step 6**: the volumes are still there. Recreate by hand: `cd $FSAMPLES/test-network &&
  ./network.sh up -s leveldb` (existing crypto = only `docker compose up -d` on the same compose_* volumes), then
  `docker compose -f compose/compose-ca.yaml -f /opt/blockevidence/ca-external-net.yaml up -d`, then
  `sudo deploy/fabric-restart.sh` and the backend. Never `network.sh down` (C: only reset-all.sh).
- **If a ledger volume or organizations/ were damaged** (should be impossible): `sudo deploy/reset-all.sh`, then
  `fabric-up.sh`, then restore identities from the step-4 backup (deploy/README.md "restore").
- **daemon.json:** the previous file is kept as `/etc/docker/daemon.json.bak.<epoch>`; copy it back and `systemctl
  restart docker` to undo (then fabric-restart.sh).
**Re-check after a rollback:** `peer channel getinfo -c crimechannel` height unchanged, `querycommitted` evidence 1.3
seq 1, wallet entries count, `sudo deploy/health-check.sh`.

## mvnw executable + Dockerfile chmod + fabric-up.sh --resume-from/--check, written 2026-12-14 BEFORE the change

**Revert target:** local tag `pre-mvnw-resume-fix` (= origin/main `6be5421`). Changes: git file modes (mvnw and 13
helper scripts to 100755; no content change), one added `RUN chmod +x mvnw` line in `Dockerfile` (build stage only;
the runtime image is unchanged), and `deploy/fabric-up.sh` gains `--resume-from 6|7|8` and `--check N` (a normal run
without arguments keeps exactly the same stages). Undo: `git revert` the fix commit, or
`git checkout pre-mvnw-resume-fix -- Dockerfile deploy/fabric-up.sh` (modes: `git update-index --chmod=-x <file>`).
**On the VM:** nothing on disk/in Docker is changed by pulling the fix; reverting it only removes the resume option.
**Re-check after a rollback:** local `docker compose build backend` (Docker Desktop checkouts are unaffected by the
mode), `./mvnw -B test`, shellcheck on deploy/*.sh.

## Container/volume/network detection fix in deploy/ (fabric-up preflight false positive), written 2026-12-14 BEFORE the change

**Revert target:** local tag `pre-detection-fix` (= origin/main `7b8a57a`). Touches `deploy/lib.sh` (container_state and new
exact-name helpers), `fabric-up.sh` (preflight), `fabric-restart.sh`, `reset-all.sh`, `backup-identities.sh`, adds
`deploy/tests/container-detection-test.sh`. Undo: `git revert` the fix commit; on the VM `git -C ~/blockevidence pull`
after the revert. Nothing on the VM's disk or in Docker is changed by the fix itself.
**Re-check after a rollback:** shellcheck on deploy/*.sh; note that the reverted code has the false positive again
(fabric-up refuses on an empty host), so a rollback must not be pulled onto a VM that still needs `fabric-up.sh`.

## DuckDNS -> Cloudflare DNS for blockevidence.me, written 2026-12-14 BEFORE any change

**Revert target:** local tag `pre-cloudflare-dns` (= the pushed `origin/main` before this change). The change renames
`deploy/duckdns-update.sh` to `deploy/dns-update.sh` (Cloudflare API), edits `vm-setup.sh`, `boot.sh`, the unit file,
comments in other deploy scripts, the Caddyfile comment, one error message in `docker-compose.prod.yml`, `.env.example`
and the docs. To undo: `git revert` the change's commits (they are pushed only after review), or `git reset --hard
pre-cloudflare-dns` before pushing.
**On the VM (if it was already set up with the new script):** `cd ~/blockevidence && git checkout pre-cloudflare-dns`,
then in `/opt/blockevidence/.env` add `DUCKDNS_TOKEN` and set `BLOCKEVIDENCE_PUBLIC_HOST=<name>.duckdns.org`
(`CLOUDFLARE_*` lines can stay; nothing reads them), `sudo systemctl daemon-reload`, `sudo systemctl restart blockevidence`.
A Caddy certificate already issued for blockevidence.me stays on `caddy-data` and is simply unused.
**Not touched:** application code, `docker-compose.yml`, Fabric scripts, the frontend.
**Re-check after a rollback:** shellcheck on deploy/*.sh, `systemd-analyze verify deploy/blockevidence.service`,
`docker compose -f docker-compose.yml -f docker-compose.prod.yml config -q` with a prod env file.

## EC2 deployment kit (deploy/), written 2026-12-14 BEFORE any change

**Revert target:** local tag `pre-ec2-deploy` (`718e510`, not pushed). Everything for this task is additive except one
edit to a verified file: `docker-compose.prod.yml` gains a `caddy` service + two volumes, and `.env.example` gains the
VM-only variables. To undo just those: `git checkout pre-ec2-deploy -- docker-compose.prod.yml .env.example`. To undo the
whole task: `git reset --hard pre-ec2-deploy` (stash first) or delete `deploy/` and revert the doc commits.
**Not touched:** application code, `docker-compose.yml` (local `docker compose up` stays identical), `Dockerfile`,
`scripts/fabric/*`, `chaincode/scripts/*` (the WSL flow), the frontend.
**Re-check after a rollback:** `docker compose -f docker-compose.yml -f docker-compose.prod.yml config -q` with a prod env file,
`docker compose config -q` with the local `.env`, `./mvnw -B test`.
**On the VM** (once it exists) nothing here is destructive except `deploy/reset-all.sh`, which takes a full backup first;
restoring that backup is the rollback for a reset (deploy/README.md, "Restore").

## Git history rewrite: progress-report PDF removed from every commit (2026-12-14)

**Ordering slip:** this entry was written straight AFTER the rewrite, not before it as CLAUDE.md requires. The backups below
were made and verified first, so the rollback path existed before the edit; only the doc came late.

**Backups (outside the repo, made before the rewrite):** `E:\BlockEvidence-git-backup-2026-12-14\`
- `blockevidence-all-refs.bundle` (`git bundle create --all`; `git bundle verify` -> "is okay"): every branch and tag
- `blockevidence-mirror.git` (a `git clone --mirror`)
- `BlockEvidence_Progress_Report.pdf` (a copy of the local file; the original is still in `frontend/src/components/`, ignored)

**Old -> new SHAs:** `main` `e8927bd` -> `3423788`; tag `pre-deploy-readiness` `0d2873e` -> `448b7ee`. The full map is in
`.git/filter-repo/commit-map` (local only).

**Restore everything as it was (before a push):** `git fetch --force --tags E:/BlockEvidence-git-backup-2026-12-14/blockevidence-all-refs.bundle "refs/heads/*:refs/heads/*"`
(run from another branch, or `git reset --hard e8927bd` after fetching). Or replace the repo with a clone of the mirror.
**After a push** a rollback means force-pushing the old history back, which republishes the PDF; don't.
**Re-check after a rollback:** `git log --all -- frontend/src/components/BlockEvidence_Progress_Report.pdf`, `git remote -v`,
`./mvnw -B test`.

## Deployment readiness (docs/DEPLOYMENT_READINESS.md), written 2026-12-14 BEFORE any fix

**Revert target:** local git tag `pre-deploy-readiness` (commit `0d2873e`, the last commit before this work;
tag not pushed). Each fix is its own commit, so a single concern can be undone with `git revert <sha>`;
everything at once with `git reset --hard pre-deploy-readiness` (destroys uncommitted work - stash first).

**What this stage touches:** `docker-compose.yml` (port binds to 127.0.0.1, seed password now required),
new `docker-compose.prod.yml`, `Dockerfile` (fixed UID, HEALTHCHECK, JVM memory), `.dockerignore`,
`.env.example`, `application.yml` (guard flag, forwarded headers, explicit graceful shutdown), a new startup
listener (`RealLedgerGuard`) registered in `META-INF/spring.factories`, `scripts/fabric/enroll_users.sh`
(`PG_CONTAINER`), frontend `api.ts` / `next.config.ts` / pages' `console.error` / login placeholder /
401 interceptor, README, and the removal of `frontend/lint_log*.txt` and the progress-report PDF from git (the
PDF stays on disk, newly gitignored). No Flyway migration, no chaincode change, no endpoint added or removed.

**Non-git side effects:** none on Fabric or the WSL wallet. Step 3 creates throwaway Docker volumes/containers
under a separate Compose project name; remove with `docker compose -p <name> down -v`.

**What to re-check after a rollback:** `./mvnw -B test` (baseline 255/0/0), `npm run build` in `frontend/`,
`docker compose up` with the pre-existing `.env` (note: after rollback the seed password is optional again),
and that `frontend/src/components/BlockEvidence_Progress_Report.pdf` still exists on disk if it was wanted -
a rollback re-tracks it, so re-check it is not pushed.

## Frontend integration (frontend/), written 2026-09-23 BEFORE copying anything

**Revert target:** git tag `v1.0-backend` (commit `cb0b068`, pushed to origin) - the entire backend, chaincode
and docs/ tree as of the end of Phase 5, before any frontend code existed. Roll back with
`git reset --hard v1.0-backend && git clean -fd` (this also removes an untracked `frontend/` directory) or,
if committed, `git revert` the frontend commit(s) specifically.

**What this stage adds:** a new top-level `frontend/` directory (a copy of `client/` from
`https://github.com/debopamghosh12/Crime_evidence`, with its own `api/`/`prisma/`/root-level Node backend
deliberately excluded - never copied, never referenced) - entirely new files, nothing existing is touched
inside it. On the Spring side: one CORS configuration change (`SecurityConfig` or a new `WebMvcConfigurer`
bean permitting `http://localhost:3000`) - the only backend code this stage touches. No database migration,
no chaincode change, no existing endpoint's behaviour changes.

**Non-git side effects:** none anticipated - the frontend is a static Next.js dev-server client with no
build artifacts checked in (`node_modules`/`.next` excluded by `frontend/.gitignore`, matching the source
repo's own `.gitignore`). If `npm install` is run inside `frontend/`, that installs into
`frontend/node_modules` only, not tracked by git, safe to delete (`rm -rf frontend/node_modules`) as part of
any rollback.

**What to re-check after a rollback:** that `SecurityConfig`'s permitted-origins list reverts to whatever it
was before (or is removed entirely if this was its only entry beyond the docs endpoints from K2); that no
Spring test was added assuming CORS headers are present (`SecurityAndErrorFormatTest` and friends should be
unaffected either way, since CORS is a browser-enforced concept, not a server-side authorization check).

## F2/F3 envelope encryption + key management, written 2026-09-22 BEFORE building it

**Revert target:** git tag `phase5-ready` (commit `92df666`, pushed to origin). Everything below is
uncommitted until the owner reviews it live; roll back with `git stash -u` (keeps a copy) or
`git reset --hard phase5-ready && git clean -fd`.

**What this stage adds:** Flyway `V6__envelope_encryption.sql` (`user_keys`, `evidence_content_keys` - new
tables, no existing table altered); new `crypto/` (or similarly named) package (`ContentKeyService`,
`UserKeyService`, wrap/unwrap helpers); `EncryptionProperties` (+1 new env var,
`BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY`); edits to `EvidenceService` (register/update gain
encrypt/decrypt/unwrap steps, `update` gains a new 403 `KEY_NOT_AUTHORISED` path), `CaseService`
(`addMember`/`removeMember` gain re-wrap/revoke calls), `DevUserSeeder` (provisions a keypair per seeded
user), a new `GET /api/evidence/{id}/file` endpoint + controller method. **`VerificationService` is NOT
changed** (section 7 of the design: it already hashes whatever bytes it fetches, and those bytes are now
ciphertext - no code there needs to know encryption exists).

**Non-git side effects:**
- **Postgres:** Flyway V6 creates `user_keys`, `evidence_content_keys`. Undo:
  `docker exec be-postgres psql ... -c "drop table evidence_content_keys, user_keys; delete from flyway_schema_history where version='6'"`.
- **IPFS:** every file/metadata document pinned during live verification from this point on is CIPHERTEXT
  (`IV || AES-256-GCM(...)`), not the plaintext earlier phases pinned - reading an old CID from before this
  stage still returns plaintext (unaffected; ECK-encryption only applies going forward, existing evidence is
  never retroactively re-encrypted, matching the project's "never touch existing ledger/IPFS content" stance).
- **Ledger:** `fileSha256`/`metadataSha256` recorded on the ledger for any evidence registered during/after
  this stage's live verification are ciphertext hashes, not plaintext hashes - permanent, like all ledger
  writes; a rollback of the CODE does not change what is already on the chain.
- **No new container, no new external service** - the master key is a config value only
  (`BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY`), never written to disk by the app itself.

**Pre-condition checked before building:** CONSTRAINTS.md C-10 added and approved by the owner (the
master-key single-point-of-compromise trade-off is accepted going in, not discovered after).

**Re-check after rollback:** `git describe --tags` shows `phase5-ready`; `./mvnw test` reports the pre-F2/F3
count passing; `GET /api/evidence/{id}` for evidence registered before this stage still round-trips and
verifies exactly as before (plaintext, unaffected).

---

## A2 chaincode cutover (evidence v1.3), written 2026-09-22 BEFORE deploying it

**This is the risky edit CLAUDE.md asks for a rollback note before, not after.** Deploying `evidence` v1.3 makes the
chaincode REFUSE every write whose caller certificate has no `role`/`hf.EnrollmentID` attribute - which is every
identity that existed before A2, including the backend's own service identity (`User1`). By design (A2-Q3, hard
cutover), **there is no way to make v1.3 accept the old shared identity again**; the only way back is:

1. **Revert target:** commit `202ba64` (tag `phase3-done`) if this session's E3/A2 work is reset with git, OR simply
   keep pointing the backend at chaincode `evidence` v1.2 (unchanged, still committed on the channel) by NOT changing
   `blockevidence.fabric.chaincode`/deploying nothing further - v1.2's `authorise()` never reads certificate
   attributes at all, so it keeps accepting the shared identity exactly as before, with or without a wallet configured.
2. **A chaincode version cannot be un-deployed.** If v1.3 is deployed and needs to be walked back for ANY reason
   (an enrollment gap discovered late, a real user with no wallet entry), the fix is deploying v1.4 with the OLD
   (Phase 2/3) `authorise()` restored - a new higher sequence, same as every other chaincode change in this project.
3. **Pre-condition, checked and passing before v1.3 is deployed (this session):** all 6 enabled dev users are
   enrolled (`scripts/fabric/enroll_users.sh`, verified against real PostgreSQL) and a live write signed with a real
   wallet identity against the CURRENT (v1.2, non-enforcing) chaincode already succeeds and shows the correct
   creator certificate via `qscc` (TEST_CHECKLIST Appendix P3-A2) - so v1.3's enforcement is not expected to break
   any of the 6 dev users' writes.
4. **What would immediately break if a 7th user existed with no wallet entry:** every write they attempt, with
   `403 LEDGER_IDENTITY_MISSING` from the Java side before the chaincode is even asked (not a chaincode error) - not
   currently possible since users exist only through `DevUserSeeder`, all 6 of whom are enrolled.
5. **Files changed for this stage** (all additive/new, nothing in Phase 1/2 evidence code removed): chaincode
   `authorise()` (`evidence.go`), `policy.go` (attribute name consts), fake test identity (`fake_ledger_test.go`),
   `identity_test.go`; Java `ledger/IdentityStore`, `ledger/WalletIdentity`, `ledger/FileWalletIdentityStore`,
   `ledger/WalletHealthIndicator`, `FabricProperties` (+2 fields), `LedgerErrorCode` (+1 value), `FabricLedgerService`
   (writes now use a per-user `Gateway`, reads unchanged), `application.yml` (+2 properties), `pom.xml` (+1 explicit
   dependency, already transitively present); `scripts/fabric/bootstrap_registrar.sh`, `scripts/fabric/enroll_users.sh`.

**Side effects git does NOT undo, specific to this stage:**
- **Fabric CA:** `be-registrar` is registered on `ca_org1` (least-privilege, per docs/A2_IDENTITY_DESIGN.md; cannot
  be deleted, only revoked) and all 6 dev users are registered and enrolled with a `role`/`hf.EnrollmentID`
  certificate (one-time secrets already consumed, `maxenrollments 1`). None of this is undone by reverting Java or
  chaincode source.
- **Wallet directory:** created outside the repo at the operator-chosen `FABRIC_WALLET_DIR`; deleting it makes every
  write answer `LEDGER_IDENTITY_MISSING` again (safe - it is exactly the "not enrolled" state).
- **Chaincode `evidence` v1.3** (once deployed below) is committed on the channel permanently, same as every
  earlier version.

## Phase 3 (D1-D3, E1-E3, A2), written 2026-09-22 before the edit

**Revert target:** git tag `phase2-done` (commit `7b814eb`, pushed to origin). Earlier: `phase2-spring-done` (`9e159b5`), `phase1-done` (`c1a4d4b`).
Phase 3 work is uncommitted until the owner reviews it. Roll back with `git stash -u` or `git reset --hard phase2-done && git clean -fd`.

**Repository changes expected:** new Flyway migration `V2__cases.sql` (Postgres schema: a NEW migration, never an edit of V1); new
entities/services/controllers for status, custody and cases; additive chaincode functions (a NEW chaincode version, see below);
`LedgerService` gains methods (additive); docs. **Nothing that authenticates Phase 2 writes changes before the owner approves the A2 design
(docs/A2_IDENTITY_DESIGN.md).**

**Side effects git does NOT undo:**
- **Postgres:** Flyway V2 creates tables `cases`, `case_members`. Undo: `docker exec be-postgres psql ... -c "drop table case_members, cases; delete from flyway_schema_history where version='2'"`
  (or remove volume `be-postgres-data`).
- **Fabric CA (A2 spike):** the design work registers and enrolls a throwaway identity `a2spike-*` on `ca_org1` and revokes it. A CA registry entry
  cannot be deleted, only revoked. Harmless, and listed here so it is not a surprise.
- **Fabric ledger / chaincode:** any new chaincode version (`evidence` v1.2+ with a higher sequence) is committed to the channel and cannot be
  removed; see docs/FABRIC_RUNBOOK.md. Ledger test data is permanent; Phase 3 test records use case ids `FAB-P3-*`.
- Containers started for verification are stopped again at the end of the session.

**Recorded after the fact (2026-09-22, end of Phase 3 build):**
- Chaincode `evidence` **v1.2 seq 3** is committed on the channel (`querycommitted` shows `evidence 1.2 seq 3`); it cannot be removed, only superseded.
  Records written under it carry the `transfer` field, which v1.1 code would not understand: to go back you would deploy v1.1's code as a
  new higher sequence, not "undo" seq 3.
- An unused package `evidence_1.0:a06b4dc1...` is installed on BOTH peers (a first deploy was run without `VER=1.2 SEQ=3` and refused at approval;
  nothing was committed). It is harmless and was left in place.
- The A2 CA spike registered UUID-named test identities on `ca_org1`; all were revoked afterwards (registry entries remain by design).
  The original identities (`admin`, `peer0`, `user1`, `org1admin`, `appUser`) were verified untouched. The spike scripts were not kept in the repository.
- Postgres has tables `cases`, `case_members` and Flyway row `2 | cases` (undo commands above). Two test cases `FAB-P3-CASE-*` exist.
- New ledger records with case ids `FAB-WIRE-P3`, `FAB-P3-1`, `FAB-P3-CASE-*` are permanent.

---

## Chaincode + FabricLedgerService (G2), written 2026-09-22 before the edit

**Revert target:** git tag `phase2-spring-done` (commit `9e159b5`: Phase 2 Spring side with the in-memory
reference ledger, 117 tests). Earlier points: `phase1-done` (`c1a4d4b`, pushed), `baseline-docs`.
**Nothing from this stage is committed until the owner reviews it.**

**Repository changes:** new top-level `chaincode/evidence/` (Go, incl. a `vendor/` directory), `FabricLedgerService`
(real), `FabricProperties`, `pom.xml` (adds `fabric-gateway` and `grpc-netty-shaded`), `application.yml`,
new Java tests, docs. Roll back with `git stash -u` (keeps a copy) or `git reset --hard phase2-spring-done && git clean -fd`.

**Update 2026-09-22:** the chaincode stage is complete and UNCOMMITTED. New repo paths: `chaincode/` (Go module + `scripts/`), `scripts/live/`,
`src/test/resources/fabric/`, `docs/FABRIC_RUNBOOK.md`. All Fabric containers were stopped again at the end of the session.

**Fabric-side effects that git does NOT undo** (this stage revives and modifies a network that had been
stopped for 4 months):
- The existing Docker containers `ca_org1`, `ca_org2`, `ca_orderer`, `orderer.example.com`,
  `peer0.org1.example.com`, `peer0.org2.example.com` are STARTED (they existed; nothing was recreated unless
  the section "Network revival log" in TEST_CHECKLIST.md says so). Stop them with
  `docker stop ca_org1 ca_org2 ca_orderer orderer.example.com peer0.org1.example.com peer0.org2.example.com`.
- Chaincode `evidence` is installed on both peers, approved by both orgs and **committed to the channel definition**: v1.0 seq 1
  (superseded) and **v1.1 seq 2** (current). A committed chaincode definition cannot be removed from a channel; a new version needs a new
  sequence. Chaincode containers/images named `dev-peer0.org*-evidence_1.0-*` are created; remove with
  `docker rm -f` / `docker rmi` on those names.
- Ledger data written by the live run (evidence records, blocks) stays in the peers' ledgers. It is test data
  and is tagged by case ids `FAB-DIRECT`, `FAB-WIRE`, `FAB-LIVE-1..4`. The channel went from block 48 to 93. It cannot be deleted from a Fabric ledger; to discard it, remove the
  peer containers/volumes and recreate the network.
- Verification containers `be-postgres` (5433) and `be-ipfs` (5001, `--offline`) as before.
- `E:\FinalYrProjects\EvidenceBackendabric-samples` is only READ (crypto material paths); nothing there is modified.

**Re-check after rollback:** `git describe --tags` shows `phase2-spring-done`; `./mvnw test` reports 117 passing;
`git status` clean; the default profile answers evidence calls 501 (stub) again.

---
## Phase 2 build (evidence management: B1-B5, C1-C3, G2), written 2026-09-22 before the edit

**Revert target:** git tag `phase1-done` (commit `c1a4d4b`, pushed to `origin`). Phase 2 work is
uncommitted until the owner reviews it, so this tag is the revert point for everything below.

**What Phase 2 adds:** `src/main/java/.../domain/`, evidence classes in `controller/`, `dto/`, `service/`,
`ledger/`, `storage/`, `exception/`; `docs/CHAINCODE_DESIGN.md`; `docs/features/{b1..b5,c1..c3,g2}-*.md`;
later, after design approval, a top-level `chaincode/` directory.
**What it modifies:** `HttpIpfsClient`, `IpfsClient`, `IpfsProperties`, `LedgerService`, `FabricLedgerService`,
`GlobalExceptionHandler`, `application.yml`, `SecurityConfig` only if a route rule is needed, and docs
(`ARCHITECTURE`, `DECISIONS`, `FLOW`, `TEST_CHECKLIST`, `HANDOVER`, `ROLLBACK`).

**How to roll back**
1. Everything: `git stash -u` (keeps a copy) or `git reset --hard phase1-done && git clean -fd`.
   Check `git status` first; nothing from Phase 2 is committed yet.
2. One file: `git checkout phase1-done -- <path>`.

**Non-git side effects:** Docker containers `be-postgres` (5433) and `be-ipfs` (5001) are started for
verification; Phase 2 pins real files into the Kubo node in `be-ipfs`. `docker rm -f be-ipfs be-postgres` and
`docker volume rm be-postgres-data` discard them. No Fabric container is started or modified before design
approval. Phase 2 adds no database migration.

**Re-check after rollback:** `git describe --tags` shows `phase1-done`; `./mvnw test` reports 53 passing.

---

## Phase 1 build (kept for history), written 2026-09-21
Revert target was tag `baseline-docs` (commit `66c8932`). Phase 1 is now committed (`c1a4d4b`, tag
`phase1-done`); the instructions above supersede it.
