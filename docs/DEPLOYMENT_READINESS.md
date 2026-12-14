# Deployment readiness audit (Step 1: audit only, nothing changed)

> **Status (2026-12-14): Steps 1-3 DONE.** Audit approved in full by the owner (answers Q1-Q8 below), every
> item fixed in its own commit (`d2b8486`..`c4408d8`), verified per `docs/TEST_CHECKLIST.md` section DR.
> Trace: `docs/features/deployment-readiness.md`. Ops notes for the VM task: section 5 below.
> (Original audit text kept unchanged below, except row N-03, corrected during Step 2.) Target: a public Azure VM running real Hyperledger Fabric
> + backend + Postgres + IPFS (Docker Compose) behind Caddy, with the frontend on Vercel
> (`docs/DEPLOYMENT_DESIGN.md`). The deployed app must run on real Fabric, never `memory-ledger`.
> Audited 2026-12-14 at commit `0d2873e`.

Severity key: **BLOCKS** = the deployed demo will not work (or will silently not be on Fabric) until fixed ·
**SECURITY** = works, but leaks or exposes something on a public server · **NICE** = worth doing, not required.

## 1. Issue table

| # | Severity | Where | Issue | Proposed fix |
|---|---|---|---|---|
| D-01 | BLOCKS | `docker-compose.yml:52-63` | Backend service passes no `FABRIC_*` variables at all and hardcodes `SPRING_PROFILES_ACTIVE: dev,memory-ledger`. As written, the Compose stack can only ever run on the in-memory ledger. | Keep the base file as the local memory-ledger demo. Add a `docker-compose.prod.yml` override that sets `SPRING_PROFILES_ACTIVE=dev`, `BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true`, passes every `FABRIC_*` var, and adds the mounts/network below. **Decision Q1.** |
| D-02 | BLOCKS | `docker-compose.yml` (backend) | Fabric identity material (peer TLS `ca.crt`, service `signcerts/` + `keystore/`, A2 wallet dir) is not mounted into the container. | In the prod override, mount one host directory **outside the repo** (e.g. `/opt/blockevidence/fabric`) read-only at `/fabric`, and point `FABRIC_TLS_CERT_PATH`/`FABRIC_CERT_PATH`/`FABRIC_KEY_PATH`/`FABRIC_WALLET_DIR` at fixed container paths under it. The app only reads the wallet (`FileWalletIdentityStore`; `enroll_users.sh` writes it from the host), so `:ro` is safe. |
| D-03 | BLOCKS | `application.yml:50`, `FabricProperties.java:34` | `FABRIC_PEER_ENDPOINT` defaults to `localhost:7051`. Inside the backend container `localhost` is the container itself, so the peer is unreachable. | Prod override joins the backend to the test-network's external Docker network (`fabric_test`) and sets `FABRIC_PEER_ENDPOINT=peer0.org1.example.com:7051` (the TLS host alias already matches). No code change; the default stays right for local WSL dev. |
| D-04 | BLOCKS | `Dockerfile:20` | `useradd --system` gives the app user an arbitrary UID (~999). Fabric MSP keys and wallet keys on the host are written `0600` by the host user (usually UID 1000), so the container cannot read them and every ledger call fails. | Give the runtime user a fixed UID/GID via build arg (default `10001`), and document on the VM: `chgrp -R 10001 /opt/blockevidence/fabric && chmod -R g+rX` (keys `0640`). |
| D-05 | BLOCKS | (missing) `DEPLOYMENT_DESIGN.md` §2.4 | Nothing stops a deploy from booting on `memory-ledger`, or on the Fabric profile with no identity configured (the app deliberately starts and answers 503). Either one looks fine from outside while no blockchain is underneath. | Build the `BLOCKEVIDENCE_REQUIRE_REAL_LEDGER` guard (Step 2 item 1). When true, refuse to start if: `memory-ledger` is an active profile; `FabricProperties.isConfigured()` is false; the wallet dir is unset; or any configured path doesn't exist or isn't readable. Clear log line, non-zero exit. Unit test per case. **Decision Q7** on scope. |
| D-06 | BLOCKS | `scripts/fabric/enroll_users.sh:33` | Reads users with `docker exec be-postgres ...`. Compose names the container `<project>-postgres-1`, so A2 enrollment fails on the VM and no user can write to the ledger. | `PG_CONTAINER=${PG_CONTAINER:-be-postgres}` (local default unchanged). `FSAMPLES` is already overridable; document both. |
| D-07 | BLOCKS | `frontend/src/lib/api.ts:6` | Falls back to `http://localhost:8080` when `NEXT_PUBLIC_API_URL` is missing. A Vercel build without the variable succeeds and ships a site that calls each visitor's own localhost (plain http, so also mixed content). | Keep the fallback only when `NODE_ENV !== "production"`; in a production build with no `NEXT_PUBLIC_API_URL`, fail the build with a clear message. Local `npm run dev` is unchanged. |
| D-08 | BLOCKS | `docker-compose.yml` (all services) | No `restart:` policies. After a VM reboot or a crash, the stack stays down. | `restart: unless-stopped` on postgres, ipfs, backend (harmless locally). |
| S-01 | SECURITY | `docker-compose.yml:33-34` | Postgres published on `0.0.0.0:5433`. Docker's iptables rules bypass `ufw`; only the Azure NSG would stand between the database and the internet. | Bind `127.0.0.1:5433:5432`. Local scripts already use `localhost:5433`, so nothing changes for them. |
| S-02 | SECURITY | `docker-compose.yml:49-50` | IPFS RPC API published on `0.0.0.0:5001`. Kubo's RPC API has no auth: anyone reaching it can `cat` any CID, add/remove pins, or shut the node down. | Bind `127.0.0.1:5001:5001`. |
| S-03 | SECURITY | `docker-compose.yml:69-70` | Backend published on `0.0.0.0:8080`, reachable around the proxy (plain http, bypassing TLS). | Bind `127.0.0.1:8080:8080` (DEPLOYMENT_DESIGN §1 already calls for this). |
| S-04 | SECURITY | `docker-compose.yml:60`, `.env.example:11-14` | Seed password falls back to `demo-password-change-me` if unset. On a public server that's a published password for every role, ADMIN and JUDGE included. | Remove the default. Make it required in Compose (`:?`); local first run then needs one more line in `.env`. **Decision Q2.** |
| S-05 | SECURITY | `DevUserSeeder.java:55-67` | All six roles share one password. Seeding is idempotent, so whatever password the first boot used stays even if the env var later changes. Users only exist through this seeder (A4 not built), so the deployed app needs `dev` active. | When `BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true`, refuse to start if the seed password is shorter than 16 characters. Document that changing it later needs a DB update (TESTING_GUIDE already has the SQL). Per-role passwords would be a behaviour change. **Decision Q2.** |
| S-06 | SECURITY | `AuditService.java:80-88`, `ApiAuthenticationEntryPoint.java:39`, `ApiAccessDeniedHandler.java:33` | A6 records `request.getRemoteAddr()`. Behind Caddy every audit row shows the proxy's IP (already in KNOWN_GAPS). Trusting `X-Forwarded-For` naively would let any client forge its IP in the audit log. | Step 2 item 2. Use Tomcat's `RemoteIpValve` (`server.forward-headers-strategy=native`, off by default) with `server.tomcat.remoteip.internal-proxies` set from a new `BLOCKEVIDENCE_TRUSTED_PROXIES` env var. That way XFF is honoured only when the TCP peer is the proxy. This fixes all three `getRemoteAddr()` callers at once without new code in them, and also fixes the scheme Swagger sees (N-08). Local dev keeps the current behaviour (strategy `none`). **Decision Q6.** |
| S-07 | SECURITY | `.dockerignore` | Doesn't exclude `.env`, `frontend/` (incl. `node_modules`), `postman/`, `.idea/`. `.env` (real secrets) is sent to the Docker daemon as build context. It isn't copied into the image today (the `COPY` lines are explicit), but one `COPY . .` would bake it in. | Add `.env`, `*.env`, `frontend/`, `postman/`, `.idea/`, `.vscode/`. |
| S-08 | SECURITY | `SecurityConfig.java:58`, `application.yml:77-83` | Swagger UI and `/v3/api-docs` are public. They show the whole API surface; every operation still needs a token. | Keep it for the viva (it's demo value) but document `SPRINGDOC_SWAGGER_UI_ENABLED=false` / `SPRINGDOC_API_DOCS_ENABLED=false` in `.env.example` (relaxed binding, no code change). **Decision Q3.** |
| S-09 | SECURITY | `frontend/src/app/login/page.tsx:113`, `README.md:53`, `TESTING_GUIDE.md:20-25` | The login placeholder `you@blockevidence.local` and the README give out the seeded username pattern. No password is shown anywhere (checked). With one shared password and no rate limiting (S-10), known usernames leave the password as the only barrier. | Placeholder becomes `name@agency.example`; README stops listing seeded emails (they stay in TESTING_GUIDE, which is a local-dev doc). **Decision Q4.** |
| S-10 | SECURITY | `SecurityConfig.java:52` | No rate limiting on `/api/auth/login` (K4 not built; already in KNOWN_GAPS). Online brute force is possible. | Not fixed in code here (a proper limiter needs a dependency, C-04). Mitigate with a strong seed password (S-05) and handle it at Caddy in the VM task. Report only. |
| S-11 | SECURITY | `frontend/src/app/dashboard/**` (10 `console.error(e)` calls) | Logs whole axios error objects to the browser console, and `error.config.headers` includes `Authorization: Bearer <token>`. It's the user's own token in their own browser, but it ends up in screenshots and screen-shares during a demo. | Log `e.message` / status only. |
| S-12 | SECURITY | `application.yml:71`, `CorsProperties.java:15` | CORS defaults to `http://localhost:3000`. If unset in prod this fails closed (the browser blocks the frontend), so nothing leaks, but the demo is broken. | Required in `.env.example`. When the guard flag is true, refuse to start if any allowed origin is not `https://` (catches a forgotten default). Part of **Q7**. |
| N-01 | NICE | `Dockerfile:18-26` | No `HEALTHCHECK` in the image (only in Compose), and no JVM memory setting. Default heap would be 25% of whatever the container sees, uncapped by Compose. | Add `HEALTHCHECK` (same curl). Add `ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"` and `mem_limit: 1536m` on the backend in Compose, so the heap is about 1.1 GB and Fabric keeps the rest of an 8 GB VM. Measure with `docker stats` at rehearsal. |
| N-02 | NICE | `docker-compose.yml` | Default `json-file` logging has no rotation, so logs grow without limit on a long-lived VM. | `logging: {options: {max-size: 10m, max-file: "3"}}` per service. |
| N-03 | NICE | `application.yml`, compose | *Corrected during Step 2:* Spring Boot 4.1.1 already defaults to `server.shutdown=graceful` with a 30 s phase timeout (checked in its configuration metadata). The real gap is Docker's default 10 s stop grace period, which SIGKILLs the JVM partway through that 30 s drain. | Pin both values explicitly in `application.yml` (no behaviour change) and set `stop_grace_period: 40s` on the backend in `docker-compose.prod.yml`. |
| N-04 | NICE | `application.yml:10` | A missing `DB_PASSWORD` already fails startup, but with Spring's generic "Could not resolve placeholder" error. JWT and master key fail with clear messages. | When the guard flag is true, also check `DB_PASSWORD` explicitly and give one clear message. Without the flag, no change. |
| N-05 | NICE | `frontend/src/context/AuthContext.tsx` | No 401 handling or token refresh. After the 15-minute access TTL, pages fail silently until the user logs out and back in, which looks broken mid-viva. | Add an axios response interceptor: on 401, try `/api/auth/refresh` once, else log out. This is a frontend behaviour change. **Decision Q5.** |
| N-06 | NICE | `frontend/lint_log.txt`, `frontend/lint_log_2.txt`, `frontend/src/components/BlockEvidence_Progress_Report.pdf` | Stray committed files: two lint outputs, and a progress-report PDF inside `src/` that nothing imports. | `git rm` the lint logs. Move the PDF to `docs/` (or remove it, your call). Not bundled, so no runtime effect. |
| N-07 | NICE | `application.yml:14-15` | Upload limits are 50 MB file / 52 MB request. Caddy has no default body limit and no default response timeout, so it won't cut uploads or the up to ~75 s Fabric submit+commit. Tomcat's default `max-swallow-size` (2 MB) can reset the connection on an over-limit upload, which the proxy reports as 502 instead of 413. | Verify the over-limit case through Caddy in the VM task. If it shows 502, set `server.tomcat.max-swallow-size: 60MB`. Not changed blind. |
| N-08 | NICE | springdoc | Behind TLS termination, Swagger's generated server URL is `http://…`, so "Try it out" hits mixed-content errors. | Fixed by S-06 (forwarded headers from the trusted proxy). |
| N-09 | NICE | ops | `POSTGRES_PASSWORD` only takes effect when the volume is first created. If the Fabric network is ever recreated while the Postgres volume is kept, the G3 checkpoint points at blocks that no longer exist. | Document both in the VM runbook task. No code change. |
| N-10 | NICE | `chaincode/scripts/*.sh`, `scripts/fabric/*.sh` | `localhost:7050/7051/7054/9051` and `FSAMPLES=/home/debop/...` defaults. These are operator scripts run on the Fabric host, where `localhost` is correct, and `FSAMPLES` is already env-overridable. | Document `FSAMPLES=` for the VM. No code change. |

### Checked and found OK (no action)

| Area | Finding |
|---|---|
| Secrets in tree | None. `.env` and `frontend/.env.local` exist locally but are gitignored and untracked. Postman env ships `REPLACE_ME`. `TestSecrets` generates random keys per run. No PEM blocks or base64 PEM anywhere in tracked files. |
| Secrets in history | None found across all 36 commits (`git log --all -p` grepped for PEM headers and assigned `*_SECRET`/`*_PASSWORD`/`*_KEY` values). Only placeholders like `<the current secret>` ever appear. No `.env`, key, cert or wallet file was ever added. History rewrite not needed. |
| Fail fast | JWT secret (`@NotBlank @Size(min=32)`), master key (`@NotBlank` + 32-byte check in `MasterKey`) and `DB_PASSWORD` (unresolved placeholder) all stop startup. Fabric paths deliberately don't (D-05 adds that, behind the flag). |
| Actuator | Only `health` exposed (`application.yml:29`). Details `when-authorized`, `roles: ADMIN`, verified live in G4 (TEST_CHECKLIST, ADMIN vs anonymous rows). |
| Dockerfile | Multi-stage. Runtime is JRE only, non-root, jar only (no source, no Maven, no `.m2`). Gaps: D-04, N-01. |
| Volumes | `postgres-data` and `ipfs-data` are named volumes, so they survive `down`/`up` (not `down -v`). |
| IPFS `--offline` | Present (C-09). |
| Logging | Every `log.*` call reviewed (25 sites). None logs a token, password, key or evidence content. Token rejection logs only the exception class, wallet failures only the class name, and `JwtProperties.toString()` redacts the secret. No SQL logging; default level INFO. |
| Cookies / HTTPS | No cookies (bearer JWT in `sessionStorage`). CSRF correctly disabled for a stateless API, `allowCredentials(false)`. No backend code assumes `http://`. The only http assumption is the frontend fallback (D-07). |
| CORS | Never `*`. Allow-list driven by env. Methods and headers are explicit. |
| Flyway | V1-V6 need no extensions (no `uuid-ossp`/`pgcrypto`; IDs are app-generated). Baseline run during this audit (`./mvnw -B test`, Testcontainers `postgres:16-alpine`, empty DB): `Successfully applied 6 migrations to schema "public", now at version v6`. Full suite baseline: `Tests run: 255, Failures: 0, Errors: 0, Skipped: 0`, `BUILD SUCCESS`. I'll re-check through `docker compose up` on an empty volume in Step 3. |
| Frontend build | `NEXT_PUBLIC_API_URL=https://api.example.invalid npm run build`: compiled, TypeScript clean, 15 routes, **0 errors**. `npm run lint`: **0 errors**, 9 warnings (unused vars, `<img>`). All API calls go through the single `api` instance in `src/lib/api.ts`. No other axios/fetch base URL and no dead internal links found (every `href` targets an existing route). |

## 2. Environment variables the backend reads

| Variable | Secret | Default | In `.env.example` today | Behaviour if missing |
|---|---|---|---|---|
| `DB_PASSWORD` | yes | none | yes | startup fails (generic message, N-04) |
| `BLOCKEVIDENCE_JWT_SECRET` | yes | none | yes | startup fails, clear message |
| `BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY` | yes | none | yes | startup fails, clear message |
| `BLOCKEVIDENCE_DEV_SEED_PASSWORD` | yes | none in app; **`demo-password-change-me` in Compose** (S-04) | yes | app: seeds nobody (warn) |
| `FABRIC_WALLET_PASSPHRASE` | yes | empty | **no** | wallet keys treated as unencrypted |
| `DB_URL` | no | `jdbc:postgresql://localhost:5432/blockevidence` | no (Compose sets it) | local default |
| `DB_USER` | no | `blockevidence` | no | default |
| `SERVER_PORT` | no | `8080` | no | default |
| `JWT_ACCESS_TTL` / `JWT_REFRESH_TTL` | no | `15m` / `7d` | no | default |
| `IPFS_API_URL`, `IPFS_TRANSFER_TIMEOUT`, `IPFS_LOOKUP_TIMEOUT` | no | `http://localhost:5001`, `60s`, `10s` | no | default |
| `FABRIC_CHANNEL`, `FABRIC_CHAINCODE`, `FABRIC_MSP_ID` | no | `crimechannel`, `evidence`, `Org1MSP` | no | default |
| `FABRIC_PEER_ENDPOINT`, `FABRIC_PEER_HOST_ALIAS` | no | `localhost:7051`, `peer0.org1.example.com` | no | default (wrong in a container, D-03) |
| `FABRIC_TLS_CERT_PATH`, `FABRIC_CERT_PATH`, `FABRIC_KEY_PATH`, `FABRIC_WALLET_DIR` | paths to secrets | empty | **no** | app starts, ledger 503 / writes 403 (D-05) |
| `BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS` | no | `http://localhost:3000` | **no** | frontend blocked in prod (S-12) |
| `UPLOAD_MAX_FILE_SIZE` / `UPLOAD_MAX_REQUEST_SIZE` | no | `50MB` / `52MB` | no | default |
| `SPRING_PROFILES_ACTIVE` | no | none (Compose hardcodes `dev,memory-ledger`) | no | no seeder, Fabric ledger |
| *new:* `BLOCKEVIDENCE_REQUIRE_REAL_LEDGER`, `BLOCKEVIDENCE_TRUSTED_PROXIES` | no | `false` / empty | n/a | guard off / XFF ignored |
| Frontend `NEXT_PUBLIC_API_URL` | no | `http://localhost:8080` (D-07) | `frontend/.env.local.example` | see D-07 |

No secret has a default in the application itself; the only secret default anywhere is the Compose seed password (S-04).

## 3. Spring profiles

| Profile | What it turns on | Deployed? |
|---|---|---|
| *(default, none)* | `FabricLedgerService`, `FileWalletIdentityStore`, `WalletHealthIndicator`, `EventSyncListener` + `EventSyncHealthIndicator` (all `@Profile("!memory-ledger")`). No users seeded. | Fabric beans: yes |
| `dev` | `DevUserSeeder` only (`application-dev.yml` binds the seed password). Nothing else is dev-specific. | **Yes, required**: without A4 it's the only way users exist. The name is misleading but harmless; renaming would ripple into every doc/script, so I'm not proposing it. |
| `memory-ledger` | `InMemoryLedgerService` instead of all the Fabric beans above. No persistence. | **Never**. Enforced by D-05. |

## 4. Decisions I need from you

| # | Question | My default |
|---|---|---|
| Q1 | Prod settings in a separate `docker-compose.prod.yml` override (`docker compose -f docker-compose.yml -f docker-compose.prod.yml up`), leaving the base file as today's local memory-ledger demo? Or one env-driven file? | **Override file.** Local `docker compose up` stays identical, and prod can't inherit `memory-ledger` by accident. |
| Q2 | Seed password: make it required in Compose (local first run needs it in `.env`), plus a ≥16-character minimum enforced only when `BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true`? Keep one shared password (no per-role passwords)? | **Yes / yes, keep shared.** Per-role passwords would change seeder behaviour. |
| Q3 | Swagger UI on the public server: on (viva demo value) or off? | **On**, with the off-switch documented. |
| Q4 | Generic login placeholder, and remove seeded emails from README (keep them in TESTING_GUIDE)? | **Yes** |
| Q5 | Frontend 401 → refresh-once-then-logout interceptor (frontend behaviour change)? | **Yes**, separate commit |
| Q6 | Real client IP via Tomcat `RemoteIpValve` with an explicit trusted-proxy env var (off unless set), not a hand-written XFF parser? | **RemoteIpValve** |
| Q7 | Guard scope when the flag is true: memory-ledger active, Fabric not configured, wallet dir unset, any Fabric path missing or unreadable, CORS origin not https, seed password <16 or missing, DB_PASSWORD missing. All of it, or just the first two (the literal §2.4 ask)? | **All**: one flag means "this is the public deployment" |
| Q8 | Stray files (N-06): delete lint logs, move the progress-report PDF to `docs/`? | **Yes** |

Out of scope for this task, carried to the VM task: Caddyfile, Azure NSG, `/opt/blockevidence` layout, `fabric_test` bring-up, the rehearsal (DEPLOY-Q1).

## 5. Ops notes for the VM task (what the server needs; nothing here is automated yet)

**Must be set on the server** (`.env`, root-owned, `chmod 600`, outside any web root; generate there, never copy local values):
`DB_PASSWORD`, `BLOCKEVIDENCE_JWT_SECRET`, `BLOCKEVIDENCE_ENCRYPTION_MASTER_KEY` (back it up off the VM: losing it loses
every encrypted file), `BLOCKEVIDENCE_DEV_SEED_PASSWORD` (>=16 chars), `BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS` (exact
`https://<project>.vercel.app`), `FABRIC_HOST_DIR`, and `FABRIC_WALLET_PASSPHRASE` only if the wallet is encrypted.
Vercel: `NEXT_PUBLIC_API_URL=https://<backend domain>`. Run with
`docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build`.

- **Demo-only login model.** All six seeded roles, ADMIN and JUDGE included, share ONE password. Anyone who has it can sign in as
  any role. This is acceptable for a viva demo only. Per-user passwords come with A4 (admin user management, not built). The
  seeded login names are documented in TESTING_GUIDE.md, and login has no rate limiting (K4).
- **Passwords apply only on first creation.** `POSTGRES_PASSWORD` takes effect when the postgres-data volume is created, and
  the seed password when a user is first seeded. Changing either later needs an `ALTER USER` / password-hash update
  (TESTING_GUIDE has the SQL).
- **Fabric material**: copy only `tls/ca.crt`, `service/signcerts/`, `service/keystore/` and `wallet/` into `FABRIC_HOST_DIR`
  (never the whole `organizations/` tree). Then `chgrp -R 10001` and `chmod -R g+rX`, with keys at 0640. Run
  `enroll_users.sh` with `WALLET_DIR=$FABRIC_HOST_DIR/wallet PG_CONTAINER=<project>-postgres-1 FSAMPLES=<fabric-samples path>`
  AFTER the first boot has seeded the users (wallet entries are keyed by user id).
- **Order**: Fabric up (`fabric_test` network exists) -> stack up (guard fails until the Fabric material exists, by design) ->
  users seeded -> `enroll_users.sh` -> writes work.
- **If the Fabric network is ever recreated** while the Postgres volume is kept, the G3 checkpoint points at blocks that no
  longer exist and the projections are stale. Recreate both together.
- **Caddy** joins the `edge` network with the fixed address `172.30.0.10` and proxies to `http://backend:8080`. That address is
  the only trusted `X-Forwarded-For` source (`BLOCKEVIDENCE_TRUSTED_PROXIES`). Never widen it. Over-limit uploads already
  return 413 through Caddy (TEST_CHECKLIST DR.4). Re-check over TLS.
- **Swagger UI** stays public (every API call still needs a token). To turn it off: `SPRINGDOC_SWAGGER_UI_ENABLED=false`,
  `SPRINGDOC_API_DOCS_ENABLED=false`.
- **Operator scripts** (`chaincode/scripts/*`, `scripts/fabric/*`) use `localhost:705x/7054/9051`, which is correct on the
  Fabric host. Set `FSAMPLES=` to the VM's fabric-samples path.
- **After first boot, check:** `docker stats` (backend capped at 1536m, ~1.1 GB heap), and that audit rows show real client
  IPs, not a Docker gateway address.
- **Public history**: `frontend/src/components/BlockEvidence_Progress_Report.pdf` was committed in `2678896` (2026-09-23),
  which is on `origin/main`. **Removed from every local commit on 2026-12-14** with `git filter-repo --invert-paths`, at the
  owner's request (see ROLLBACK.md and TEST_CHECKLIST DR.9). It stays public until the owner force-pushes, and copies
  already cloned or cached by GitHub (old SHAs, forks) are not affected by a force-push.

