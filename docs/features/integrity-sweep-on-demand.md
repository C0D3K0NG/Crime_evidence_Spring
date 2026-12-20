# Integrity sweep: startup run and on-demand run (retest follow-up 3, D-117)

## Found
After a deploy, /actuator/health showed `integritySweep` UNKNOWN for up to 6 hours. The first run came only after the
initial delay (10m), and an operator had no way to run one sooner.

## Built
- **First run** 2 minutes after start: the `initial-delay` default changed in the properties, application.yml, the
  `@Scheduled` fallback and `.env.example`.
- **`IntegritySweepService`:** an `AtomicBoolean running`, `startInBackground()` running on its own single daemon thread,
  and `isRunning()`. `runGuarded()` skips while another run holds the flag.
- **`POST /api/admin/integrity/run`** (`Permissions.RUN_INTEGRITY_SWEEP`, ADMIN): 202 `{"status":"STARTED"}`, or 409
  `SWEEP_RUNNING`. Each accepted run writes an INTEGRITY_SWEEP_REQUESTED audit row through the new
  `AuditService.recordAction`.
- **Frontend:** `components/dashboard/IntegrityCard.tsx` on the ADMIN dashboard shows the last run, the result, item counts
  and problem lists, plus the "Run integrity check now" button. After a 202 it polls GET /api/admin/integrity and toasts
  the result.

## What went wrong on the way
- **ESLint (react-hooks/immutability) rejected a self-recursive `useCallback` poll.** It was rewritten as a loop inside the
  click handler.
- **The slice test first asserted `$.code`.** The ApiError field is `error`; the status codes were already right (409 x3,
  then 429).

## Verified
```
./mvnw test -Dtest='AdminIntegrityControllerTest,IntegritySweepServiceTest,CaseRecordScopeIntegrationTest'
Tests run: 4,  Failures: 0 ... AdminIntegrityControllerTest   (202 + audit; 409 not audited; 5 other roles 403, anonymous 401; 4th call in the window 429 + Retry-After)
Tests run: 13, Failures: 0 ... IntegritySweepServiceTest      (+3: returns at once / refuses a second / timer skips meanwhile / reports after; a failure releases the flag; a held lock is a quiet skip)
./mvnw test -Dtest='IntegritySweepIntegrationTest'
Tests run: 1, Failures: 0  BUILD SUCCESS                   (real thread + real advisory lock: 202, then a newer report within 30 s, audit row)
```

**Live, local backend started with `BLOCKEVIDENCE_INTEGRITY_SWEEP_INITIAL_DELAY=20s`:**
```
health integritySweep: {"status":"UP","details":{"lastRunAt":"2026-12-20T15:09:24Z","result":"CLEAN","itemsChecked":0,...,"orphanPins":7}}
POST /run as ADMIN -> 202 {"status":"STARTED"}
POST /run again    -> 202   (a 0-item sweep finishes in ~50 ms, so the 409 cannot be raced live; the unit and slice tests prove it)
POST /run as AUDITOR -> 403
```
The 7 orphan pins are the local IPFS node's pins from earlier local data, unknown to the throwaway database. They were
reported and not removed.

**Browser:**
- As ADMIN, the card showed "Last run 8:39:39 PM: CLEAN". Clicking changed the button to "Checking...", the toast "Integrity
  check clean: 0 of 0 items verified." appeared, and the card moved to "Last run 8:47:01 PM".
- As FORENSIC_ANALYST, there was no card and no button.
- 0 CSP violations.
