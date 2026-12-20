# K4 — Rate limiting (live audit 2026-12-20)

**Found:** the live audit of api.blockevidence.me sent 60 rapid requests and 15 failed logins; all were accepted. No limiter existed (KNOWN_GAPS A).

**Scope (owner's spec):** a servlet filter with no new dependency. POST /api/auth/login and /api/auth/refresh get 5/min per client IP. Every other /api/** gets 120/min per authenticated user, falling back to IP. A refusal returns 429 in the K1 ApiError format with Retry-After and writes a RATE_LIMITED audit row (A6). The client IP comes from X-Forwarded-For only when the request came through the trusted proxy.

## What was built
- `config/RateLimitProperties` (`blockevidence.rate-limit.*`; env `BLOCKEVIDENCE_RATE_LIMIT_ENABLED/_WINDOW/_AUTH/_API`, trusted proxies shared with `BLOCKEVIDENCE_TRUSTED_PROXIES`).
- `security/ClientIpResolver`: uses remoteAddr unless the peer matches a trusted proxy (IpAddressMatcher, IP literals only, so there is no DNS lookup). In that case it walks X-Forwarded-For right to left and takes the first untrusted hop, which is the same rule as Tomcat's RemoteIpValve, so with the valve on in prod both agree.
- `security/FixedWindowRateLimiter`: a ConcurrentHashMap of per-key windows updated atomically in `compute()`, with a periodic sweep of expired windows. It reports the first refusal of a window so the audit row is written once, not once per refused request (D-105).
- `security/RateLimitFilter`, wired after `JwtAuthenticationFilter` in `SecurityConfig` so the user id is known. It skips OPTIONS and non-/api paths. Login and refresh have separate buckets.
- `AuditAction.RATE_LIMITED` (VARCHAR column + EnumType.STRING, so no migration).
- Decisions: D-104 (in-app fixed window, rejected Bucket4j/Resilience4j and gateway-only), D-105 (bucket keys, one audit row per window, shared trusted-proxy list).

## Tried / didn't work
- The first limiter draft mixed the "allowed" and "first rejection" logic inside `compute()`. Rewritten with holder arrays so the lambda only builds the new window.
- An integration-test class that logs in many users (`EvidenceRegistrationIntegrationTest`) would trip the 5/min limit. It raises `auth-requests-per-window` in its own `@SpringBootTest(properties=…)` with a comment, and the limit stays on everywhere else.

## Verified
```
./mvnw test -Dtest='RateLimitFilterTest,ClientIpResolverTest,SecurityAndErrorFormatTest,EvidenceControllerTest,Phase3ControllersTest'
[INFO] Tests run: 7,  ... ClientIpResolverTest
[INFO] Tests run: 12, ... RateLimitFilterTest
[INFO] Tests run: 18, ... SecurityAndErrorFormatTest
[INFO] Tests run: 58, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS

./mvnw test -Dtest='ForwardedClientIpIntegrationTest*'     (real Tomcat; includes loginRateLimitIsPerForwardedClientNotPerProxy,
                                                           rotatingForwardedForDoesNotEscapeTheLoginLimit)
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
RateLimitFilterTest covers: under limit passes, over limit 429 with Retry-After and the ApiError body, the window resets (MutableClock), per-IP isolation, per-user isolation (same IP, two users), login vs refresh buckets, one audit row per window, OPTIONS/non-api/disabled skipped.

Live, local backend (`dev,memory-ledger` profiles, throwaway Postgres + IPFS, Fabric untouched), 7 failed logins in a row:
```
401 401 401 401 401 429 429
HTTP/1.1 429
Retry-After: 58
{"timestamp":"2026-12-20T07:05:26.880582700Z","status":429,"error":"RATE_LIMITED","message":"Too many requests. Try again in 58 seconds.","path":"/api/auth/login","fieldErrors":[]}
audit_log: RATE_LIMITED x1 (resource /api/auth/login), AUTH_FAILED x5
```
125 × GET /api/cases as the auditor gave 120 × 200 then 5 × 429. The admin from the same IP still got 200 (per-user buckets). One more RATE_LIMITED row: "limit 120/PT1M exceeded for api|user:…".

**Off switch:** `BLOCKEVIDENCE_RATE_LIMIT_ENABLED=false` (ROLLBACK.md).
