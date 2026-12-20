# K2 follow-up — Swagger UI / OpenAPI off in production (live audit 2026-12-20)

**Found:** https://api.blockevidence.me/swagger-ui/index.html and /v3/api-docs were publicly reachable. Production runs the `dev` profile (the dev seeder needs it), so a dev-only setting alone would not have turned them off there.

**Chosen (D-106):** disabled by default, enabled for local dev, with one switch that is independent of the profile:
- `application.yml`: `springdoc.api-docs.enabled` / `swagger-ui.enabled` = `${BLOCKEVIDENCE_API_DOCS_ENABLED:false}`
- `application-dev.yml`: the same keys = `${BLOCKEVIDENCE_API_DOCS_ENABLED:true}` (local `dev` keeps Swagger)
- `docker-compose.prod.yml`: `BLOCKEVIDENCE_API_DOCS_ENABLED: ${BLOCKEVIDENCE_API_DOCS_ENABLED:-false}`, so prod is off even though it runs `dev`, and the seeder is unaffected.
- `.env.example`: the old `SPRINGDOC_*` hint never reached the container. It is replaced by the real variable.

Rejected: ADMIN-only Swagger. It would mean a security rule on static UI resources and a logged-in browser session the UI cannot hold (we use bearer tokens in sessionStorage). The docs reveal the attack surface without adding anything an admin needs in production, and the Postman collection (`postman/`) and the root README API table cover the API offline, and local dev keeps Swagger.

## Verified
```
./mvnw test -Dtest='ForwardedClientIpIntegrationTest*'
  Defaults.swaggerAndApiDocsAreOffByDefault  -> /v3/api-docs 404, /swagger-ui/index.html 404, /swagger-ui.html 404
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0
```
Live, local backend with `SPRING_PROFILES_ACTIVE=dev,memory-ledger BLOCKEVIDENCE_API_DOCS_ENABLED=false` (the prod combination): all three paths returned 404 and the dev seeder still seeded its 6 users (GET /api/users returned 6).
To turn it on for a demo: `BLOCKEVIDENCE_API_DOCS_ENABLED=true` in the server's `.env`, then recreate the backend container.
