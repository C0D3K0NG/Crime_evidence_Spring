# Deployment readiness (public Azure VM + Vercel, real Fabric)

**Not a FEATURE_LIST item** (deployment preparation, following `docs/DEPLOYMENT_DESIGN.md`). Touches K3 (config),
A6 (audit IP), L3 (Compose/Dockerfile) and the frontend. **Status:** done and verified 2026-12-14, except the parts that
need the VM itself (see "Not verified").

## How it was found and scoped
Step 1 was a read-only audit (`docs/DEPLOYMENT_READINESS.md`, commit `c62c47b`): every file that ships, every env var,
the git history, plus a frontend production build and a baseline test run (255/0/0/0). It found 8 blockers (the Compose stack
could only ever run memory-ledger, Fabric material wasn't mounted, the peer was addressed as `localhost` from inside a
container, a random container UID couldn't read 0600 keys, there was no memory-ledger guard, `enroll_users.sh` hardcoded a
container name, a Vercel build would silently call `localhost`, and nothing restarted), 12 security items and 10 nice-to-haves.
The owner approved all of them and answered Q1-Q8 (prod overlay file; seed password required + >=16 chars only under the flag,
one shared password; Swagger on; generic placeholder; 401 refresh-once; RemoteIpValve trusting only Caddy; every guard check
but only under the flag; delete lint logs, untrack the PDF, no history rewrite).

## What was built (one commit per concern, `pre-deploy-readiness..c4408d8`)
| Commit | Item | Change |
|---|---|---|
| `d2b8486` | S-07 | `.dockerignore`: `.env`, `frontend/`, `postman/`, IDE folders out of the build context |
| `963d2ff` | S-01..S-04 | base compose: every port on 127.0.0.1; seed password required (no demo default) |
| `bb15987` | D-04, N-01 | Dockerfile: uid/gid 10001, `HEALTHCHECK`, `JDK_JAVA_OPTIONS=-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError` |
| `bb54738` | D-06 | `enroll_users.sh`: `PG_CONTAINER` (default `be-postgres`) |
| `bd2e782` | D-05, S-05, S-12, N-04 | `RealLedgerGuard` + 33 tests (D-086) |
| `c519c08` | S-06, N-08 | Tomcat RemoteIpValve via env, trusted proxy only + 8 real-Tomcat tests (D-087) |
| `cdcd8a3` | N-03 | graceful-shutdown values pinned (they were already Boot 4's defaults) |
| `e2ca3ea` | D-01..D-03, D-08 | `docker-compose.prod.yml` overlay (D-088) |
| `5a43871` | Step 2 item 3 | complete `.env.example` |
| `5f442ac` | D-07 | `next.config.ts` fails a production build without an https API URL |
| `0b4201a` | S-11 | `logApiError()` - no axios config (bearer token) in the console |
| `69ec780` | S-09 | generic login placeholder; README no longer lists seeded logins |
| `d571478` | N-05 | 401 -> one shared refresh -> retry once -> else logout |
| `c4408d8` | N-06 | lint logs deleted; progress-report PDF untracked + gitignored |

## What was tried, what didn't work, what changed
- **Guard as a bean vs. a listener.** A bean would run after the datasource and Flyway, so a broken deploy would fail on a DB
  error first. An environment-prepared listener runs before any bean (D-086).
- **Guard test didn't fire at first.** `SpringApplicationBuilder.properties(flag=true)` sets *default* properties, which rank
  below application.yml's `${BLOCKEVIDENCE_REQUIRE_REAL_LEDGER:false}`, so the flag was false and the test reached a real DB
  (password auth failed). Fixed by passing it as a command-line arg, which ranks like the real env var. This was a test bug:
  in production the env var always wins.
- **A test assertion `doesNotContain("short")`** matched the word "short**er**" in the message. Changed the fake password.
- **`protocol-header` in yml** would have installed the RemoteIpValve even with the strategy `none`. Removed it, since
  `native` already defaults it to `X-Forwarded-Proto`. The https-Swagger test proves that.
- **Boot 4's `internal-proxies` default is CIDR (every private range)**, and Tomcat 11.0.24 accepts regex or CIDR. Using
  the default would trust any container. We use an explicit /32.
- **Audit row N-03 was wrong.** Boot 4.1.1 already defaults to graceful shutdown. The real gap was Docker's 10 s stop timeout,
  so the overlay sets `stop_grace_period: 40s`.
- **Compose merges `ports` lists rather than replacing them**, so the 127.0.0.1 binds had to go in the base file. The short
  volume syntax silently creates a missing host directory, so the long syntax with `create_host_path: false` is used.
- **An empty `VAR=` in `.env.example`** would override application defaults when the file is `source`d in the WSL flow
  (an empty CORS list blocks the local frontend). Deployment-only lines are commented out instead.
- **Concurrent refresh.** The backend revokes ALL sessions when a rotated refresh token is reused, so parallel 401s must share
  one refresh. Verified live (S1 below).
- **Two edge networks with the same /24 can't coexist on one host.** This only affected the two throwaway verification
  projects; the VM runs one stack.

## How it was verified
Commands and actual output: `docs/TEST_CHECKLIST.md` section **DR** (DR.1-DR.7). In short:
- `./mvnw -B test`: 296 run, 0 failures, 0 errors, 1 skipped (POSIX-only test, which passes in WSL: 33/0/0/0). Baseline was 255.
- Clean `docker compose up` on new volumes: all healthy on 127.0.0.1, Flyway V1-V6, 6 roles seeded, uid 10001, login 200.
- The prod overlay in a real container: the guard names the 4 missing Fabric paths and exits 1 (restart policy, 1536m limit
  and log rotation confirmed via `docker inspect`). It refuses `memory-ledger`, and passes with the right layout.
- Heap under 1536m: `MaxHeapSize = 1207959552` (1152 MiB).
- Real Caddy 2.11.9 at 172.30.0.10: the audit row shows the client IP Caddy saw. Spoofed `X-Forwarded-For` is dropped via
  Caddy and ignored when sent direct. 60 MB uploads get a clean 413 through Caddy (3/3 browser-style), so `max-swallow-size`
  was left alone.
- Frontend: an unset or plain-http remote API URL fails the build; https and local builds pass. 0 lint errors.
  Interceptor: 9/9 scenarios against the real backend with a 5 s access TTL.
- Local dev: base compose with the owner's `.env` works. The WSL backend starts on memory-ledger (UP) and on the Fabric profile
  (wallet UP, ledger DOWN only because the Fabric network wasn't running). The guard logged nothing in either run.

**Follow-up the same day (TEST_CHECKLIST DR.8):** the Fabric network was rebuilt on the existing crypto (Docker Desktop had been
reset), `evidence` v1.3 deployed at sequence 1, and the backend run IN DOCKER via the prod overlay. On the first boot the guard
reported the real D-04 problem (`FABRIC_KEY_PATH ... is not readable by this process`). After the documented chgrp/chmod step it
started and connected to `peer0.org1.example.com:7051`. `enroll_users.sh` with `PG_CONTAINER` enrolled 6/6 users. Register ->
verify (VERIFIED) -> custody transfer initiate/accept all succeeded with real txIds, and `qscc` shows each write signed by the
acting user's own certificate (collector, collector, analyst).

## Not verified (needs the VM)
- The same Fabric write on the Linux VM itself (verified locally on Docker Desktop + WSL only).
- Real internet client IPs in the audit log. Docker Desktop shows gateway addresses; Linux DNAT should preserve the source IP.
- Upload behaviour over real TLS/HTTP2 through Caddy.
- Actual memory headroom next to Fabric (`docker stats` at rehearsal).
- The WSL Fabric flow end to end: the Fabric network was down on this machine during the session.
