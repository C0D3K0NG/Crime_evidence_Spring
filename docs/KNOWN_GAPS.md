# Known gaps and limitations (report-facing)

**Purpose.** An honest list of what is NOT tested, NOT built, or only partly true, so the report and the demo claim nothing that
was not done (FEATURE_LIST.md: "keep an honest split so nothing is claimed that is not built"). Every entry names where the detail
lives. Last updated 2026-12-14 (section F: EC2 deployment, unverified until run on the instance); before that 2026-09-22 (Phase 3 and Phase 4 both complete: G3, H1-H4, A6 all built, verified live and owner-approved). Update this file whenever a gap is closed or a new one is found; never delete an
entry silently, mark it resolved with the date.

## A. Deliberately left UNTESTED (owner decision 2026-09-22)

These were considered, judged out of scope for the final-year deliverable, and are stated as known gaps rather than dropped.

| Gap | What is not known | Why it matters | Detail |
|---|---|---|---|
| **Single-org endorsement failure** | What the backend returns when one of the two organisations' peers is down or refuses to endorse (the channel policy needs both) | Writes would fail; we have not observed the exact error mapping | TEST_CHECKLIST P2-F.9; the gateway's error text for this case has never been fed to `FabricErrors` |
| **Ordering service (orderer) outage** | Behaviour of `submitTransaction` while `orderer.example.com` is down, including timeouts and whether a submitted write can be committed later than the API reported | A write could time out at the API yet still commit afterwards | P2-F.9; `submitTimeout` and `commitTimeout` are set but were never exercised |
| **Peer failover** | The backend talks to ONE peer (`peer0.org1`). There is no failover to Org2's peer | One peer down = ledger unavailable (observed: 503, recovers when the peer returns) | P2-F.7 F3, ARCHITECTURE section 12 |
| **Load and concurrency at scale** | Throughput, latency under load, memory for concurrent 50 MB uploads (only one 20 MB upload timed) | Unknown capacity; the 2 s block batch timeout bounds write latency | P2-F.9, TEST_CHECKLIST P2.4, B2 write-up |

## B. Security and trust gaps

| Gap | Status | Detail |
|---|---|---|
| **C-08: the chaincode trusts the role the backend passes** (not authenticated) | **REVISED 2026-09-22 (A2), not fully closed.** The chaincode now authenticates user+role from a Fabric CA certificate, and a forged argument is refused - but the backend still custodies every user's private key, so a compromised backend host can sign as any enrolled user | CONSTRAINTS.md C-08 (reworded), A2_IDENTITY_DESIGN.md section 4, TEST_CHECKLIST Appendix P3-A2 |
| **A2 residuals, not closed by design:** registrar credentials exist offline (their loss lets an attacker enroll `role=JUDGE` users); no peer-side certificate revocation (no channel CRL configured, so a revoked-at-the-CA identity still works until its certificate expires); role/attribute changes need re-enrollment; certificate expiry (1 year) and renewal are operational, not automatic | OPEN by design | A2_IDENTITY_DESIGN.md section 4, `docs/DECISIONS.md` D-047..D-050 |
| **IPFS content is not private.** A default node joins the public network; even `--offline` stores files and metadata unencrypted | **CLOSED for evidence registered from 2026-09-22 onward (F2/F3).** File and metadata content is now AES-256-GCM encrypted before pinning, per-user RSA-wrapped keys (F3). Earlier-registered evidence is NOT retroactively encrypted | docs/features/f2-f3-envelope-encryption-key-management.md, DECISIONS D-020/D-058/D-059, CONSTRAINTS C-09/C-10 |
| **F2/F3's master key is a single point of compromise for every user's content key** (by design, same trust tier as C-08) | OPEN, accepted (no HSM/rotation in scope) | CONSTRAINTS C-10 |
| ~~F2/F3 was verified against `memory-ledger`, not real Fabric~~ | **RESOLVED 2026-09-22.** The lost Fabric CA registrar credential and dev-user wallet were rebuilt (owner-approved, D-060/D-061); both previously-unconfirmed checks (a real chaincode write, the custody-transfer-receiver auto-wrap off G3's real event stream) now pass live | DECISIONS D-059/D-060/D-061/D-062, docs/features/f2-f3-envelope-encryption-key-management.md |
| **Free-text ledger fields (`reason`, `note`/`notes` on status change, disposal, transfer) are length-checked only, never content-checked.** A user could type personal data into one and it becomes permanently immutable. Not a C-06 violation (the system never adds personal data itself), but a real human-input residual, found by the F4 audit | OPEN, accepted (content-scanning free text is out of scope) | docs/features/f4-personal-data-off-chain-audit.md |
| Access tokens outlive user deactivation by up to 15 min; refresh tokens are not purged | OPEN | ARCHITECTURE section 10 |
| Read access is not limited by case (A5 unscheduled): any authenticated role reads any evidence | OPEN | D-019, B3 write-up |
| **EC2: the Fabric CAs keep test-network's bootstrap password `admin:adminpw`** (all three CAs) | OPEN, **accepted demo risk** (2026-12-14). The CA ports are published on 127.0.0.1 only (Docker default bind, D-092) and are not opened in the security group, so the password is reachable only from a root shell on the VM, which can read the CA keys anyway. Changing it would mean patching pinned fabric-samples files (D-097) | DECISIONS D-092, D-097; deploy/README.md 1.2 |
| Upload type check trusts the client-declared content type; no content sniffing or malware scan | OPEN | D-026 |
| ~~No rate limiting (K4), no HTTPS/CORS/headers hardening (K5)~~ | **PARTLY RESOLVED 2026-12-20** (live audit, D-104/D-105/D-107): in-app fixed-window rate limiter (login/refresh 5/min per IP, API 120/min per user) and frontend security headers + CSP. Residuals in section E2 below | FEATURE_LIST.md, docs/features/k4-rate-limiting.md, docs/features/k5-frontend-security-headers.md |

## C. Integrity and operations gaps

Deployment readiness residuals (2026-12-14, docs/DEPLOYMENT_READINESS.md, docs/features/deployment-readiness.md):

| Gap | Status | Detail |
|---|---|---|
| `RealLedgerGuard` checks that the Fabric material is present, readable and correctly shaped, NOT that the certificates are valid or that the peer answers | ACCEPTED by design. Validity shows up as `ledger` DOWN in ADMIN health, as before | TEST_CHECKLIST DR.2 |
| ~~Containerised backend -> real Fabric (fabric_test network, uid 10001 reading real 0640 keys) has never actually run~~ | **RESOLVED 2026-12-14 locally** (prod overlay from WSL on Docker Desktop: register, verify, custody transfer, per-user signing confirmed via qscc). Still to repeat on the Linux VM itself (DEPLOY-Q1) | TEST_CHECKLIST DR.8 |
| Real client IPs verified only through Docker Desktop (gateway addresses), not from the internet on Linux | OPEN, check on the VM | TEST_CHECKLIST DR.3 |
| 1536m backend limit / ~1.1 GB heap is a sizing guess, not a measurement next to Fabric | OPEN, `docker stats` at rehearsal | DEPLOYMENT_DESIGN 4.2 |
| One shared seed password for every role, ~~no login rate limiting~~ (rate limiting built 2026-12-20, D-104) | ACCEPTED for a demo (owner, Q2). Per-user passwords need A4, rate limiting needs K4 | DEPLOYMENT_READINESS S-05/S-10 |
| ~~The progress-report PDF remains in public git history (`2678896`)~~ | **Rewritten locally 2026-12-14** (owner-approved `git filter-repo`); public until the owner force-pushes | ROLLBACK.md, TEST_CHECKLIST DR.9 |

| Gap | Status | Detail |
|---|---|---|
| **Orphaned IPFS pins** are possible when a register fails during a ledger outage (compensation refuses to unpin what it cannot confirm) | ACCEPTED by design; no reconciliation sweep | DECISIONS D-024, D-037 |
| ~~No automatic retry on Fabric MVCC conflicts (F5)~~ | **BUILT 2026-09-22**, scoped to `register()`'s `createEvidence` call only (the one ledger write with no contended key, confirmed by reading the chaincode) - `update()`/status/transfer/disposal calls are NOT retried on a genuine MVCC conflict, since blindly resubmitting the same `expectedVersion` cannot help there (a meaningful retry would need a re-read-rebuild step per call site, not built) | D-063, docs/features/f5-upload-retry.md |
| A genuine Fabric-level MVCC conflict could not be naturally triggered live for F5's verification - `CreateEvidence` has no contended key by design, so this is verified by 6 focused unit tests with a controlled ledger double, not a live trigger | ACCEPTED, documented rather than contrived | D-063 |
| No scheduled integrity sweep (C5); verification is on demand only | NOT BUILT (stretch) | C2 write-up |
| Chaincode events now consumed and synced to Postgres (G3, 2026-09-22); H1-H4 (search, dashboard, feed, notifications) still read nothing from the resulting schema yet | G3 BUILT, H1-H4 NOT BUILT | docs/features/g3-ledger-event-sync.md |
| Ledger test data is permanent (Fabric ledgers cannot be edited): case ids `FAB-DIRECT`, `FAB-WIRE`, `FAB-LIVE-*`; channel height 48 -> 93 | ACCEPTED; recreating the network removes it | FABRIC_RUNBOOK section 7 |
| Certificate expiry/rotation on the Fabric side, channel-level revocation lists | NOT ADDRESSED | A2 design |
| ~~No automated integration test against a real PostgreSQL in CI~~ | **PARTIALLY CLOSED 2026-09-22 (L2):** `EvidenceRegistrationIntegrationTest` runs the main flow against a real Testcontainers Postgres, mocked Fabric/IPFS. Still not wired into a CI pipeline - no CI at all (L4) is still NOT BUILT | D-066, docs/features/l2-l3-testcontainers-and-compose.md |
| **Fabric is not part of `docker-compose.yml` (L3)** - deliberately, after an owner-requested risk assessment found real risk in reproducing Fabric's own multi-stage, retry-looped bootstrap reliably for a genuine cold start. Stays a documented separate WSL step | ACCEPTED by design, owner-approved | D-067, FABRIC_RUNBOOK |
| **`memory-ledger`'s demo mode has no persistence**: a `docker compose` backend restart loses all evidence/ledger data (Postgres-native data - users, cases - survives). Found live during L3 verification | ACCEPTED, documented in `docker-compose.yml` itself and the feature doc, not just here | D-067 |

## D. Functional gaps (features not yet built, from FEATURE_LIST.md)

Phase 3 built: D1, D2, D3, E1, E2, E3, A2 (2026-09-22 - all of Phase 3). Still open: D4 (optional, never part of the 5-phase build order). Phase 4 COMPLETE: G3, H1, H2, H3, H4, A6 (2026-09-22). Phase 5 COMPLETE: F4 audited (2026-09-22, no violation found); F2, F3 built and fully verified live against real Fabric/PostgreSQL/IPFS (2026-09-22); F5 built (2026-09-22, scoped to register() only, see section C); I1 built and verified live on real Fabric (2026-09-22, docs/features/i1-chain-of-custody-report.md); L1 done (2026-09-22, D-065, 3 real gaps filled, 253 tests); L2/L3 done (2026-09-22, D-066/D-067, Fabric-in-Compose risk assessment done first, owner approved the fallback - Compose for backend+Postgres+IPFS only, Fabric stays a documented separate WSL step); K2 done (2026-09-22, D-068, springdoc/Swagger + rebuilt Postman collection, verified live: Swagger UI zero console errors, 42/42 Postman requests via Newman, full 255-test regression clean). **All five phases of FEATURE_LIST.md's own "Suggested build order" table are now complete**: K1,K3,A1,A3,G1,F1,G4 / B1-B5,C1-C3,G2 / D1-D3,E1-E3,A2 / G3,H1-H4,A6 / I1,F2-F5,L1-L3,K2 - every P0 feature in the whole list is included in that set. See docs/HANDOVER.md for the end-of-project summary. This is NOT the same as all 58 features in FEATURE_LIST.md: D4, A4, A5, B6-B8, C4-C5, D5, E4, I2-I4, J1-J3, K4-K6 and L4 were never part of the 5-phase build order and remain unbuilt, documented future/stretch work (see below and HANDOVER.md). A4 (admin user management) and A5 (case-level access) appear in no build phase; users exist
only through the dev seeder, all 6 of whom are now A2-enrolled (`scripts/fabric/enroll_users.sh`); a user added once A4 exists
would need the same enrollment step run for them before their first write (docs/FABRIC_RUNBOOK.md section 8).

G3 specifics:
- **Single active listener instance:** no coordination (e.g. a Postgres advisory lock) for running more than one;
  fine at this project's scale, would race on the checkpoint if ever run clustered.
- **One `GetHistory` ledger read per event**, cost growing with an item's version count over its lifetime; a
  chaincode function returning one specific version would be more efficient but does not exist (out of scope, touches the chaincode).
- **The `eventSync` health DOWN threshold (5 consecutive failures) is a fixed constant**, not configurable per environment.

H1-H4/A6 specifics, all found while building them:
- **H1's free-text search matches only the CURRENT `evidence_projection.last_reason`**, not any earlier version's reason
  (found live, DECISIONS D-054) - the projection is a current-state table by design.
- **A6's VIEW/DOWNLOAD auditing covers evidence access only** (`GET /api/evidence/{id}` and its verify variants), not
  every read endpoint (search/dashboard/activity/cases).
- ~~**A6's IP address has no `X-Forwarded-For` handling**; behind a reverse proxy every entry would show the proxy's address.~~
  **RESOLVED 2026-12-14** (DEPLOYMENT_READINESS S-06, D-087): Tomcat's `RemoteIpValve` takes the client IP from
  `X-Forwarded-For` only when the TCP peer is the configured trusted proxy (`BLOCKEVIDENCE_TRUSTED_PROXIES`, the Caddy
  container's /32), so a client cannot forge its audited address; off by default (local dev unchanged).
  `ForwardedClientIpIntegrationTest` (8 tests, real Tomcat). Residual: the recorded IP is only as honest as the proxy - if
  the trusted-proxy setting is ever widened to a whole private range, any container on that network could forge it.
- **`audit_log` and `notifications` have no retention/purge policy**; both grow without bound, same class of gap as
  `refresh_tokens` (ARCHITECTURE section 10).
- **H4 email notifications are not built** (explicitly out of scope, no mail server configured, per the owner).


Phase 3 specifics, all found while building it:
- ~~**No user-lookup endpoint:** a client must already know a receiver's user id to start a custody transfer, and the custody timeline shows
  ids, not names.~~ **RESOLVED 2026-12-20** (D-110): `GET /api/users` (id, name, role of enabled users) feeds dropdowns and name labels.
  The API responses themselves still carry ids only; the PDF report (I1) still prints ids.
- **Status changes are not restricted to the custodian:** COLLECTOR, FORENSIC_ANALYST and PROSECUTOR may each move any item along the
  legal line (D-040). Per-step or custodian-only rules are an owner decision.
- **Pending transfers never expire.**
- **No endpoint closes a case** (status OPEN/CLOSED exists in the schema); no case-level read restriction (A5).
- **E3's off-chain link write is not transactional with the ledger write** (docs/features/e3-evidence-case-link.md): if it fails after
  the ledger write already succeeded, the evidence stays correct on the ledger but is missing from the case's off-chain index until
  reconciled; there is no reconciliation sweep (same class of gap as orphaned IPFS pins, D-024/D-037).
- **Custody events show opaque user ids;** only the Phase 2 write txIds were individually looked up in the peers' ledger (qscc), not each Phase 3 step.
- **No automated real-PostgreSQL test:** the case bug found live (docs/bugs/case-lead-change-unique-violation.md) is exactly what mocked
  repositories cannot show; live scripts cover it, CI does not.

## F. EC2 deployment: unverified until it runs on the instance (added 2026-12-14)

The deployment kit (`deploy/`, D-090..D-098) was rehearsed only locally (TEST_CHECKLIST EC2-L.1-17): an Ubuntu 22.04
container for `vm-setup.sh`, and WSL as root against the existing local Fabric network for the rest. Until the owner
runs the runbook on EC2 and ticks TEST_CHECKLIST "EC2 — run on the instance", the following is **not known to work**.
Each row is closed by the R- or V-check named.

| Not yet verified | Why it could differ from the local rehearsal | Closed by |
|---|---|---|
| `fabric-up.sh` end to end on a fresh host (network, channel, chaincode 1.3, registrar, enrollment) | never run from scratch locally (it refuses an existing network; a second Fabric would not fit the local disk) | R4 |
| The checkpoint write and signer check on EC2 | local only | R5 |
| systemd boot and shutdown (`blockevidence.service`, `boot.sh`, `stop-all.sh`) on a real stop/start | WSL is not booted by systemd the same way; only `systemd-analyze verify` and a manual run were done | R8, R10 |
| IMDSv2 and the real Cloudflare DNS update for `api.blockevidence.me`, DNS propagation | (the apex record was updated for real on 14 Dec 2026; the `api` record and the refusal of apex/www only against stand-ins, EC2-L.27) | R10b |
| The api/apex split: Caddy serving `api.` (plus the legacy apex during the switch), the apex and `www` on Vercel with Cloudflare DNS-only records, `www` → apex redirect | Caddy config checked with `caddy adapt` and CORS with local preflights only (EC2-L.28/29); Vercel's domain checks and certificates never exercised | R10b, R11, R11b |
| The Let's Encrypt certificate for `api.blockevidence.me` (Caddy) | locally Caddy used its own internal CA | R8 |
| Security group plus Docker's 127.0.0.1 default bind: only 22/80/443 reachable from outside | `daemon.json` was written in a container without systemd; never applied to a real daemon | R7 |
| Swap file and `vm.swappiness` | skipped inside the test container | R2 |
| Memory headroom of the whole stack on 8 GiB | measured nowhere; Docker Desktop here has 4 GB | R9 |
| The real client IP in the audit log through Docker's port publishing and Caddy | locally the client is the host itself | V11 |
| The live frontend at `https://blockevidence.me` (Vercel build, CORS from the apex/www/vercel.app origins, the V1-V11 workflow in a browser) | only a local `next build` and local preflights | V1-V11 |
| `reset-all.sh` and `chaincode-upgrade.sh` past their typed confirmations | destructive / irreversible, so deliberately stopped at the confirmation locally | not planned; run only when needed, with a fresh backup |
| Restoring from a backup (runbook section 8) | never rehearsed anywhere | not planned before the demo; stated as a gap in the report |
| m7i-flex.large launching under the Free plan in ap-south-1 | AWS docs list it as eligible; not observed | R1 |

## E. What was verified vs what was not (for the report's honesty statement)

- **Verified live on real infrastructure:** registration with streaming hash, on-disk corruption detection (TAMPERED) and missing
  content (NOT_FOUND), versioned updates, disposal instead of delete, history with real Fabric transaction ids, concurrent-update
  safety (exactly one winner), ledger outage handling and recovery, restart persistence, the chaincode's own role and state checks
  (driven directly through the peer CLI); custody transfer, status changes, cases, evidence-case links; A2 - every write now
  signed with the actor's own certificate (`qscc` shows the correct creator), the pre-A2 identity and mismatched-certificate
  cases refused through the peer CLI with real enrolled identities (TEST_CHECKLIST Appendix P3-A2). G3 - a first-ever run backfilling the
  whole ledger from block 0, writes made directly to the chaincode while the application was fully stopped and
  correctly caught up (with no duplicates) on restart, a redundant restart producing no double-processing.
- **Verified only against a fake or in-memory stand-in:** chaincode events; the Java service against an unavailable orderer/other org.
H1-H4/A6 (Phase 4 complete) - search/filter/pagination, dashboard aggregates, the activity feed, notifications for a
  transfer receiver, case members and a real live tamper alert, and A6's full set including the specific
  deactivation-visibility demonstration the owner required (a real user deactivated mid-session, their still-valid
  token's request produces a distinct TOKEN_USED_AFTER_DEACTIVATION row, not an ordinary VIEW).
- **Not verified at all:** section A above, the A2 residuals in section B, and everything in sections B-D marked OPEN or NOT BUILT.


## E2. Live-audit hardening residuals (2026-12-20, branch fix/live-audit-hardening)

- **Rate limiter is in-memory and per-instance** (D-104): counters reset on restart and are not shared between replicas. Fine for the
  single backend container; a second instance would double the effective limit. Fixed window, so up to 2x the limit can pass
  across a window boundary.
- **The 5/min login limit applies to scripts too:** Newman/Postman runs and the `scripts/live/` scripts that log in all six roles in quick
  succession from one IP will get 429 after the fifth login. Wait a minute, run them with `BLOCKEVIDENCE_RATE_LIMIT_AUTH` raised on a
  test instance, or set `BLOCKEVIDENCE_RATE_LIMIT_ENABLED=false` there (never in production).
- **Unauthenticated requests share a per-IP bucket;** users behind one NAT share the login bucket (5/min for the whole office).
- **CSP allows `'unsafe-inline'` scripts** (D-107, proven necessary for Next's inline bootstrap). A nonce via `proxy.ts` would remove
  it at the cost of fully dynamic rendering. `'wasm-unsafe-eval'` is allowed for the DotLottie renderer only.
- **Judges' disposal keys** (D-108): only judges enabled at request time get a key; a judge enabled later cannot read a pending
  item until another request. Keys are not revoked after the decision (content already read cannot be un-read).
- **ADMIN creating a case is not on its team** (owner decision, D-108); an ADMIN who needs to read case content must be added
  as a member explicitly, which is deliberate and audited.
- **Frontend role gating is a hand copy of Permissions.java** (`frontend/src/lib/permissions.ts`): a change to one must be made to
  the other. The server stays the source of truth, so a drift shows a button that gets a 403, never a bypass.
- **No status-change or evidence-edit UI exists in the frontend** (PUT /api/evidence/{id}, /status): the audit's "Edit"/"status
  change" buttons were not there to gate. They are API/Swagger-only operations.

## E3. Security review 2 residuals (2026-12-20, branch fix/security-review-2)

- ~~**Case metadata is not scoped**~~ (D-111). **Closed 2026-12-20 by D-116** (retest follow-up 2): a COLLECTOR or
  FORENSIC_ANALYST sees only cases they lead, created or are on the team of. See E4 for what remains.
- **List scope follows the projection** (G3 lag, seconds): a just-registered or just-transferred item can be missing from
  search, the dashboard or the activity feed until the event syncs. Per-item reads check the LEDGER, so they are never stale.
- **A receiver who rejects a transfer keeps sight of the item**, because the F3 key wrapped at initiation is not revoked.
  The key-holder clause is what keeps them in scope. This is existing behaviour; revoking that key is a separate decision.
- **The scope is computed per request** (one UNION query plus one ledger call for pending transfers), with no cache. Fine
  at project scale.
- **Key rotation on member removal is NOT built** (D-114): it needs a chaincode change (file fields are immutable after
  registration, and only COLLECTOR/FORENSIC_ANALYST may update). Removing a member deletes their wrapped keys, so they
  cannot decrypt new reads, but **anything they already downloaded, or any content key they already extracted, cannot be
  revoked by any design.** Rotation would only protect future versions.
- **The integrity sweep sees only items Postgres knows about** (projection ∪ case links, D-112): a ledger record written
  outside the app and never synced is not checked. The chaincode has no list-all query.
- **The projection has no CID columns,** so the sweep's projection comparison covers status, custodian, version, case,
  type and registrant. CIDs are checked against the ledger by the hash verification itself.
- **Sweep alerts dedupe per process:** a restart re-alerts any still-tampered item once. The sweep reads every file in full
  every 6h, which is fine at project scale (interval configurable).
- **Server-held secrets** (C-08, C-10) are unchanged. The Secrets Manager move is proposed, not built
  (docs/THREAT_MODEL.md §5).

## E4. Retest follow-up residuals (2026-12-20, branch fix/retest-followups)

- ~~**PROSECUTOR sees every case record**~~: **closed the same day** (D-116 revised). PROSECUTOR is scoped, so a prosecutor
  can only be put on a case it is not on by ADMIN or by a prosecutor already on that case.
- **Registering evidence takes a typed case number and is not team-checked** (unchanged E3 behaviour): a COLLECTOR or
  FORENSIC_ANALYST can still register into a case they cannot see. The registrant then sees their own item (D-111) but
  not the case.
- **The on-demand sweep's 409 is per instance** (D-117): with a second backend instance, a run requested while the OTHER
  instance sweeps gets 202 and then skips quietly at the advisory lock (logged).
- **The first sweep is 2 minutes after the scheduler starts,** not after an explicit "ready" event. In Spring the two are
  the same moment for practical purposes; health shows UNKNOWN for those 2 minutes.
- **A wrong user id in /dashboard/<id> is corrected on the client,** after the session restores from sessionStorage. The
  server cannot see that session, so the other id stays in Next's inline payload of the first response (never in visible
  text or links). The id never controlled data: every API call is made as the JWT's user.

## E5. Role governance design: accepted limits (2026-12-20, design only, branch design/role-governance)

- **Two judges unavailable at once** (D-124 item 3).
  - With the 3-judge production minimum, the court works with any one judge suspended, revoked or absent.
  - If a second judge is also unavailable, or simply obstructs (every judge-only quorum needs both remaining judges, so
    either can veto), no new judge can be granted. The depletion guard also refuses removing either remaining judge.
  - The court stalls until one returns or is reinstated. Reinstating needs 3 leads or judges, so an obstructing judge
    can veto that too.
  - The same applies to POLICE when two of its 3 senior officers are unavailable.
  - **Alternatives considered:**
    1. **A 4th judge minimum.** Rejected: it only moves the limit to three judges out, and makes the smallest real
       deployment larger still.
    2. **A cross-org emergency rule** (e.g. 4 leads from 3 orgs can grant a judge when fewer than 2 are active).
       Rejected: it lets non-judges create judges, which is the escalation the governance exists to prevent, and an
       "emergency" condition is easy to manufacture by suspending judges.
  - **What we chose:** a documented operational limit. The remedy is organisational (the court appoints cover), not
    technical.
- **Single-org quorums kept by owner decision** (D-123 item 5):
  - POLICE (2 senior officers) can grant a collector;
  - COURT (2 judges) can suspend a non-judge, a temporary measure that needs ≥ 2 orgs to lift or make permanent.
- **The DEMO seed is below the production minimum on purpose** (2 judges, 2 senior police, a single oversight member).
  Judges, seniors and the oversight head cannot be removed in the demo until a successor is added.
