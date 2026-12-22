# Flow

How execution travels through the code. Update whenever a call path is added or changed; mark the part
being modified with **[MODIFYING]**.

**2026-12-14 (deployment readiness):** added section 0 (startup guard) and the RemoteIpValve step in section 1 /
the A6 IP note in section 20. Frontend-side, `frontend/src/lib/api.ts` now retries a 401 once after a single shared
`POST /api/auth/refresh` (section 3's rotation is why it must be shared). Nothing is marked [MODIFYING].

**Status 2026-09-22:** Phase 1 paths (sections 1-5) and Phase 2 paths (sections 7-11) are implemented and verified live,
the Phase 2 paths now against the **real Fabric ledger** (section 12) as well as the in-memory reference ledger. Nothing is
marked [MODIFYING]. Phase 3 has not been started.

Package prefix `com.blockevidence.backend` is omitted. Feature IDs refer to `docs/FEATURE_LIST.md`.

**2026-12-14 (EC2 deployment kit; DNS switched to Cloudflare/blockevidence.me, D-099):** added section 0b, the VM's boot, shutdown and operator paths (`deploy/`). No
application call path changed. **[MODIFYING]** section 0b until the kit has run on EC2.

## 0b. The EC2 VM: boot, shutdown and operator paths (deploy/, added 2026-12-14) [MODIFYING]

```
instance start ─ systemd ─ blockevidence.service (Type=oneshot, no Restart=) ─ ExecStart: deploy/boot.sh
 ├─ 1 dns-update.sh --wait-dns     : IMDSv2 token -> public-ipv4 -> Cloudflare API (token via curl stdin):
 │                                    GET A + AAAA for the host -> 0 records: POST / 1: PUT if ip/proxied/ttl differ /
 │                                    2+: FAIL (never deletes) -> check the result is ip, proxied=false
 │                                    -> 1.1.1.1 NS = ns.cloudflare.com? -> wait for 1.1.1.1 + 8.8.8.8 to answer the
 │                                    new IP (timeouts = warnings)
 ├─ 2 fabric-restart.sh            : all 6 containers + 3 ledger volumes must exist, else FAIL (never creates)
 │                                    docker start CAs -> /cainfo answers -> orderer -> peers
 │                                    -> peer channel getinfo (peer) + fetch config (orderer) + querycommitted
 ├─ 3 docker compose -p blockevidence -f docker-compose.yml -f docker-compose.prod.yml up -d
 │      postgres, ipfs, backend (startup guard, section 0) on default+fabric_test+edge, caddy 172.30.0.10 on edge
 └─ 4 health-check.sh --wait 300 --restart-backend-once --public
        container HEALTHCHECK -> ADMIN login (seed password via stdin) -> /actuator/health: ledger, wallet,
        eventSync UP (else ONE backend restart) -> https://blockevidence.me/actuator/health through Caddy
 a failed step is recorded, the next steps still run; boot.sh exits 1 at the end -> unit "failed" (no retry loop)

instance stop ─ systemd ─ ExecStop: deploy/stop-all.sh
 └─ compose stop caddy backend (40 s grace) -> docker stop peers -> orderer -> CAs -> dev-peer* -> compose stop postgres ipfs

request ─ internet :443 ─ caddy (TLS, sets X-Forwarded-For) ─ edge ─ backend:8080 ─ RemoteIpValve trusts only
          172.30.0.10 (section 1) ─ ... ─ FabricLedgerService ─ fabric_test ─ peer0.org1.example.com:7051

public names (D-102): browser -> https://blockevidence.me (Vercel, static Next.js) -> XHR https://api.blockevidence.me
  -> Caddy (172.30.0.10) -> backend:8080. dns-update.sh writes only api.'s A record; apex/www point at Vercel (by hand).
public pages (D-103): / and /privacy share components/site/SiteHeader + SiteFooter; /privacy is static, makes no API
  call. app/layout.tsx mounts PrivacyNotice (localStorage flag only, no network). [modified 2026-12-14]
operator (sudo, over SSH to api.blockevidence.me): vm-setup.sh (once; daemon.json default-network-opts -> loopback bindings) ->
  [fabric-rebind.sh, once, only for a network created before that: restart -> evidence -> backup -> stop -> daemon ->
  rm containers + fabric_test -> network.sh up + CAs (same volumes) -> fabric-restart -> app -> compare] ->
  fabric-up.sh [--resume-from 6|7|8: verify_through N-1 (log reached N +
  live state of stages 1..N-1, read-only) then stages N..8 only; --check N: verify_through N, exit] (once: network.sh up createChannel -ca -> CA override
  if needed -> deploy_cc.sh evidence 1.3 seq 1 -> bootstrap_registrar.sh -> copy tls/service into /opt/blockevidence/
  fabric -> compose up postgres ipfs backend -> users seeded -> enroll_users.sh -> ADMIN health) -> smoke-ledger-write.sh
  -> backup-identities.sh (BACKUP_AGE_RECIPIENTS set: tar | age -> .tar.age, D-125); later update.sh / chaincode-upgrade.sh (deploy_cc.sh with VER/SEQ+1) / reset-all.sh
  (full backup -> compose down + delete postgres/ipfs volumes -> network.sh down -> fabric-up.sh)
```
```
browser ─ https://<project>.vercel.app (static Next.js, NEXT_PUBLIC_API_URL inlined at build) ─ JS calls
          https://blockevidence.me/api/... directly: CORS preflight (OPTIONS) -> SecurityConfig CorsConfiguration
          allows exactly BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS (else 403) -> the request path above; tokens live in the
          tab's sessionStorage (no cookies, so no SameSite/third-party-cookie issue across the two sites)
```
Every Fabric CLI call from the scripts goes through `chaincode/scripts/fab_env.sh` as Org1's admin on the host
(localhost ports, bound to 127.0.0.1 by the VM's Docker daemon); the application itself still reaches Fabric only
through `LedgerService` (C-01).

## 0. Startup: the deployment guard (DEPLOYMENT_READINESS D-05, added 2026-12-14)

```
BlockEvidenceApplication.main -> SpringApplication.run
 └─ ApplicationEnvironmentPreparedEvent (before ANY bean: no datasource, Flyway, Fabric gateway yet)
     ├─ EnvironmentPostProcessorApplicationListener  (Boot: loads application*.yml, resolves active profiles)
     └─ config/RealLedgerGuard  (META-INF/spring.factories, Ordered.LOWEST_PRECEDENCE = after the above)
          ├─ blockevidence.require-real-ledger (BLOCKEVIDENCE_REQUIRE_REAL_LEDGER) false/unset → return, nothing checked
          └─ true → problems(env): memory-ledger active? dev missing? FABRIC_TLS_CERT_PATH / FABRIC_CERT_PATH /
                    FABRIC_KEY_PATH / FABRIC_WALLET_DIR unset, missing, unreadable or wrong shape? CORS origin not
                    https? seed password <16 or unset? DB_PASSWORD unset?
               ├─ none → startup continues exactly as without the guard
               └─ any  → log.error(list) + IllegalStateException → run() fails, JVM exits 1 (container restarts,
                         never serves); every problem names its variable or path, never a secret value
```
Only `docker-compose.prod.yml` sets the flag. Local dev, memory-ledger and every test leave it unset.

## 1. Every request: the filter chain (A1, A3, K1)

```
HTTP request
 └─ Tomcat RemoteIpValve (only when SERVER_FORWARD_HEADERS_STRATEGY=native, i.e. docker-compose.prod.yml):
 │    TCP peer ∈ BLOCKEVIDENCE_TRUSTED_PROXIES (the Caddy container)?
 │      yes → request.remoteAddr := right-most untrusted X-Forwarded-For entry; scheme := X-Forwarded-Proto
 │      no  → headers ignored, remoteAddr = socket peer        (S-06; default config: valve absent, same result)
 └─ Spring Security filter chain                                        security/SecurityConfig
     ├─ JwtAuthenticationFilter.doFilterInternal
     │    ├─ header "Authorization: Bearer <jwt>" present?
     │    │    ├─ yes → JwtService.parse(token)  → AuthenticatedUser(userId, email, role)
     │    │    │        → SecurityContext = authenticated, authority ROLE_<role>
     │    │    └─ parse fails (bad signature / expired / wrong issuer / unsigned / bad claim)
     │    │             → context left EMPTY (no error here)
     │    └─ chain.doFilter
     ├─ RateLimitFilter (K4, live audit 2026-12-20) [MODIFIED IN fix/live-audit-hardening]
     │    ├─ skipped: blockevidence.rate-limit.enabled=false, OPTIONS, or path not under /api/
     │    ├─ client IP = ClientIpResolver: remoteAddr, or the right-most untrusted X-Forwarded-For hop when
     │    │    remoteAddr ∈ BLOCKEVIDENCE_TRUSTED_PROXIES (same list as the valve, so both agree)
     │    ├─ POST /api/auth/login | /api/auth/refresh → bucket "<path>|ip:<ip>", 5 per window
     │    │  any other /api/**                       → bucket "api|user:<uuid>" (JWT above) else "api|ip:<ip>", 120 per window
     │    ├─ FixedWindowRateLimiter.tryAcquire(key, limit) (in-memory, window from the key's first request)
     │    └─ refused → first refusal of the window: AuditService.recordDenied(RATE_LIMITED, path, detail, ip)
     │               → 429 ApiError "RATE_LIMITED" + Retry-After: <seconds>   (chain stops; no controller runs)
     ├─ authorizeHttpRequests (default-deny)
     │    ├─ permitAll: POST /api/auth/login, POST /api/auth/refresh, /actuator/health[/**]
     │    └─ everything else: must be authenticated
     │         └─ not authenticated → ApiAuthenticationEntryPoint → 401 ApiError (via ApiErrorWriter)
     └─ DispatcherServlet → Controller
          └─ @PreAuthorize (method security) fails → AccessDeniedException
                → GlobalExceptionHandler.handleAccessDenied → 403 ApiError
```
Filter-level 401/403 use ApiErrorWriter; in-MVC exceptions use GlobalExceptionHandler; both emit the
same ApiError body (K1).

## 2. Login (A1)

```
POST /api/auth/login
 └─ AuthController.login(@Valid LoginRequest)                           400 VALIDATION_FAILED if invalid
     └─ AuthService.login                                    @Transactional
         ├─ AuthenticationManager.authenticate                          (ProviderManager → DaoAuthenticationProvider)
         │    ├─ DatabaseUserDetailsService.loadUserByUsername → UserRepository.findByEmailIgnoreCase
         │    └─ BCrypt compare; disabled account rejected
         │    any AuthenticationException → AuthenticationFailedException("Invalid email or password") → 401
         │    (InternalAuthenticationServiceException, e.g. DB down, is rethrown → 500)
         ├─ UserRepository.findByEmailIgnoreCase
         └─ issueTokens(user)
              ├─ JwtService.issueAccessToken      (HS256, 15 min)
              └─ RefreshTokenRepository.save(SHA-256 hash of new random token, expires +7d)
     ◄── TokenResponse { accessToken, refreshToken, tokenType, expiresIn }
```

## 3. Refresh-token rotation (A1)

```
POST /api/auth/refresh
 └─ AuthController.refresh(@Valid RefreshTokenRequest)
     └─ AuthService.refresh        @Transactional(noRollbackFor = AuthenticationFailedException)
         ├─ RefreshTokenRepository.findByTokenHash(sha256(presented))     not found → 401
         ├─ already revoked?  → revokeAllForUser(user) → 401              (reuse = presumed theft)
         ├─ expired?          → 401
         ├─ RefreshTokenRepository.revokeIfActive(id)   atomic UPDATE ... WHERE revoked_at IS NULL
         │      returns 0 (lost a race) → revokeAllForUser(user) → 401
         ├─ UserRepository.findById; missing or disabled → revokeAllForUser(user) → 401
         └─ issueTokens(user)                                              (same as login)
```
`noRollbackFor` matters: the revocations above must commit even though an exception is thrown after them.

## 4. Logout and /me (A1, C-05)

```
POST /api/auth/logout            (needs access token)
 └─ AuthController.logout(@AuthenticationPrincipal AuthenticatedUser, RefreshTokenRequest)
     └─ AuthService.logout(user.userId(), token)   revokes only if the token belongs to that user; otherwise silent no-op → 204

GET /api/auth/me                 (needs access token)
 └─ AuthController.me(@AuthenticationPrincipal AuthenticatedUser)
     └─ AuthService.me(user.userId())  → UserRepository.findById → MeResponse (never the password hash)
```
The acting user's id comes from the verified token only (constraint C-05).

## 5. Health (G4)

```
GET /actuator/health
 └─ HealthEndpoint aggregates (StatusAggregator default order: DOWN > OUT_OF_SERVICE > UP > UNKNOWN)
     ├─ db      Spring DataSourceHealthIndicator
     ├─ ipfs    storage/IpfsHealthIndicator → IpfsClient.isReachable()
     │            → HttpIpfsClient: POST {ipfs.api-url}/api/v0/version, timeout 3s → true/false
     ├─ ledger  ledger/LedgerHealthIndicator → LedgerService.health()
     │            → FabricLedgerService (stub): UNKNOWN + detail
     └─ (Spring built-ins: diskSpace, ping, ssl, liveness/readiness)
 anonymous / non-ADMIN: overall status only.   ADMIN: components and details.
 any component DOWN → overall DOWN, HTTP 503.
```

## 6. Seams (G1, F1)

```
EvidenceService ──► LedgerService (interface) ◄── FabricLedgerService  DEFAULT: real Fabric (section 12)
                                              ◄── InMemoryLedgerService  only with profile memory-ledger (reference/dev)
EvidenceService ──► IpfsClient    (interface) ◄── HttpIpfsClient        real: pin / read / unpin / isReachable
```
Callers of the two interfaces: `EvidenceService`, `VerificationService`, and the health indicators.

## 7. Register evidence (B1, B2, C1)

```
POST /api/evidence   multipart: JSON part "metadata" + optional binary part "file"
 └─ Spring multipart limit (50 MB) ............................................. 413 if exceeded
 └─ JwtAuthenticationFilter -> AuthenticatedUser (the ONLY source of the registrant, C-05)
 └─ EvidenceController.register  @PreAuthorize(COLLECTOR|FORENSIC_ANALYST)      403 otherwise
     └─ @Valid RegisterEvidenceRequest (no collector field exists)              400 VALIDATION_FAILED
     └─ EvidenceService.register
         ├─ DIGITAL needs a file / PHYSICAL forbids one / content type on allow-list   400/400/415
         ├─ evidenceId = "EV-" + UUID (server-generated)
         ├─ storeFile:  HashingInputStream(file) ─► IpfsClient.pin ─► fileCid        C1: sha256 + byte count computed WHILE streaming
         ├─ storeMetadata: JSON bytes ─► sha256 ─► IpfsClient.pin ─► metadataCid
         ├─ LedgerService.createEvidence(LedgerNewEvidence, LedgerActor)   ledger written LAST
         │      on ANY failure: compensate(pins)  = unpin only CIDs the ledger does not reference
         └─ get(evidenceId, false)  ─► response (201)
```

## 8. Retrieve (B3), versions (B4), history (C3)

```
GET /api/evidence/{id}[?verify=true]      any authenticated role
 └─ EvidenceService.get ─► LedgerService.getEvidence ........ absent -> 404
     ├─ IpfsClient.read(metadataCid) ─► EvidenceMetadata     IPFS failure -> metadataAvailable=false (ledger data still returned, F1)
     └─ verify=true ? VerificationService.verify : NOT_CHECKED
GET /api/evidence/by-cid/{cid}   ─► LedgerService.findEvidenceIdsByCid ─► get(id) for each      404 if none
GET /api/evidence/{id}/versions/{n}  ─► LedgerService.getHistory ─► entry with version n ─► metadata of THAT version
GET /api/evidence/{id}/history       ─► LedgerService.getHistory ─► version, txId, ledger timestamp, action, actor, reason
```

## 9. Verify (C2)

```
GET /api/evidence/{id}/verify
 └─ EvidenceService.verify ─► LedgerService.getEvidence (404 if unknown)
     └─ VerificationService.verify(record)
         ├─ file (DIGITAL only):  IpfsClient.read(fileCid, Sha256::hex)  vs record.fileSha256
         ├─ metadata:             IpfsClient.read(metadataCid, Sha256::hex)  vs record.metadataSha256
         │      ContentNotFoundException -> component NOT_FOUND;  StorageUnavailableException -> 503 (NOT a verdict)
         └─ overall = TAMPERED > NOT_FOUND > VERIFIED
```

## 10. Versioned update (B4)

```
PUT /api/evidence/{id}   {expectedVersion, reason, description?, location?, notes?}     COLLECTOR|FORENSIC_ANALYST
 └─ EvidenceService.update
     ├─ getEvidence; version != expectedVersion -> 409 VERSION_CONFLICT (before touching IPFS)
     ├─ readVerifiedMetadata: read current document, sha256 must equal ledger hash else 409 INTEGRITY_CHECK_FAILED
     ├─ merge changed fields; metadataVersion+1; previousMetadataCid = current
     ├─ storeMetadata (NEW document; old one untouched) ─► LedgerService.updateEvidence(id, expectedVersion, newCid, newSha, reason, actor)
     └─ on failure: compensate(new pin)
```

## 11. Disposal instead of delete (B5)

```
POST /api/evidence/{id}/disposal          {expectedVersion, reason}   COLLECTOR|PROSECUTOR  ─► LedgerService.requestDisposal
     └─ after the ledger accepted it (D-108, 2026-12-20) [MODIFIED IN fix/live-audit-hardening]:
          UserRepository.findByRoleAndEnabledTrue(JUDGE) → for each judge ContentKeyService.reWrapForNewUser(id, judge)
          (best-effort, never throws; any holder's wrapped copy recovers the key) → the judge can read what they decide
POST /api/evidence/{id}/disposal/approve  {expectedVersion, note}     JUDGE ─► LedgerService.approveDisposal  ─► status DISPOSED, record frozen
POST /api/evidence/{id}/disposal/reject   {expectedVersion, note}     JUDGE ─► LedgerService.rejectDisposal
DELETE anywhere under /api/evidence  ─► 405 (no such mapping exists, C-02)
```
Nothing is unpinned from IPFS at any point.

## 12. The real ledger path (G1, G2): BUILT and verified 2026-09-22

```
LedgerService.<write>  (EvidenceService)
 └─ FabricLedgerService.submit(fn, args...)                     args: ids/hashes/CIDs + actorId + actorRole (from the JWT, C-05)
     └─ contract().submitTransaction  (Fabric Gateway, gRPC over TLS to peer0.org1 :7051, identity = User1@org1, one for all users)
         ├─ ENDORSE: the gateway picks peers of BOTH orgs; each runs chaincode `evidence` (Go) in its own container
         │     └─ EvidenceContract.<Fn> ─ authorise(): MSP in {Org1MSP, Org2MSP}?  actor well-formed?  role allowed for this fn?  (C-08)
         │            ─ loadEditable(): exists?  not DISPOSED?  expectedVersion == record version?
         │            ─ validate args ─ stamp() = tx timestamp + txId ─ PutState(EV~id) ─ PutState(CID~cid~id) ─ SetEvent
         │     endorsers disagree or a check fails -> error "CODE: message" -> FabricErrors.translate -> LedgerException(code)
         ├─ ORDER: orderer.example.com batches the transaction into a block (~2 s batch timeout)
         └─ COMMIT: each peer validates (endorsement policy, MVCC) and applies it; submitTransaction returns only now
              MVCC_READ_CONFLICT (two writers, same key, same block) -> CommitException -> VERSION_CONFLICT (409)
     ◄── TxResult{txId, timestamp, version} -> LedgerTxResult

LedgerService.<read> ─ FabricLedgerService.evaluate ─ contract().evaluateTransaction (ONE peer, nothing ordered)
   GetEvidence / GetHistory (peer history index, sorted by version) / FindByCid (composite-key range scan)
   EVIDENCE_NOT_FOUND -> Optional.empty() for getEvidence, 404 elsewhere
Health: evaluate GetEvidence(EV-0000...) ; EVIDENCE_NOT_FOUND = healthy (the chaincode answered)
Failure mapping: gRPC UNAVAILABLE/DEADLINE -> LEDGER_UNAVAILABLE (503); identity paths unset -> LEDGER_UNAVAILABLE / health UNKNOWN
```
The connection is created lazily on first use and survives peer restarts (verified: ~4 s recovery without restarting the app).

## 13. Change status (D1)
1. `POST /api/evidence/{id}/status` -> JwtAuthFilter (section 1) -> `@PreAuthorize` CHANGE_STATUS (COLLECTOR, FORENSIC_ANALYST, PROSECUTOR); body validated (`expectedVersion`, `status`, non-blank `reason`).
2. `StatusService`: target DISPOSED -> 400; `EvidenceStatus.canMoveTo(current, target)` false -> 409 `INVALID_STATE` (reads the record first, no transaction spent).
3. `LedgerService.updateStatus(id, expectedVersion, status, reason, LedgerActor(userId, role))`, the actor from the token (C-05).
4. Chaincode `UpdateStatus` re-checks role, version, transition and frozen DISPOSED, writes version+1 with `STATUS_CHANGED`, emits an event.
5. Response = the new record (with the ledger txId in `/history`).

## 14. Custody transfer (D2)
1. Initiate: `POST /api/evidence/{id}/transfers`. `CustodyService` loads the receiver from PostgreSQL (`RECEIVER_NOT_FOUND` 404 / `RECEIVER_CANNOT_HOLD_EVIDENCE` 400), then `LedgerService.initiateTransfer(id, v, toUserId, toRole, reason, notes, actor)`. Chaincode: actor must be the current custodian (and a custody-holding role), no pending transfer/disposal, not DISPOSED, receiver differs from sender; writes `PENDING` + index `TRF~receiver~id`.
2. The receiver sees it in `GET /api/transfers/pending` (`FindPendingTransfers(userId)` -> ids -> `getEvidence` each).
3. Accept: `POST .../transfers/accept` (only the named receiver, id and role must match) -> `currentCustodian` = receiver, state ACCEPTED. Reject (receiver) / cancel (sender) -> state closes, custody unchanged.
4. Every step is one transaction = one history entry (section 15).

## 15. Custody timeline (D3)
`GET /api/evidence/{id}/chain-of-custody` -> `LedgerService.getHistory(id)` (the peer's history index; 404 if unknown) -> `CustodyService` maps entries whose `lastAction` is CREATED or TRANSFER_* to events (`CUSTODY_STARTED`, `TRANSFER_INITIATED/ACCEPTED/REJECTED/CANCELLED`) with `custodianAfter`, ledger txId and timestamp. No database read for the events.

## 16. Cases (E1, E2)
`/api/cases...` -> JwtAuthFilter -> `@PreAuthorize` MANAGE_CASES for writes (ADMIN, PROSECUTOR), any authenticated user for reads -> `CaseService` (`@Transactional`) -> `CaseFileRepository` / `CaseMemberRepository` / `UserRepository` (PostgreSQL only; the ledger is never called). Lead officer is validated (exists, enabled, a working role) and always a member with role LEAD_OFFICER; changing the lead flips roles in place. Evidence and cases are not linked yet (E3, waiting for the owner).

Updated 2026-12-20 (live audit, D-108) [MODIFIED IN fix/live-audit-hardening]: `CaseService.create` saves the lead member, then, if
the creator is a PROSECUTOR who is not the lead, a second member row (creator, CaseRole PROSECUTOR). An ADMIN creator is never
added. `CaseService.addMember` is unchanged: it saves the member, then `ContentKeyService.reWrapForNewUser` for every evidence id
linked to the case (F3).

`GET /api/users` (D-110) -> JwtAuthFilter -> RateLimitFilter -> `@PreAuthorize` LIST_USERS (any authenticated) -> `UserController`
-> `UserDirectoryService.listEnabled` -> `UserRepository.findByEnabledTrueOrderByFullNameAsc` -> `[UserSummaryResponse(id, name, role)]`.
Feeds the frontend's `useUserDirectory()` (module-cached) -> `UserSelect` pickers and `nameOf(id)` labels.

`GET /api/evidence/{id}` metadata (D-109): `EvidenceService.readMetadata` checks `ContentKeyService.unwrap` FIRST. No key ->
`metadataAvailable=false, metadataUnavailableReason=NO_KEY` with no IPFS read; IPFS down -> STORAGE_UNAVAILABLE; CID missing ->
CONTENT_MISSING; bad/oversized JSON -> UNREADABLE. The frontend picks its message from the reason.

## 17. Register evidence, updated for E3
Step 1 of section 7 (register) now starts with `EvidenceService.register` resolving `request.caseId()` against
`CaseFileRepository.findByCaseNumberIgnoreCase` BEFORE any IPFS work; an unknown case number is `404 CASE_NOT_FOUND` and
nothing is pinned. After `ledger.createEvidence` succeeds (unchanged from section 7), `CaseEvidenceLinkRepository.save`
writes the off-chain link row. `GET /api/cases/{id}/evidence` -> `CaseService.evidence` -> `CaseEvidenceLinkRepository` for
the linked ids -> `EvidenceService.get` for each (the same read path as `findByCid`, one ledger call per item).

## 18. Every write, updated for A2

Every write path in sections 7, 10, 11, 13, 14 (register, update, status, disposal, custody transfer) is unchanged
UP TO the point where it calls `LedgerService`. From there: `FabricLedgerService.submit(actor, function, args...)` ->
`contractFor(actor)` -> `IdentityStore.find(actor.userId())`. No wallet entry -> `403 LEDGER_IDENTITY_MISSING`,
nothing sent to the chaincode. A wallet entry found -> a per-user `Gateway` (cached) signs and submits the
transaction -> the chaincode's `authorise()` reads the certificate's `role`/`hf.EnrollmentID`, checks it equals the
`actorId`/`actorRole` arguments Spring still sends (unchanged), and only then checks the role-permission table
(unchanged). Every READ (`GetEvidence`, `GetHistory`, `FindByCid`, `FindPendingTransfers`, the health probe) is
completely unaffected: they still use the single SERVICE identity, as before A2.

## 19. Ledger event sync (G3)

```
EventSyncListener.run() (ApplicationRunner, on its own single-thread executor)
 └─ loop: runOnce()
     ├─ CheckpointStore read (ledger_sync_checkpoint)                     empty -> Checkpoint.NONE
     ├─ LedgerEventSource.openEventStream(checkpoint)                     FabricLedgerService: startBlock(0) or .checkpoint(...)
     │     (only ledger/ talks to Fabric here too, C-01)
     ├─ for each LedgerEvidenceEvent (blocking):
     │     ├─ LedgerService.getHistory(evidenceId) -> find entry by txId   (enrichment; OUTSIDE any DB transaction)
     │     ├─ applyWithLocalRetry: up to 3x, 200ms fixed pause             (tier 1, design section 9)
     │     │     └─ EventProcessor.apply(event, record)  @Transactional
     │     │           ├─ EvidenceActivityRepository.insertIfAbsent (ON CONFLICT tx_id DO NOTHING)   0 rows -> stop here
     │     │           ├─ EvidenceProjectionRepository.upsert (compare-and-set on version)
     │     │           └─ LedgerSyncCheckpointRepository.advance
     │     └─ tier 1 exhausted -> escalate (caught by runOnce's catch)
     └─ any exception reaching runOnce's catch: close the stream, exponential backoff (tier 2, design section 9),
        loop again from a freshly re-read checkpoint
```
`EventSyncHealthIndicator` reads `EventSyncListener`'s in-memory failure counter for `/actuator/health` component
`eventSync`. Nothing else in the request-handling flow (sections 1-18) changes: G3 only reads the ledger.

## 20. H1-H4 and A6

```
GET /api/evidence/search  -> EvidenceController.search -> SearchService -> EvidenceProjectionRepository (Specification)
GET /api/dashboard        -> DashboardController -> DashboardService -> EvidenceProjectionRepository (aggregate)/
                                                                          EvidenceActivityRepository (by-day aggregate)
GET /api/activity         -> ActivityController -> ActivityService -> EvidenceActivityRepository (paged, ledger_at DESC)
GET/POST /api/notifications -> NotificationController -> NotificationService -> NotificationRepository (own rows only)

evidence_activity/projection writes (G3, section 6) -> EventProcessor.apply, after the checkpoint advance:
    NotificationService.notifyForEvent(event, record)
        TRANSFER_INITIATED   -> one notification, to record.transfer().to()
        STATUS_CHANGED/DISPOSAL_* -> CaseFileRepository.findByCaseNumberIgnoreCase(record.caseId())
                                     -> CaseMemberRepository -> one notification per member
        anything else -> no notification

EvidenceService.get/verify -> verification.verify(record) -> result.status()==TAMPERED?
    -> NotificationService.notifyTamperAlert(evidenceId, caseId, currentCustodian)   (NOT a ledger event)

Every authenticated request that reaches EvidenceController.get/verify:
    -> AuditService.recordAccess(id, download?) -> UserRepository.findById(actor).enabled?
        true  -> AuditAction.VIEW or DOWNLOAD
        false -> AuditAction.TOKEN_USED_AFTER_DEACTIVATION   (Phase 1 access-token-lag, visibility only)

A request refused before/inside MVC:
    ApiAuthenticationEntryPoint (401, pre-DispatcherServlet) -> AuditService.recordDenied(AUTH_FAILED, ...)
    ApiAccessDeniedHandler (403, pre-DispatcherServlet)      -> AuditService.recordDenied(ACCESS_DENIED, ...)
    GlobalExceptionHandler.handleAuthenticationFailed (401, bad login) -> AuditService.recordDenied(AUTH_FAILED, ...)
    GlobalExceptionHandler.handleAccessDenied (403, @PreAuthorize)     -> AuditService.recordDenied(ACCESS_DENIED, ...)
Every audit row's ip_address = request.getRemoteAddr(), which behind the deployment proxy is already the real
client IP rewritten by the RemoteIpValve in section 1 (S-06, 2026-12-14) - no header is parsed in AuditService.

## 21. Envelope encryption (F2/F3), built and verified live against real Fabric

```
POST /api/evidence (register), DIGITAL -> EvidenceController.register -> EvidenceService.register
    contentKeys.newKey()                                    -> a fresh random AES-256 ECK, in memory only
    storeFile: file bytes -> HashingInputStream(plaintext, counted only)
                           -> AesGcmCodec.encryptingStream(eck, ...)   (fresh random IV)
                           -> HashingInputStream(ciphertext, HASHED - this hash goes on the ledger)
                           -> ipfs.pin(...)
    storeMetadata: json bytes -> AesGcmCodec.encrypt(eck, ...) -> ipfs.pin(ciphertext)
    contentKeys.wrapForRegistrant(evidenceId, registrant, eck)          MANDATORY, pre-ledger, same try/compensate
    for each other current case member: contentKeys.wrapBestEffort(...)  best-effort, still pre-ledger
    ledger.createEvidence(...)    (fileSha256/metadataSha256 recorded ARE the ciphertext hashes)

GET /api/evidence/{id} -> EvidenceController.get(id, verify, user) -> EvidenceService.get(..., user)
    -> toResponse -> readMetadata(evidenceId, user.userId(), metadataCid)
        contentKeys.unwrap(evidenceId, userId) empty?  -> MetadataResult.UNAVAILABLE (metadataAvailable=false)
        present -> ipfs.read (ciphertext) -> AesGcmCodec.decrypt(eck, ciphertext) -> json parse -> shown

PUT /api/evidence/{id} (update) -> EvidenceService.update
    contentKeys.unwrap(evidenceId, actingUser) empty? -> 403 KEY_NOT_AUTHORISED (new: needs the key, not just RBAC)
    present -> readVerifiedMetadata (hash-check the ciphertext against the ledger FIRST, unchanged shape, THEN
               AesGcmCodec.decrypt) -> build next version -> storeMetadata(next, pinned, eck) -> ledger.updateEvidence

GET /api/evidence/{id}/file (new, F2 Q3) -> EvidenceService.streamFile
    contentKeys.unwrap(evidenceId, user) empty? -> 403 KEY_NOT_AUTHORISED
    present -> readVerifiedMetadata for the FileInfo (name/type/size) -> onDescriptor callback sets HTTP headers
            -> ipfs.read(fileCid) -> AesGcmCodec.decryptingStream(eck, ciphertext) -> streamed to the response

verify() / VerificationService.check -> UNCHANGED: re-fetch bytes at a CID, hash them, compare to the ledger.
    Never calls contentKeys - proves integrity for ANY caller, authorised or not (design section 7).

CaseService.addMember -> members.save(...) -> for each evidence item linked to the case:
    contentKeys.reWrapForNewUser(evidenceId, newUserId)   (F3 re-wrap: recovers the ECK via any existing holder)
CaseService.removeMember -> members.delete(...) -> for each evidence item linked to the case:
    contentKeys.revoke(evidenceId, userId)                (F3 revoke: deletes their wrapped row, not retroactive)

sync.EventProcessor.apply, TRANSFER_INITIATED -> wrapForTransferReceiver
    contentKeys.reWrapForNewUser(evidenceId, transfer.to())   (F2/F3 Q2: same mechanism as addMember)
```

GET /api/audit -> AuditController -> AuditLogRepository (Specification: userId/action/from/to), ADMIN/AUDITOR only
```

## 22. Upload consistency and retry (F5)

```
POST /api/evidence (register) -> EvidenceService.register -> ... (F2 encryption steps, section 21, unchanged) ...
    -> createEvidenceWithRetry(newEvidence, actor):
        attempt 1: ledger.createEvidence(...)
            success -> return
            LedgerException, code == CONCURRENT_WRITE_CONFLICT, attempt < 3 -> sleep(200ms) -> attempt 2
            LedgerException, code == CONCURRENT_WRITE_CONFLICT, attempt == 3 -> throw (exhausted)
            LedgerException, any OTHER code (e.g. VERSION_CONFLICT) -> throw immediately, no retry
    -> (outer try/catch, D-024 unchanged): any exception here -> compensate(pinned) -> rethrow

FabricLedgerService.mapFailure -> FabricErrors.translate(text, transientIo, mvccCommit)
    mvccCommit=true  -> LedgerErrorCode.CONCURRENT_WRITE_CONFLICT (F5, retriable - nothing committed)
    chaincode text "VERSION_CONFLICT: ..." -> LedgerErrorCode.VERSION_CONFLICT (NOT retried - a real stale version)
```
Not extended to update()/status/transfer/disposal (docs/features/f5-upload-retry.md's "Scope" section) - each
call site there still surfaces `CONCURRENT_WRITE_CONFLICT` as a plain 409 to the caller, same as before F5.

## 23. Chain-of-custody PDF report (I1)

```
GET /api/evidence/{id}/report -> EvidenceController.report -> ReportService.generateChainOfCustodyReport
    ledger.getEvidence(evidenceId)          .............................. 404 if unknown
    ledger.getHistory(evidenceId)           .............................. the FULL timeline, every version
    verification.verify(record)             .............................. fresh result, no content key needed
    -> OpenPDF Document: evidence details, hashes, timeline table, actors/tx-id table, verification result
    -> byte[] PDF -> HttpServletResponse (application/pdf, Content-Disposition attachment)
    -> audit.recordAccess(id, true)         .............................. A6, DOWNLOAD

Never calls: contentKeys.unwrap, ipfs.read for the FILE, EvidenceMetadata parsing - ReportService has no
dependency capable of reaching decrypted content (design point confirmed before I1 was built).
```

## 24. Case-scoped reads (A5, security review 2, D-111). BUILT 2026-12-20

```
Per item (GET /api/evidence/{id}, /history, /chain-of-custody, /verify, /report, /versions/{v}, /file, and every write):
  Controller -> EvidenceService / CustodyService / StatusService / ReportService
    -> EvidenceAccessService.requireReadable(user, record | id)
         ledger.getEvidence(id) (id form)            missing -> 404 NOT_FOUND
         canRead: AUDITOR|JUDGE|ADMIN -> yes
                  record.createdBy / currentCustodian == user -> yes
                  record.transfer PENDING and to == user -> yes
                  caseLinks.findByEvidenceId -> caseMembers.existsByCaseIdAndUserId -> yes
                  contentKeys.existsByEvidenceIdAndUserId -> yes
         no -> audit.recordDenied(ACCESS_DENIED, id) -> the same 404 as a missing id
    -> (writes) ledger write ... -> EvidenceService.afterWrite (no re-check: a rejecting receiver leaves scope here)
GET /by-cid/{cid}: ledger.findByCid -> drop records !canRead (each audited) -> none left -> 404

Lists (GET /api/evidence/search, /api/cases/{id}/evidence, /api/dashboard, /api/activity, /api/notifications):
  Controller -> EvidenceAccessService.scopeFor(user)
       oversight role -> EVERYTHING
       else projections.findReadableEvidenceIds (UNION: case members, registrant/custodian, key holders)
            + ledger.findPendingTransferIds(user)      (a ledger outage leaves it out, logged)
  -> SearchService (Specification.within(scope)) / CaseService.evidence (findReadable per link) /
     DashboardService (count*In) / ActivityService (find*In) / NotificationService (findForUserWithin)
```

## 25. Integrity sweep (C5, security review 2, D-112). BUILT 2026-12-20

```
IntegritySweepScheduling.run   (@Scheduled fixedDelay ${interval:6h}, initialDelay 2m (D-117); bean absent when enabled=false)
  -> IntegritySweepService.runGuarded   (running flag taken -> skip: a sweep is already running on this instance, D-117)
     -> PostgresAdvisoryLock.runExclusively (pg_try_advisory_lock; held elsewhere -> skip, no report)
        -> sweep(): ids = projections.findAll ∪ caseLinks.findAll
           per id: ledger.getEvidence             none -> missingOnLedger + alert
                   ledger.getHistory              -> referenced CIDs (every version's metadata + file CID)
                   VerificationService.verify     TAMPERED / NOT_FOUND -> alert; VERIFIED -> re-arm the alert
                   drift(projection, record)      -> tx: projections.forceResync + audit PROJECTION_RESYNCED
           alert: notifications.notifyIntegrityAlert (TAMPER_ALERT -> enabled AUDITOR + ADMIN)
                  + audit.recordSystem(INTEGRITY_ALERT)      (once per id+problem per process)
           orphans: ipfs.listPins (pin/ls?type=recursive) - referenced   (only if every history was read;
                    reported, NEVER unpinned, D-024)
        -> lastReport
  Read by: IntegritySweepHealthIndicator (/actuator/health component integritySweep, details ADMIN only)
           AdminIntegrityController GET /api/admin/integrity (ADMIN; 204 before the first run)

POST /api/admin/integrity/run   (D-117, ADMIN; RateLimitFilter /api/** budget first)        <- MODIFIED 2026-12-20
  -> AdminIntegrityController.run
     -> IntegritySweepService.startInBackground
          running.compareAndSet(false, true) fails -> false -> 409 SWEEP_RUNNING
          else background.execute(lockedSweep -> lock.runExclusively(sweep) ... finally running=false) -> true
     -> audit.recordAction(INTEGRITY_SWEEP_REQUESTED)   (best-effort) -> 202 {"status":"STARTED"}
  Frontend: dashboard/[userId]/page.tsx -> IntegrityCard (ADMIN only) -> POST, then poll GET until finishedAt changes
```

## 26. Case-record scope (A5 follow-up, D-116) and dashboard routing (D-115). BUILT 2026-12-20

```
GET /api/cases            -> CaseController.list(user) -> CaseService.list(user)
                               AUDITOR|JUDGE|ADMIN -> cases.findAllByOrderByCreatedAtDesc   (PROSECUTOR scoped, D-116 revised)
                               else -> cases.findVisibleTo(userId)   (lead OR created_by OR EXISTS case_members)
GET /api/cases/{id}       -> CaseService.get(id, user) -> loadVisible
GET /api/cases/{id}/evidence -> CaseService.evidence(id, user) -> loadVisible -> per link EvidenceService.findReadable (D-111)
PUT /api/cases/{id}, POST /{id}/members, DELETE /{id}/members/{userId}  (MANAGE_CASES) -> CaseService.update / addMember /
  removeMember -> loadVisible first (an off-team PROSECUTOR gets the same 404)
  loadVisible: load (missing -> 404) -> canSee? no -> audit.recordDeniedIndependently(ACCESS_DENIED, "case:<id>")
               (REQUIRES_NEW, survives the write transaction's rollback) -> the same 404

Frontend routing:
/dashboard                      -> app/dashboard/page.tsx: AuthContext restored -> replace(/dashboard/<me>) or replace(/login)
/dashboard/<other id>/<rest>    -> [userId]/layout.tsx: userId != me -> replace(/dashboard/<me>/<rest>), render nothing meanwhile
```
