# C5: scheduled integrity and sync sweep (security review 2, item 2, D-112)

## Scope
A scheduled job:
- re-runs GET /verify's check for every item;
- repairs a projection that differs from the ledger;
- lists orphan IPFS pins without unpinning them;
- runs under a Postgres advisory lock;
- puts its latest result in /actuator/health;
- has an ADMIN-only GET /api/admin/integrity.

## What was built
- **`integrity/` package:**
  - `IntegritySweepService`, `IntegritySweepReport`, `IntegritySweepProperties`;
  - `SweepLock` + `PostgresAdvisoryLock`;
  - `IntegritySweepScheduling` (the only `@EnableScheduling`);
  - `IntegritySweepHealthIndicator`.
- **Endpoint:** `controller/AdminIntegrityController` + `Permissions.VIEW_INTEGRITY_REPORT`.
- **Supporting methods:** `IpfsClient.listPins` (Kubo `pin/ls?type=recursive`), `AuditService.recordSystem`,
  `NotificationService.notifyIntegrityAlert`, `EvidenceProjectionRepository.forceResync`, and the AuditActions
  INTEGRITY_ALERT and PROJECTION_RESYNCED.
- **Config:** `blockevidence.integrity-sweep.*` (env `BLOCKEVIDENCE_INTEGRITY_SWEEP_ENABLED`, `_INTERVAL`, `_INITIAL_DELAY`),
  passed through in docker-compose.prod.yml and listed in .env.example. Off in tests via
  `src/test/resources/config/application.properties`.

## What didn't work first time
- **Unit test, drift case:** an item with no projection row was not swept. The sweep finds items through the projection
  and the case links (the chaincode has no list-all), so the test now gives it a case link, which matches production,
  where every item is linked at registration (E3).
- **Integration test:** a generics error (`runExclusively` inferred the wrong T) was fixed with an explicit type witness.

## Verified (commands and actual output)
```
./mvnw test -Dtest='IntegritySweepServiceTest'
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0
./mvnw test -Dtest='IntegritySweepIntegrationTest,HttpIpfsClientTest'
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 32.50 s -- in ...IntegritySweepIntegrationTest
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 3.478 s -- in ...HttpIpfsClientTest
[INFO] BUILD SUCCESS
```

**Unit tests** cover:
- a clean system;
- a tampered file: alerts every AUDITOR and ADMIN plus an audit row, only once over two sweeps, and stays in each report;
- lost content gives NOT_FOUND;
- drift and a missing row lead to a forced re-sync plus a PROJECTION_RESYNCED audit row;
- orphans are reported and never unpinned;
- an earlier version's CID is not counted as an orphan;
- a DB row with no ledger record;
- a node outage makes the run INCOMPLETE and skips the orphan check;
- a held lock means the run is skipped;
- health is UNKNOWN, then UP with the result.

**Integration test** (real Postgres) covers:
- the lock refuses a nested run on a second session;
- tamper, drift and an orphan are all found;
- the row is forced back from version 9 to 1;
- TAMPER_ALERT rows exist for the admin and the auditor, plus INTEGRITY_ALERT and PROJECTION_RESYNCED audit rows;
- the health component shows UP / ALERTS / tampered=1 for ADMIN and is hidden from anonymous callers;
- /api/admin/integrity returns 200 for ADMIN and 403 for AUDITOR.
