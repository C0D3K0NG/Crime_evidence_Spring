# Handover

> **This file has two parts.** The first, below, is a standing END-OF-PROJECT SUMMARY written when Phase 5
> (K2) closed the last item of the 5-phase build order — read this first, it is the viva prep sheet. The
> second part, further down, is the ORIGINAL SESSION LOG (most-recent-first, 5 lines per entry) kept intact
> as the detailed, chronological record of how each decision and bug actually happened.

---

# DEPLOYMENT READINESS (2026-12-14) - read this first if you are deploying

Audit + fixes + verification for the public Azure VM (real Fabric) + Vercel target. Full detail:
`docs/DEPLOYMENT_READINESS.md` (table, and section 5 ops notes), trace `docs/features/deployment-readiness.md`, evidence
`docs/TEST_CHECKLIST.md` section DR. Rollback tag `pre-deploy-readiness` (local only).

- **Fixed:** a `docker-compose.prod.yml` overlay (real Fabric, no memory-ledger, read-only Fabric mount, `fabric_test` +
  `edge` networks, restart policies, log rotation, 1536m cap, 40 s stop grace). The `BLOCKEVIDENCE_REQUIRE_REAL_LEDGER` guard
  refuses to boot a wrong deployment and names the variable or path. Real client IP in the A6 audit via Tomcat's RemoteIpValve,
  trusting only the proxy at 172.30.0.10. All ports bound to 127.0.0.1. Seed password required (no demo default). Fixed
  uid 10001 + HEALTHCHECK + container-aware heap. `.dockerignore` and a complete `.env.example`. `enroll_users.sh`
  `PG_CONTAINER`. Frontend: build fails without an https API URL, no token in console logs, 401 -> one shared refresh,
  generic login placeholder. Lint logs deleted, progress-report PDF untracked.
- **Verified locally on real Fabric (2026-12-14):** backend in Docker via the prod overlay -> register, verify, custody
  transfer, each write signed by the actor's own certificate (TEST_CHECKLIST DR.8). The Fabric network was rebuilt fresh
  (Docker Desktop had been reset; FABRIC_RUNBOOK 2b), so the pre-December ledger history is gone.
- **Still open:** nothing has run on the VM yet: the same Fabric run on Linux, real internet IPs in the audit log,
  uploads over real TLS, memory headroom next to Fabric. Also the Caddyfile/VM scripts (separate task), the shared
  demo password (A4) and login rate limiting (K4). The PDF stays in public git history (`2678896`).
- **You must set on the server** (`.env`, chmod 600): `DB_PASSWORD`, `BLOCKEVIDENCE_JWT_SECRET`,
  `BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY` (back it up off the VM), `BLOCKEVIDENCE_DEV_SEED_PASSWORD` (>=16 chars),
  `BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS` (the exact https Vercel origin), `FABRIC_HOST_DIR` (tls/, service/, wallet/,
  readable by gid 10001), and `FABRIC_WALLET_PASSPHRASE` only if the wallet is encrypted. On Vercel:
  `NEXT_PUBLIC_API_URL=https://<backend>`. Start with
  `docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build`.

---

# END-OF-PROJECT SUMMARY (as of 2026-09-22, after K2)

## 1. What was built

All 5 phases of FEATURE_LIST.md's own "Suggested build order" table are complete. That order was designed to
cover every P0 feature (24 of them) plus the P1/P2 features needed for a credible, demoable final-year system;
it is **not** the same as all 58 features in FEATURE_LIST.md (see §2 and §3 for what's out of scope).

| Phase | Features | Status | Key commits (tags) |
|---|---|---|---|
| 1 - Foundation | K1, K3, A1, A3, G1, F1, G4 | Done | `c1a4d4b` (`phase1-done`, pushed) |
| 2 - Core evidence | B1-B5, C1-C3, G2 | Done | `9e159b5`/`7b814eb` (`phase2-done`, pushed) |
| 3 - Custody and cases | D1-D3, E1-E3, A2 | Done | `0bde57c` (E3), A2 deployed live, (`phase3-done`, pushed) |
| 4 - Off-chain sync | G3, H1-H4, A6 | Done | `52bc05b` (G3), `92df666` (H1-H4/A6) |
| 5 - Finish | I1, F2-F5, L1-L3, K2 | Done | `9445edf`, `a656a52`, `e361dce`, `d071c4e`, `136920e`, `1e32604`, `50088b2` |

Highlights, briefly, phase by phase:

- **Phase 1** — JWT login + BCrypt (A1), role-checked method security (A3), the `LedgerService` interface that
  every later phase built behind (G1) so the Fabric implementation is swappable in principle, IPFS client (F1)
  and Actuator health (G4), plus the global validation/error-format contract (K1) and profile-based config (K3).
- **Phase 2** — evidence registration with file upload and SHA-256 hashing (B1, B2, C1), versioned updates that
  never overwrite history (B4), archive/dispose replacing DELETE entirely (B5, so **evidence is never deleted**
  in this system — C-02/CLAUDE.md), the `verify` endpoint that re-hashes and compares against the ledger (C2),
  and the real Go chaincode `evidence` (G2) that everything from here on actually writes to.
- **Phase 3** — the status state machine (D1), two-step custody transfer with a pending list for the receiver
  (D2), full custody timeline (D3), case management and officer assignment (E1-E2), evidence linked to a real
  case entity instead of a free string (E3), and A2 — every ledger write is now signed with the calling user's
  own Fabric-CA-issued identity, with the chaincode itself certificate-authoritative about who that is (not a
  role string the backend could lie about).
- **Phase 4** — a ledger event listener that syncs every chaincode write into Postgres idempotently and
  replay-safely (G3), and everything built on top of that sync: search/filter (H1), dashboard analytics (H2),
  an activity feed (H3), notifications including live tamper alerts (H4), and an access audit log that
  distinguishes a normal view from `TOKEN_USED_AFTER_DEACTIVATION` (A6).
- **Phase 5** — envelope encryption: every file gets its own AES-256-GCM content key, wrapped RSA-2048-OAEP
  per authorised user, so a public IPFS CID alone reveals nothing (F2/F3); upload retry on genuine Fabric MVCC
  conflicts (F5); a chain-of-custody PDF report built from ledger data alone, so it needs no content-decryption
  access at all (I1); real unit-test gaps filled rather than padded for a coverage number (L1); Testcontainers
  integration tests against a real Postgres (L2); a one-command Docker Compose demo for backend+Postgres+IPFS
  (L3, Fabric deliberately kept as a documented separate WSL step — see §2); and full, annotation-driven Swagger
  documentation plus a verified-live Postman collection covering every endpoint (K2).

Every phase above was **verified live**, not just unit-tested — against a real Fabric network (except where §2
notes otherwise), real PostgreSQL, and a real IPFS node — with the actual commands and actual output captured
in `docs/TEST_CHECKLIST.md` and one `docs/features/<name>.md` write-up per feature (full list: `docs/features/`,
32 files). 255 automated Java tests pass as of the last commit (`50088b2`).

## 2. Known limitations

These are accepted, documented gaps — not oversights found late. Full detail: `docs/KNOWN_GAPS.md`.

- **Fabric is not containerized (L3).** An owner-requested risk assessment (grounded in reading
  `fabric-samples/test-network/network.sh`'s own 684-line, multi-stage, retry-looped bootstrap, and this
  project's own repeated Fabric CA/wallet fragility) concluded real risk of sinking time into a fragile
  containerized Fabric setup for a final-year-project timeline. Fabric stays WSL-hosted, started separately
  per `docs/FABRIC_RUNBOOK.md`; `docker compose up` alone covers backend+Postgres+IPFS.
- **The `memory-ledger` reference profile has no persistence.** A backend container/process restart loses all
  evidence data under that profile (Postgres-native data — users, cases — survives). It exists for fast local
  development and CI-shaped tests, not as a production ledger; real Fabric has no such limit.
- **The server-held master key (F2/F3, C-10) is a single point of compromise** for every user's content key.
  No HSM or key rotation is in scope. If the master key is exposed, every encrypted file's confidentiality is
  defeated, though the ledger's tamper-evidence (hashes over ciphertext) is unaffected.
- **A2 solves per-user *signing* identity, not key custody.** The backend still holds every user's RSA private
  key (for F2/F3 unwrapping) and Fabric wallet identity; a compromised backend host can still act as any user.
  This was a known, named residual of A2's design from the start, not a regression.
- **Single-instance assumptions**: the G3 ledger-event listener has no clustering/coordination (would race on
  its Postgres checkpoint if ever run more than once); F5's retry covers only `register()`'s `createEvidence`
  call, not `update`/status/transfer/disposal (those need a re-read-rebuild step on conflict, not a blind
  resubmit, which F5 was not scoped to build).
- **Search and audit have narrower coverage than their names suggest**: H1's free-text search matches only the
  *current* version's reason field, not history; A6's audit log covers evidence view/download and
  authentication events, not literally every endpoint; neither `audit_log` nor `notifications` has a retention
  policy.
- **No CI pipeline (L4)** — the 255-test suite and the Postman/Newman collection are both run manually, not on
  every push.
- **A4 (admin user management) and A5 (case-level read restriction) were never built** — they appear in no
  phase of the build order. Users exist only via the dev seeder; a user added once A4 existed would need the
  same Fabric enrollment step (`scripts/fabric/enroll_users.sh`) run for them before their first write.
- **Everything else in FEATURE_LIST.md outside the 5-phase build order is unbuilt by design**, not by omission:
  B6-B8 (bulk register, physical-evidence extra fields, tags/related-evidence), C4-C5 (ledger-side timestamps,
  scheduled integrity sweep), D4-D5 (mandatory-reason validation beyond what's already enforced, explicit
  current-custodian field), E4 (close/reopen cases), I2-I4 (QR labels, shareable verification link, electronic
  records certificate), J1-J3 (dispute flag and reviewer-panel voting), K4-K6 (rate limiting, CORS/HTTPS
  hardening, structured logging), L4 (CI). These are all P1/P2 "should have"/"stretch" items per
  FEATURE_LIST.md's own priority table, explicitly deferred, not silently dropped.

## 3. Future work

FEATURE_LIST.md states this project's own scoping decision up front: *"The report describes Polygon, Chainlink
VRF, a DAO Jury and Web3Auth, while the working prototype runs on Hyperledger Fabric... This list targets
Fabric... Everything sits behind a `LedgerService` interface, so a Polygon implementation with web3j can be
added later without changing the controllers."* That remains exactly true today — **nothing in this codebase
uses Polygon, a DAO, or Web3Auth**; they are report-described, not-yet-built future work, and should be
presented at the viva as such, not implied to exist:

- **Polygon L2 deployment** — a second `LedgerService` implementation (e.g. via web3j) could sit behind the
  same interface G1 already established; no controller, service, or DTO would need to change, since ledger
  calls only ever go through that interface (CLAUDE.md's own hard constraint). Genuinely feasible given the
  architecture, but zero code toward it exists.
  A DAO Jury with token staking and automatic slashing ("Legal Ticket") — J1-J3 sketch a simplified,
  backend-selected-reviewer-panel version of this on Fabric, itself unbuilt; a real DAO/on-chain-vote/slashing
  design was never attempted.
- **Chainlink VRF** for random jury selection — would only make sense once a jury/dispute mechanism (J1-J3)
  exists at all; currently neither exists.
- **Web3Auth hidden wallets** — this project uses BCrypt-hashed passwords plus JWT (A1) and CA-issued Fabric
  certificates (A2) for identity; no wallet-based or social-login auth was attempted.
- Also named in FEATURE_LIST.md's own future-work row, all equally unbuilt: a gasless relayer, Stripe fiat
  subscriptions, and deepfake detection "for the oracle problem" (relevant to a DAO jury verifying real-world
  claims, itself not built).
- Nearer-term, more mundane future work that would matter more for a production deployment than any of the
  above: A4/A5 (§2), an HSM or rotation strategy for the F2/F3 master key, a CI pipeline (L4), and containerizing
  Fabric properly once there's time to do it without risking the demo.

## 4. Where the strongest evidence is, for each P0 claim

Every P0 feature has its own `docs/features/<id>-*.md` write-up (found/scoped/tried/verified, with real command
output) unless noted otherwise below. This table is the fast index into that evidence for viva questions.

| P0 | Claim | Strongest evidence |
|---|---|---|
| A1 | JWT login, BCrypt passwords | `AuthServiceTest`, `JwtServiceTest`; `docs/features/a1-jwt-login.md`; TEST_CHECKLIST P1 |
| A2 | Per-user Fabric identity, not a backend-asserted role | `docs/A2_IDENTITY_DESIGN.md`; DECISIONS D-059/D-062; live chaincode write with per-user signing confirmed via `qscc` creator match, plus a rejected forged-identity attempt, both against real Fabric |
| A3 | RBAC, checked in Spring and the chaincode | `SecurityAndErrorFormatTest`; `Permissions` class SpEL expressions; `docs/features/a3-rbac-scaffolding.md`; chaincode-side `authorise()` (A2) |
| B1 | Register evidence, server-generated ID, metadata to IPFS | `EvidenceServiceTest`/`EvidenceControllerTest`; `docs/features/b1-register-evidence.md`; TEST_CHECKLIST P2 and P2-F (real Fabric) |
| B2 | File upload with size/type limits | `docs/features/b2-file-upload.md`; TEST_CHECKLIST P2 §"B2 upload limits and types" (real 415/400/413 responses, a real 20 MB upload verified end to end) |
| B3 | Retrieve by ID or CID | `EvidenceControllerTest`; `docs/features/b3-retrieve-evidence.md` |
| B4 | Versioned update, never overwritten | `LifecycleServicesTest`; `docs/features/b4-versioned-metadata-update.md` |
| B5 | Archive/dispose replaces delete | `docs/features/b5-archive-dispose.md`; TEST_CHECKLIST P2 disposal-flow sequence (403/409/200 real transitions, JUDGE-only approve); `DELETE` confirmed `405` |
| C1 | SHA-256 hash at upload | `HashingInputStreamTest`; `docs/features/c1-sha256-file-hash.md` |
| C2 | `/verify`, VERIFIED/TAMPERED/NOT_FOUND | `docs/features/c2-verify-endpoint.md`; TEST_CHECKLIST "F1 IPFS outage" and the Phase 2 real-tamper test (deliberate block corruption -> TAMPERED, deleted block -> NOT_FOUND) |
| C3 | Full ledger history with tx IDs | `docs/features/c3-ledger-history.md`; cross-checked independently by I1's PDF report matching `/history` exactly |
| D1 | Status state machine, invalid jumps rejected | `LifecycleServicesTest`; `docs/features/d1-status-state-machine.md` |
| D2 | Two-step custody transfer | `InMemoryLedgerTransferTest`, `Phase3ControllersTest`; `docs/features/d2-custody-transfer.md`; `scripts/live/live_phase3.sh` against real Fabric |
| D3 | Custody timeline with tx IDs | `docs/features/d3-custody-timeline.md`; I1's PDF report (independent cross-check against the same data) |
| E1 | Case management | `CaseServiceTest`; `docs/features/e1-e2-cases-and-officers.md` |
| E3 | Evidence linked to a real case entity | `docs/features/e3-evidence-case-link.md`; `EvidenceService.register` now requires an existing case (enforced, not advisory) |
| F1 | IPFS integration, survives fetch failure | `HttpIpfsClientTest`; `docs/features/f1-ipfs-client.md`; TEST_CHECKLIST "F1 IPFS outage" (ledger info survives, verify returns 503 not NOT_FOUND) |
| G1 | `LedgerService` abstraction | `docs/features/g1-ledger-service.md`; `FabricLedgerServiceTest` + `InMemoryLedgerServiceTest` (two real implementations behind one interface, proving the abstraction actually holds) |
| G2 | Chaincode with role checks and status validation | `docs/features/g2-chaincode.md`; Go test suite (`evidence_test.go`, a fake-ledger harness); deployed and live-verified at each version (v1.1 seq 2 -> v1.2 seq 3 -> v1.3 seq 4) |
| H1 | Search/filter/sort/paginate from Postgres | `SearchServiceTest`; `docs/features/h1-h4-search-dashboard-feed-notifications.md` |
| K1 | Bean Validation + one global error format | `SecurityAndErrorFormatTest`; `docs/features/k1-error-format.md` |
| K2 | OpenAPI/Swagger + Postman collection | `docs/features/k2-api-documentation.md`; DECISIONS D-068; TEST_CHECKLIST P5-K2 (Swagger UI zero console errors live in a browser; `/v3/api-docs` valid OpenAPI 3.1 with 0 missing summaries; 42/42 Postman requests via Newman, 3 consecutive clean runs) |
| K3 | Config/profiles, no secrets in code | `docs/features/k3-configuration-and-secrets.md`; `application.yml` profiles, `.env.example` |
| L1 | Unit tests across services/state-machine/RBAC/hashing | DECISIONS D-065; TEST_CHECKLIST P5-L1; 255 total automated tests, 0 failures, as of the final commit |

Two P0-adjacent notes worth having ready for the viva: **B5's "no delete" claim is a hard constraint, not just a
feature** — `DELETE /api/evidence/{id}` returns `405` for every role, verified explicitly (C-02, CLAUDE.md).
And **C2/I1 together are the strongest demonstration of the encryption design's own soundness**: `/verify` and
the PDF report both operate on ledger/hash data only and were confirmed, live, to produce identical results for
a user with no content-decryption access as for one who has it — proving F2/F3's confidentiality layer doesn't
compromise the tamper-evidence layer it sits on top of.

---

# ORIGINAL SESSION LOG (most recent first)

<!-- 5 lines per entry: date + did / left / broken / watch out for. -->

## 2026-12-22 — FEATURE: encrypted identity backups (IMP-003, on main, D-125, TEST_CHECKLIST BK)
- **Did:** applied only the IMP-003 part of `blockevidence-imp-001-002-003.patch`, as separate revertable commits on `main` (not pushed).
- **Left:** BK.2 and BK.3 with real `age` keys on the server; IMP-001 (retry, ticket reuse, old wallet keys) needs fixes; IMP-002 conflicts with D-118 and needs an owner decision.
- **Broken:** nothing known.
- **Watch out for:** encryption is off until `BACKUP_AGE_RECIPIENTS` is set; losing every private key makes the backups unreadable.

## 2026-12-20 (g) — DESIGN FINAL: role governance (D-118..D-124 ACCEPTED, branch design/role-governance, pushed)
- **Did:** applied D-124 (3 senior police, ordinary analyst and prosecutor at genesis, succession guard, 12-person production minimum); two-judges-out documented in KNOWN_GAPS E5 and THREAT_MODEL §6; §13.5 final run has no failing rows.
- **Left:** Phase 1 (additive chaincode, Go tests for every §13 row), only when the owner says so.
- **Broken:** nothing; docs only.
- **Watch out for:** the guards (rules 15 and 16) make DEMO removals two-step; Phase 2 changes the demo logins (5 new accounts).

## 2026-12-20 (f) — DESIGN: role governance, D-123 ACCEPTED, re-run of the check (D-124 PROPOSED)
- **Did:** applied the §11.2 answers (cross-org GRANT JUDGE, revoke/suspend/designation rules, depletion guard, production minimum of 3 judges and 2 senior police; DEMO below it on purpose); §13.4 re-run.
- **Left:** owner answers §11.3 (D-124: 3 senior police, LAB and PROSECUTION succession, two-judges-out limit); then Phase 1.
- **Broken:** nothing; docs only.
- **Watch out for:** in the DEMO, judges and seniors cannot be suspended until a third is added (the guard); Go tests for every §13 row are owed in Phase 1.

## 2026-12-20 (e) — DESIGN: role governance, owner answers applied (D-118..D-122 ACCEPTED, D-123 PROPOSED)
- **Did:** applied the 11 answers to ROLE_GOVERNANCE_DESIGN.md (orgs, proposers, floor, voiding, DEMO genesis with 11 seed accounts, 2-judge disposal in Phase 5); added the §13 feasibility and self-power check; THREAT_MODEL §6 updated.
- **Left:** owner answers §11.2 (D-123: revoke/suspend/designation rules, production genesis minimum, COURT single-org quorum); then Phase 1.
- **Broken:** nothing; docs only.
- **Watch out for:** production genesis with one lead per org deadlocks (needs 2 judges + 2 senior police); the demo logins change in Phase 2 (5 new accounts).

## 2026-12-20 (d) — DESIGN: role governance, Phase 0 (branch design/role-governance, D-118..D-122)
- **Did:** docs/ROLE_GOVERNANCE_DESIGN.md (quorum config, ledger model, chaincode functions, genesis, enrollment and revocation, suspension and two-judge disposal, vote privacy, 6-phase rollout, viva summary); THREAT_MODEL §6.
- **Left:** owner answers the 11 open questions (§11) and approves D-118..D-122; Phase 1 (additive chaincode) only after that.
- **Broken:** nothing; docs only, all suites still green.
- **Watch out for:** enforcement (Phase 4) is A2's hard cutover again, so it must wait for 0 missing grants; the quorum does not survive a compromised backend (C-08).

## 2026-12-20 (c) — RETEST FOLLOW-UPS (branch fix/retest-followups, D-115..D-117, TEST_CHECKLIST RF)
- **Did:** /dashboard redirects to the user's own dashboard (or /login), and wrong-id URLs are corrected; case records scoped (COLLECTOR/ANALYST: lead, creator or team; 404 + ACCESS_DENIED); first sweep 2 min after start; POST /api/admin/integrity/run (202, 409, ADMIN) plus an ADMIN dashboard card.
- **Left:** owner merges and deploys; RF.6 after deploy. PROSECUTOR is now case-scoped too (owner decision, D-116 revised); case writes are scope-checked.
- **Broken:** nothing known. Nothing pushed or deployed; Fabric and the chaincode untouched.
- **Watch out for:** local `.env` DB_PASSWORD and seed password no longer match the local Postgres container (created with older values); tests are unaffected (Testcontainers).

## 2026-12-20 (b) — SECURITY REVIEW 2 (branch fix/security-review-2, D-111..D-114, TEST_CHECKLIST SR)
- **Did:** A5 case-scoped reads (one EvidenceAccessService, 404 + ACCESS_DENIED, scoped lists/dashboard/activity/notifications), C5 integrity sweep (6h, advisory lock, TAMPER_ALERT, forced re-sync, orphan report, health + GET /api/admin/integrity), Caddy XFF test, THREAT_MODEL.md + Secrets Manager proposal.
- **Left:** owner merges to main and deploys (SR.7 after). Item 3: owner chose to keep key rotation as a documented gap (D-114). Item 5: Secrets Manager deferred, THREAT_MODEL.md §5 is the plan.
- **Broken:** nothing known. Nothing pushed or deployed; Fabric and the chaincode untouched. Local tag `pre-security-review-2` = f77f22c.
- **Watch out for:** a PROSECUTOR/ANALYST off a case team now gets 404 on its items (add them to the team for demos); case metadata itself is still unscoped (KNOWN_GAPS E3).

## 2026-12-20 — FIX: live-audit hardening (branch fix/live-audit-hardening, D-104..D-110, TEST_CHECKLIST LA)
- **Did:** rate limiter (5/min login+refresh per IP, 120/min API per user, 429 + RATE_LIMITED audit), Swagger off unless BLOCKEVIDENCE_API_DOCS_ENABLED, frontend CSP + headers (DotLottie wasm self-hosted), creator/judge content-key access, NO_KEY reason, role-gated buttons, user dropdowns via GET /api/users, toasts; 327 tests green.
- **Left:** owner reviews/commits/pushes, then runs deploy/update.sh on the server and checks Vercel's NEXT_PUBLIC_API_URL; LA.7.1-7.4 after deploy. CSP nonce (drop 'unsafe-inline') is the next hardening step.
- **Broken:** nothing known. Nothing pushed or deployed; Fabric and the chaincode were not touched. Local tag `pre-audit-hardening` = e087b27.
- **Watch out for:** Newman and scripts/live/ now hit the 5/min login limit (wait or raise BLOCKEVIDENCE_RATE_LIMIT_AUTH on a test box). frontend/src/lib/permissions.ts must track Permissions.java by hand.

## 2026-12-14 (m) — DOCS: root README redesign (branch feature/readme-redesign)
- **Did:** new README.md (banner + lifecycle SVGs committed as supplied, 3 Mermaid diagrams, role matrix from policy.go/Permissions.java, API table from the controllers, tiers, production summary, roadmap); RD.1-3.
- **Left:** owner pushes the branch, checks RD.4 on github.com, merges the PR.
- **Broken:** nothing known. Found while reading: `/privacy` says access is checked against "case membership", but reads are any-role (A5 unbuilt); only file decryption is per user. Needs a `fix/` branch.
- **Watch out for:** README claims are sourced in `docs/features/readme-redesign.md`; update both if roles, endpoints or versions change.

## 2026-12-14 (k) — FEATURE: Privacy Policy page, footer links, privacy notice (frontend only), D-103
- **Did:** public `/privacy` (claims sourced from code, `docs/features/privacy-policy.md`), shared SiteHeader/SiteFooter, link on login and dashboard, first-visit notice; tsc/lint/build pass, checked at 390 px and desktop (PP.1-7).
- **Left:** push; Vercel redeploys; owner runs V14 on the live site.
- **Broken:** nothing known.
- **Watch out for:** contact email is `frontend/src/lib/site.ts` `PRIVACY_CONTACT_EMAIL`; if the backend starts collecting/deleting data differently, update the policy text and its date.

## 2026-12-14 (j) — FEATURE: backend on api.blockevidence.me, frontend on the apex (Vercel), D-102
- **Did:** dns-update.sh manages only the backend host and refuses apex/www; Caddy `BLOCKEVIDENCE_LEGACY_HOSTS` for a gap-free switch; vm-setup defaults (api host, CORS apex+www); runbook 5.0-5.5; EC2-L.27-29, R10b/R11/R11b, KNOWN_GAPS F.
- **Left:** owner runs runbook 5.0 (switch), 5.1-5.4 (Vercel, CORS, domains, remove legacy), then V1-V13.
- **Broken:** nothing known; real Cloudflare/Vercel/Let's Encrypt for api. unproven until R10b/R11b.
- **Watch out for:** after `git pull` on the VM, edit .env (host=api) BEFORE any reboot, or dns-update.sh refuses the apex and boot fails; SSH now via api.blockevidence.me.

## 2026-12-14 (i) — BUG fixed: Fabric ports on 0.0.0.0/[::] on EC2 (+ exposure check, fabric-rebind.sh, key name)
- **Did:** daemon.json `default-network-opts` (loopback for user networks), vm-setup/fabric-up checks, health-check "exposure" stage + exposure-test.sh, new fabric-rebind.sh (in-place, same volumes, before/after proof), runbook key file → blockevidence-key.pem; D-101, bug doc, EC2-L.24-26, R6b/R7.
- **Left:** owner runs `fabric-rebind.sh` on the VM (R6b), then step 4 (boot service + Caddy), step 5 (Vercel + CORS), V1-V13.
- **Broken:** nothing known; rebind on the VM itself unproven until R6b passes (locally proven on Docker Desktop, binding proven on Docker 29.10.2 dind).
- **Watch out for:** Docker Desktop ignores host_binding_ipv4 (local exposure is expected); never pre-create fabric_test by hand (Compose rejects it); network.sh hides compose failures.

## 2026-12-14 (h) — BUG fixed: mvnw not executable (EC2 stage 6 build) + fabric-up --resume-from/--check
- **Did:** mvnw + 12 helper scripts → 100755 (mode only), Dockerfile `RUN chmod +x mvnw`; fabric-up.sh `--resume-from 6|7|8` (read-only proof of 1..N-1, then N..8 unchanged) and `--check N`; D-100, bug doc, EC2-L.22/23.
- **Left:** owner pulls on the VM, `--check 5`, then `--resume-from 6` in tmux "be"; then smoke write + backup (FABRIC CHECKPOINT).
- **Broken:** nothing known; stages 6-8 on the VM unproven until the resume passes.
- **Watch out for:** every new script/executable committed from Windows needs `git update-index --chmod=+x` (core.fileMode=false); stage 7 always writes the org1 CA DB (registrar enrollment) — expected.

## 2026-12-14 (g) — BUG fixed: fabric-up preflight false positive on an empty Docker host (found on EC2)
- **Did:** `docker inspect -f … || echo missing` returned "\nmissing" → exact-name helpers in lib.sh used by fabric-up/restart/reset/backup; new deploy/tests/container-detection-test.sh (fake 25/25, real 26/26, empty Docker 29 29/29); bug doc + EC2-L.21.
- **Left:** owner pulls on the VM and re-runs fabric-up.sh in tmux "be"; then smoke write + first backup (FABRIC CHECKPOINT).
- **Broken:** nothing known; fabric-up end to end on the VM is still unproven (R4).
- **Watch out for:** test every refusing check on the host where it must NOT refuse; `wsl.exe -- bash -c '…$VAR…'` expands $VAR in an outer shell (use a script file).

## 2026-12-14 (f) — DNS switched from DuckDNS to blockevidence.me on Cloudflare (D-099)
- **Did:** `deploy/dns-update.sh` (Cloudflare API, A record, DNS only, TTL 60, IMDSv2) replaces duckdns-update.sh; vm-setup/boot/unit/.env.example/runbook/checklists updated; EC2-L.18/19 pass (10 fake-API cases, shellcheck, unit, Caddy).
- **Left:** owner pushes, then runs the runbook on EC2 (R1-R6 = Fabric checkpoint) with the real token and Zone ID; R3 proves the real API call.
- **Broken:** nothing known; the real Cloudflare token/zone and the LE certificate for blockevidence.me are untested until EC2.
- **Watch out for:** token expires Dec 2027 and the domain's (paid) renewal is due ~Dec 2027; exactly one A record for the apex, no AAAA; DuckDNS mentions left in the docs are history, marked superseded.

## 2026-12-14 (e) — EC2 kit Phase C: KNOWN_GAPS F, tickable EC2 checklist, cost note
- **Did:** KNOWN_GAPS section F (EC2-unverified items, each linked to its closing check); TEST_CHECKLIST "EC2 — run on the instance" (R1-R13, V1-V13); runbook section 9 (costs, Free plan end 9 June 2027).
- **Left:** the owner runs `git push -u origin main`, then the runbook on EC2, ticking R/V rows with pasted output; close KNOWN_GAPS F rows as they pass.
- **Broken:** nothing known; the whole kit is unproven on EC2 until R4/R5 pass.
- **Watch out for:** leaving the instance running 24/7 (~$75-80/month) can use up the credits and close the account early; download a `--full` backup before mid-May 2027.

## 2026-12-14 (d) — EC2 kit: m7i-flex.large, CA password decision, Phase B (Vercel + live smoke test)
- **Did:** switched to m7i-flex.large (D-096); `adminpw` kept as an accepted risk (D-097, KNOWN_GAPS B); runbook section 5 (Vercel, CORS, smoke test V1-V13, D-098); EC2-L.16/17 pass.
- **Left:** Phase C (KNOWN_GAPS EC2 items, TEST_CHECKLIST "EC2 — run on the instance" with V1-V13, cost note); the owner pushes and runs the runbook.
- **Broken:** nothing known; V1-V11 and the real client IP in the audit log are unverified until the live run.
- **Watch out for:** CORS takes the exact production origin only (no trailing slash; preview URLs are refused by design); a changed `NEXT_PUBLIC_API_URL` needs a Vercel redeploy.

## 2026-12-14 (c) — EC2 deployment kit, Phase A (deploy/ scripts + runbook), local rehearsal
- **Did:** `deploy/` (13 scripts, systemd unit, Caddyfile, README runbook), Caddy in the prod overlay, D-090..D-095; rehearsed locally (TEST_CHECKLIST EC2-L, all pass after 1 real bug fix).
- **Left:** owner review of Phase A; Phase B (Vercel + live smoke test), Phase C (KNOWN_GAPS, "run on EC2" checklist, cost note); push so the VM can clone `deploy/`.
- **Broken:** nothing known. Unverified until EC2: fabric-up end to end, systemd boot, IMDS/DuckDNS, Let's Encrypt, swap, 8 GiB headroom, restore.
- **Watch out for:** (superseded by (d): m7i-flex.large is now the choice); never `docker system/container/volume prune` on the VM; C: drive here is 99% full (Docker Desktop's disk lives there).

## 2026-12-14 (b) — Real Fabric write via the containerised backend; PDF removed from git history
- **Did:** rebuilt Fabric (Docker Desktop had been reset), ran the prod-overlay backend in Docker -> register/verify/custody transfer on real Fabric (DR.8); `filter-repo` removed the progress-report PDF from all 53 commits (DR.9).
- **Left:** owner reviews, then force-pushes `main` + the one changed remote tag `frontend-integration-done` (exact commands in TEST_CHECKLIST DR.9); the VM rehearsal.
- **Broken:** nothing. 296 tests 0 failures. Pre-December ledger history is gone (fresh channel, `evidence` v1.3 seq 1).
- **Watch out for:** every SHA changed (`pre-deploy-readiness` is now `448b7ee`); other clones must re-clone, not pull. Backups are in `E:\BlockEvidence-git-backup-2026-12-14`.

## 2026-12-14 — Deployment readiness: audit, 14 fix commits, verification
- **Did:** audited for a public VM (DEPLOYMENT_READINESS.md), then fixed every approved item one commit at a time: prod overlay, real-ledger guard, RemoteIpValve, port binds, Dockerfile, frontend hardening + 401 refresh.
- **Left:** the VM task itself (Caddyfile, provisioning, a Fabric rehearsal on Linux), then the open checks in the DEPLOYMENT READINESS section above.
- **Broken:** nothing known. 296 tests 0 failures (1 POSIX-only skip, which passes in WSL). The Fabric network was down locally, so no real Fabric write was re-run this session.
- **Watch out for:** base `docker compose up` now REQUIRES `BLOCKEVIDENCE_DEV_SEED_PASSWORD`; never put an empty `VAR=` for a deployment-only variable in a sourced `.env`; edge subnet 172.30.0.0/24 must be free on the VM.

## 2026-09-24 — Fabric env bugs: literal quotes in `.env` + ephemeral wallet dir; switched backend to WSL
- **Did:** fixed two real bugs (D-082/D-083, `docs/bugs/fabric-env-wsl-paths.md`): `.env`'s Windows-UNC
  `FABRIC_*_PATH` values were losing their quotes on the Windows-side loader (`InvalidPathException`) and
  `FABRIC_WALLET_DIR` pointed at a session-scratchpad dir that doesn't survive between sessions. Switched
  backend execution to WSL (user-confirmed), rewrote `.env` as plain POSIX paths, created a durable
  `/home/debop/blockevidence-wallet`, and fixed a second latent bug found along the way: `enroll_users.sh`
  couldn't recover when the CA still remembered dev users as registered but the local wallet was gone
  (D-084) - added an `identity modify` fallback, same shape as the registrar's own D-060/D-061 recovery.
- **Left:** README/TESTING_GUIDE updated to say "run the backend from WSL" going forward; not yet updated:
  any IntelliJ run configuration docs/screenshots that might still show a Windows-native setup.
- **Broken:** nothing known; verified live end-to-end (see below).
- **Watch out for:** `wsl.exe -d Ubuntu -- bash -c '...'` invoked from this Windows host's Git-Bash-backed
  tool chain silently breaks inline `$(...)` command substitution and drops `MSYS_NO_PATHCONV`-sensitive
  paths - always write Fabric/WSL shell logic to a script file and invoke that file, never inline it.
- **Verified:** `Started BlockEvidenceApplication` + `Connected to Fabric peer localhost:7051 (... service
  identity)` in the startup log, `/actuator/health` showing real `ledger`/`eventSync`/`wallet` detail (not
  `memory-ledger`, not DOWN), and `POST /api/evidence` returning real `201` with genuine IPFS CIDs/hashes.

## 2026-09-22 — Session 8 (Phase 5 built straight through: F4, F2/F3, F5, I1, L1-L3, K2 — ALL FIVE PHASES NOW COMPLETE)
- **Did:** audited F4 (no C-06 violation; one accepted residual - free-text reason/note fields could carry
  personal data, undocumented before, D-058). Designed F2/F3 (docs/F2_F3_ENVELOPE_ENCRYPTION_DESIGN.md, approved
  with C-10 added first) and built it: `crypto/` package (AES-256-GCM content keys, RSA-2048 per-user wrapping,
  Flyway V6), ledger hashes now cover ciphertext so `VerificationService` needed zero changes, new `/file`
  download endpoint, `addMember`/`removeMember` re-wrap/revoke, transfer-receiver auto-wrap in `EventProcessor`.
  Live-verified end to end against real Postgres+IPFS (encrypt-on-register, decrypt-for-authorised, 403 for
  others, add/remove-member access changes, download round-trip, tamper detection) first against
  `memory-ledger`, then - after the owner approved reissuing the lost Fabric CA registrar secret and the dev
  users' wallet secrets (D-060/D-061, same "identity modify" recovery pattern `bootstrap_registrar.sh` already
  documents, no new access created) - against REAL Fabric: a real chaincode write and the custody-transfer-
  receiver auto-wrap off G3's real event stream both confirmed (D-062). **All of F2/F3 verified against real
  Fabric, real PostgreSQL and real IPFS.** Then built F5 (owner-approved deviations: a plain Java retry loop
  instead of the spring-retry dependency, and scoped to `register()`'s `createEvidence` only - `update`/status/
  transfer/disposal are NOT retried, since a genuine MVCC conflict there needs a re-read-rebuild step F5 didn't
  ask for, not a blind resubmit; D-063). Then built I1 (chain-of-custody PDF, owner design point confirmed
  first: `ReportService` depends ONLY on `LedgerService`/`VerificationService`, architecturally incapable of
  needing decrypted content - new dependency OpenPDF 2.2.2, not iText, D-064); found and fixed a real layout bug
  (long tx-ids/actor UUIDs wrapping mid-string in a cramped table, caught by reading the generated PDF back with
  `PdfTextExtractor` in a unit test) before the live run. Then L1: surveyed every untested main class, filled 3
  genuine pure-logic gaps (`SearchService` sort allow-list, `DashboardService`'s 3 JDBC row-shape branches,
  `ActivityService`'s caseId/page-size branching, D-065) - deliberately did NOT add Criteria-API-mocking tests
  for `EvidenceProjectionSpecifications`/`AuditSpecifications` (that needs a real database to mean anything,
  which is what L2 is for) or more `VerificationService.overall()` coverage (already strong via
  `EvidenceServiceTest`). Then did the owner-requested Fabric-in-Compose risk assessment BEFORE writing any
  Compose code: grounded in `network.sh`'s own 684-line, multi-stage, retry-looped bootstrap plus this session's
  A2 CA/wallet fragility, concluded real risk; owner approved the fallback. Built L2 (Testcontainers Postgres,
  mocked Fabric/IPFS via the already-existing `memory-ledger`/`FakeIpfsClient` - rejected WireMock, redundant
  with `HttpIpfsClientTest`'s existing JDK-`HttpServer` coverage, D-066) and L3 (`Dockerfile` +
  `docker-compose.yml` for backend+Postgres+IPFS, Fabric left a documented separate WSL step, D-067) together.
  Verified L3 with a genuine cold start (`docker compose down -v` then `up --build`, 3m31s, all containers
  healthy, register/encrypt/verify all worked inside the containers) and found, live, a real limit: a backend
  container restart loses all `memory-ledger` evidence data (Postgres data survives) - documented in the compose
  file itself. Finally built K2: springdoc-openapi 2.8.6, real (not stub) `@Operation`/`@Tag` annotations
  documenting F2/F3 encryption, the two-step transfer, disposal approval, and verify/report's no-content-key
  property; rebuilt the Postman collection from scratch to cover every live endpoint across all 5 phases (42
  requests); found and fixed 5 real bugs by actually running it via Newman (D-068). Verified live: Swagger UI in
  a real browser (zero console errors), `/v3/api-docs` valid with 0 missing summaries, 3 clean Newman runs
  (42/42, 0 failed, 20/20 assertions). 255 Java tests total, full regression re-run clean immediately before the
  K2 commit. Committed: `9445edf` (F4+F2/F3), `a656a52` (F2/F3 real-Fabric docs), `e361dce` (F5), `d071c4e`
  (I1), `136920e` (L1), `1e32604` (L2/L3), `50088b2` (K2). **This closes Phase 5 and the full 5-phase build
  order - see the END-OF-PROJECT SUMMARY at the top of this file.**
- **Left:** nothing in the 5-phase build order. Out-of-scope future work (A4/A5, L4/CI, Fabric-in-Compose,
  master-key HSM/rotation, Polygon/DAO/Web3Auth) is listed in the END-OF-PROJECT SUMMARY §2-§3, not "left" in
  the sense of blocking anything - it was never in scope for this build order.
- **Fixed mid-session, not a standing issue:** the first real-Fabric F2/F3 attempt 500'd with
  `AEADBadTagException` - a fresh random master key had been generated for that run, but the collector's RSA
  private key was already persisted in Postgres under the EARLIER run's master key; fixed by reusing the same
  key (it must stay stable across restarts against the same database, exactly like the JWT secret should not
  for auth but the master key must for already-encrypted data).
- **Watch out:** dev users' login passwords were reset via direct SQL to a new value during this session (the
  original seed password was unknown/lost the same way the wallet was); their Fabric CA `maxenrollments` is now
  `-1` (unlimited), a deliberate deviation from A2's original `1` (D-061). The scratch wallet/env files and the
  filled-in Postman environment (real `devSeedPassword`) used for live verification are in this session's
  scratchpad only, never committed - the repo's `postman/BlockEvidence.postman_environment.json` keeps a
  `REPLACE_ME` placeholder.
- **Next session start:** no outstanding blocker. If extending this project further, read the END-OF-PROJECT
  SUMMARY §2-§3 first for what's deliberately out of scope and why, before assuming something is a bug.

> **Date correction (2026-09-22, local IST):** sessions 3 and 4 were first dated 2026-09-23/24 and 2026-09-25 in several docs, dates I inferred without reading a clock. The machine clock and every log/ledger timestamp show all of this work happened on the night of 2026-09-21 (UTC) / 2026-09-22 (IST). All doc dates were corrected to 2026-09-22; the UTC timestamps inside logs and on the ledger were never touched.

## 2026-09-22 — Session 7 (Phase 4 complete: G3, H1-H4, A6 all built and verified live)
- **Did:** designed G3's consistency model (docs/G3_SYNC_DESIGN.md, approved, then extended with an explicit reconnect/backoff strategy per the owner's follow-up) and built it: `evidence_activity`/`evidence_projection`/`ledger_sync_checkpoint` (Flyway V4), idempotent (UNIQUE tx_id) and replay-safe (Postgres-backed checkpoint, empty = replay from block 0), two retry tiers with a new `eventSync` health signal; committed separately (52bc05b) after live-verifying a first-run backfill (164/90 rows), a live write, and - the owner's required check - two writes made directly to the chaincode while the whole app was stopped, both caught up with zero duplicates on restart. Then built H1 (search), H2 (dashboard), H3 (activity feed), H4 (notifications, incl. a live tamper alert), and A6 (audit log) straight through per the design's section 11, all reading only from G3's schema; A6 specifically verified the owner's required scenario - a real user deactivated mid-session while their access token stayed valid produced a distinct `TOKEN_USED_AFTER_DEACTIVATION` audit row, not an ordinary VIEW, shown in the running system. 208 Java tests total.
- **Left:** this whole session's work (G3 + H1-H4/A6) is committed locally but UNPUSHED (two commits: 52bc05b G3, and one more for H1-H4/A6 - see `git log`); Phase 5 (I1, F2-F5, L1-L3, K2) has not been started, per the owner's "stop and show before Phase 5" instruction.
- **Broken:** nothing known. KNOWN GAPS unchanged from Session 6 (single-org endorsement/orderer outage/peer failover/load, owner-deferred; A2 residuals) plus new Phase 4 ones: single event-sync-listener instance only, one GetHistory read per event, H1 free-text search matches only the CURRENT reason (not history), A6 covers evidence view/download only (not every endpoint) and has no X-Forwarded-For handling, `audit_log`/`notifications` have no retention policy, H4 email is out of scope.
- **Watch out:** there is still no A4 (admin user management) endpoint - the A6 deactivation check used a direct SQL `UPDATE users SET enabled=false`, which is fine for verification but means a real deploy has no way to deactivate a user through the API yet; G3's listener and its health indicator (`eventSync`) are `!memory-ledger`-scoped, same as A2's wallet - they do not exist under the reference-ledger profile.
- **Next session start:** read `docs/G3_SYNC_DESIGN.md` section 8 (what G3 does not solve) and `docs/KNOWN_GAPS.md` before Phase 5; revive Fabric per FABRIC_RUNBOOK section 2, re-run `scripts/live/live_phase2.sh` as a smoke test (same wallet env vars as Session 6).

## 2026-09-22 — Session 6 (Phase 3 fully closed: pushed phase3-done, built E3, designed AND deployed A2)
- **Did:** pushed `phase3-done` (202ba64) to origin; built E3 (Option B, owner's choice: `case_evidence` link table, `EvidenceService.register` now requires an existing case, unconditional) and committed it separately (0bde57c); built and deployed A2 (owner-approved A2-Q1..Q8): chaincode `authorise()` now certificate-authoritative (`evidence` v1.3 seq 4, deployed only after enrolling all 6 dev users, per the new mandatory ordered step in `docs/FABRIC_RUNBOOK.md` section 8), `FabricLedgerService` signs writes with the actor's own wallet identity (`IdentityStore`/`FileWalletIdentityStore`), reads unchanged; operator scripts `scripts/fabric/{bootstrap_registrar,enroll_users}.sh`; C-08 reworded (not "closed", per A2-Q7's exact text) in CONSTRAINTS.md. Verified live at every stage: pre-cutover per-user signing (qscc creator match), the peer-CLI identity-forgery checks (User1/mismatched-cert refusals), and the whole Phase 2 checklist unchanged post-cutover. 183 Java + 36 Go tests. Two bugs found live and fixed: SunEC-vs-BC EC key encoding in tests, and BouncyCastle needing provider registration (not just classpath presence) to decrypt wallet keys.
- **Left:** E3 and A2 work is UNCOMMITTED (revert point: tag `phase3-done`, already pushed); owner should review and say whether to commit/tag/push (e.g. `phase4-ready`) before Phase 4 starts, per the "stop and show" instruction for this stage.
- **Broken:** Nothing known. **KNOWN GAPS unchanged from Session 5 (single-org endorsement failure, orderer outage, peer failover, load — owner-deferred) plus new A2 residuals: backend still custodies user keys (compromised-host risk not solved by A2, by design), no peer-side certificate revocation, registrar credential exists offline, no user-lookup endpoint, status not custodian-only, E3's off-chain link write is not transactional with the ledger write.**
- **Watch out:** the A2 chaincode cutover cannot be undone once deployed (`docs/ROLLBACK.md` top section, written BEFORE the deploy as required); a 7th user (once A4 exists) MUST be enrolled (`scripts/fabric/enroll_users.sh`) before their first write or they get 403 LEDGER_IDENTITY_MISSING; inline multi-statement `wsl -d Ubuntu -- bash -c '...; ...'` invocations unreliably lose exported variables between statements in this environment — always write Fabric CLI logic to a script FILE and invoke that file, never inline it (this cost real time twice this session).
- **Next session start:** read `docs/A2_IDENTITY_DESIGN.md` §4 residuals and `docs/KNOWN_GAPS.md` before Phase 4; revive Fabric per FABRIC_RUNBOOK section 2, re-run `scripts/live/live_phase2.sh` as a smoke test (wallet env vars: `FABRIC_WALLET_DIR`, `FABRIC_WALLET_PASSPHRASE`).

## 2026-09-22 — Session 5 (Phase 3 built and verified: D1-D3, E1-E2; E3 and A2 held for the owner)
- **Did:** chaincode v1.2 seq 3 (two-step custody: initiate/accept/reject/cancel, pending list; 33 Go tests); status state machine, custody timeline, cases and case officers on the Spring side (171 Java tests); all verified live Spring -> real Fabric + real PostgreSQL (`scripts/live/live_phase3.sh`), the whole Phase 2 checklist re-run through Fabric on v1.2 (identical except ledger timestamps); A2 identity/enrollment DESIGN written after a spike against the real CA (`docs/A2_IDENTITY_DESIGN.md`), NOT implemented. Bugs found live and fixed: case lead change 500 (unique key vs Hibernate flush order), Java null `transfer` on old records.
- **Left:** OWNER must (1) answer A2-Q1..Q8 before any A2 code (it changes how every write is authenticated; B1-B5 untouched so far), (2) choose E3 option A (chaincode index) or B (Spring link table), it touches Phase 2, (3) review Phase 3 and say whether to commit/tag it (`phase3-done`). Phase 3 work is UNCOMMITTED (revert point: tag `phase2-done`).
- **Broken:** Nothing known. **KNOWN GAPS still explicitly untested/unbuilt by owner decision (docs/KNOWN_GAPS.md): single-org endorsement failure, orderer outage, peer failover, load;** plus C-08 (role trusted from the backend until A2), no user-lookup endpoint, status not custodian-only, no case-level read access, E3.
- **Watch out:** chaincode changes need a NEW version and sequence (`VER=1.x SEQ=n bash chaincode/scripts/deploy_cc.sh`; forgetting them installs a stray package); mocked repositories hid a real DB bug, use the live scripts; Fabric toolchain is in WSL (FABRIC_RUNBOOK); Kubo stays `--offline` (C-09).
- **Next session start:** read A2_IDENTITY_DESIGN.md and the owner's answers; revive Fabric per FABRIC_RUNBOOK section 2; run `scripts/live/live_phase3.sh` then `live_phase2.sh` as smoke tests.

## 2026-09-22 — Session 4 (chaincode G2 + real FabricLedgerService built and verified on Fabric; STOP before Phase 3)
- **Did:** C-08/C-09 added; Phase 2 Spring side committed (`9e159b5`, tag `phase2-spring-done`; pushed 2026-09-22 with `phase2-done`); Go chaincode `evidence` (22 tests) deployed as v1.1 seq 2 on the REVIVED network; real `FabricLedgerService`; 130 Java tests; the whole Phase 2 checklist re-run through real Fabric (identical to the reference run) plus Fabric-only checks (real txIds, MVCC race, peer outage, restart persistence); runbook and scripts saved in the repo.
- **Left:** Owner review of the chaincode stage; then Phase 3 (D1-D3 status machine + two-step custody, E1-E3 cases, A2 per-user Fabric identities which closes C-08). **Update: committed as `7b814eb`, tag `phase2-done`, pushed to origin.**
- **Broken:** Nothing known. **KNOWN GAPS, explicitly left as-is by owner decision (full list: docs/KNOWN_GAPS.md, do NOT drop):** (1) single-org endorsement failure UNTESTED; (2) orderer outage UNTESTED; (3) peer failover NOT BUILT (one peer connection, observed 503 + self-recovery); (4) load / concurrent-upload capacity UNTESTED; plus C-08 (chaincode trusts the backend-supplied role, A2 in Phase 3), public-IPFS exposure (C-09), permanent ledger test data (block 48 -> 93).
- **Watch out:** the Fabric toolchain lives in WSL (`/home/debop/crime-evidence-mgmt`), not on `E:`; read docs/FABRIC_RUNBOOK.md first (Git Bash path rewriting, WSL log redirection, `--waitForEvent`, contract-schema `optional` tags); a committed chaincode definition cannot be edited (new VER + higher SEQ); default Kubo is public (C-09, keep `--offline`); all Fabric containers are stopped now.
- **Next session start:** revive with the commands in FABRIC_RUNBOOK section 2, set the FABRIC_* env paths, run `scripts/live/live_phase2.sh` as a smoke test.

## 2026-09-22 — Session 3 (Phase 2 Spring side built; STOPPED before implementing the chaincode)
- **Did:** Phase 2 Spring side for B1-B5, C1-C3: final LedgerService/IpfsClient (DECISIONS D-016), real IPFS client, EvidenceService/VerificationService/controller, in-memory reference ledger (profile `memory-ledger`); 117 tests green; live run vs real Postgres + real offline Kubo incl. deliberate block corruption -> TAMPERED and deleted block -> NOT_FOUND; 9 feature docs; `docs/CHAINCODE_DESIGN.md` (G2) written for approval.
- **Left:** OWNER must answer CHAINCODE_DESIGN.md section 9 (G1-G7: chaincode `evidence` in Go, role table, dependencies `fabric-gateway`+`grpc-netty-shaded`, revive network). Then: implement chaincode + Go tests, `FabricLedgerService`, bring the Fabric network up, re-run TEST_CHECKLIST P2 through Fabric. Phase 2 work is UNCOMMITTED (revert point: tag `phase1-done`).
- **Broken:** Nothing known, but nothing evidence-related runs on Fabric: the default profile answers evidence calls with 501. All Phase 2 live results are against the in-memory ledger, labelled as such.
- **Watch out:** default Kubo joins PUBLIC IPFS (D-020), dev container must use `daemon --offline`; fabric-samples copies here have no `network.sh` and the old network is 4 months stopped; permission matrix D-019 is a proposal; verify is opt-in on GET (D-022); Git Bash mangles `/data/...` docker args (`MSYS_NO_PATHCONV=1`); long shell heredocs sometimes fail to parse, write files with the Write tool.
- **Next session start:** read CHAINCODE_DESIGN.md first; `docker start be-postgres`; recreate `be-ipfs` with `--offline` if it was removed; env secrets per TEST_CHECKLIST section 0.

## 2026-09-22 — Session 2 (Phase 1 built and verified; STOP before Phase 2)
- **Did:** git init + tag `baseline-docs`; CONSTRAINTS seeded (C-01..C-07); project generated (Maven, Boot 4.1.1, Java 21); Phase 1 built: K1, K3, A1, A3, G1 stub, F1 stub, G4; 53 tests green; live run vs real Postgres 16 + Kubo passed (TEST_CHECKLIST.md).
- **Left:** Owner review of Phase 1, then Phase 2 (B1-B5, C1-C3, G2). Phase 1 was NOT committed at the end of that session; **update: it is now committed (`c1a4d4b`), tagged `phase1-done` and pushed to origin.**
- **Broken:** Nothing known. Gaps: no real-DB automated test (Testcontainers, L2); no purge of old refresh tokens; access token outlives deactivation by up to 15 min.
- **Watch out:** Boot 4 (not 3.5): starters/packages renamed, Jackson 3 vs jjwt's Jackson 2; JVM tz pinned to UTC in main(); local Postgres owns port 5432 so dev DB is container on 5433; env secrets required (see TEST_CHECKLIST 0).
- **Next session start:** `docker start be-postgres be-ipfs`; existing stopped Fabric prototype containers (peer0.org1, orderer, CAs, chaincode `basic`) can back Phase 2's FabricLedgerService; `LedgerService`/`IpfsClient` signatures are provisional and expected to change.

## 2026-09-21 — Session 1 (setup, Phase 1 design only)
- **Did:** Created CLAUDE.md, docs/ skeleton, FEATURE_LIST.md (generated from the PDF; counts verified 58 = 24 P0 + 22 P1 + 12 P2), ARCHITECTURE.md draft, DECISIONS D-001/D-002.
- **Left:** Answer Q1–Q8 at the bottom of ARCHITECTURE.md, approve dependencies (§7), then build Phase 1 (K1, K3, A1, A3, G1, F1, G4); no code written yet.
- **Broken:** Nothing built yet. Project is not a git repo (ROLLBACK.md has no revert target); Maven/Gradle not on PATH, so the project needs generating (start.spring.io or IntelliJ) first.
- **Watch out:** A4 and A5 appear in no build phase yet Phase 1 needs users (Q5); CONSTRAINTS.md is still empty, so propose seed entries from the CLAUDE.md hard constraints.
