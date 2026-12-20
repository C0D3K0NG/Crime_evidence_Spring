# Case records scoped (retest follow-up 2, A5 follow-up, D-116)

## Found
After security review 2, evidence was scoped, but a FORENSIC_ANALYST on no team still got every case from GET
/api/cases and GET /api/cases/{id}: title, description, lead and team. This was the gap D-111 had accepted.

## Built
- **Backend:**
  - `CaseService.SEES_ALL_CASES` = AUDITOR, JUDGE, ADMIN (PROSECUTOR removed by the revision below), plus `canSee` (lead, creator or team member).
  - `loadVisible`: 404 with the same body as a missing case, plus an ACCESS_DENIED audit row on `case:<id>`.
  - `CaseFileRepository.findVisibleTo` (JPQL with EXISTS on case_members).
  - The list, detail and case-evidence reads go through it.
- **Frontend:** `seesAllCases` in `lib/permissions.ts`. The cases list says "You are not on any case team yet." and the
  detail page says "Case not found, or you are not on its team." for scoped roles. No other page lists cases. Evidence
  registration takes a typed case number, so it is unaffected.

## What went wrong on the way
- **The earlier A5 matrix test failed once:** `receiver case evidence: [] (want [EV-…])`. The pending receiver (a
  FORENSIC_ANALYST off the team) now gets 404 for the whole case, so its evidence list is 404 too. They still reach their
  item directly and through search. The test now expects 404 there for the two scoped users off the team.
- **My first version of the new test compared `$.code`,** which the ApiError format does not have (the field is
  `error`). Both sides were empty, so the check passed without testing anything. It was fixed to compare `error` and
  assert `NOT_FOUND`.

## Verified
```
./mvnw test -Dtest='CaseRecordScopeIntegrationTest,CaseServiceTest,Phase3ControllersTest,CaseScopedReadIntegrationTest'
Tests run: 9  ... Phase3ControllersTest
Tests run: 1  ... CaseRecordScopeIntegrationTest
Tests run: 12 ... CaseServiceTest            (before the 2 new unit tests)
Tests run: 1, Failures: 1 ... CaseScopedReadIntegrationTest   (the expected receiver change above)
-> after updating it:
./mvnw test -Dtest='CaseScopedReadIntegrationTest'   Tests run: 1, Failures: 0  BUILD SUCCESS
./mvnw test -Dtest='CaseServiceTest'                 Tests run: 14, Failures: 0 BUILD SUCCESS
./mvnw test -Dtest='...,CaseRecordScopeIntegrationTest'  Tests run: 1, Failures: 0 (with the `error` field fix)
```
- **The matrix test** covers every system role, with one user on the team and one off it, plus the lead. Each is checked
  on list membership, GET /{id} and GET /{id}/evidence. It also checks that the out-of-scope 404 matches the missing-case
  404 and that the ACCESS_DENIED row exists.
- **Unit tests:** a failing audit write still gives 404; scoped roles use `findVisibleTo`; a null user sees nothing.

**Live, on a local backend** (case created by the PROSECUTOR, led by the COLLECTOR):
```
forensic-analyst  list=0  GET /{id}=404
collector         list=1  GET /{id}=200
prosecutor        list=1  GET /{id}=200
judge             list=1  GET /{id}=200
auditor           list=1  GET /{id}=200
admin             list=1  GET /{id}=200
analyst 404:  {"status":404,"error":"NOT_FOUND","message":"Case 7c249058-… does not exist",...}
missing 404:  {"status":404,"error":"NOT_FOUND","message":"Case 00000000-… does not exist",...}
ACCESS_DENIED rows for case:7c249058-…: 2
```
In the browser, the analyst's cases page showed "You are not on any case team yet." with no New Case button, and the
case URL showed "Case not found, or you are not on its team." Both had 0 CSP violations.

## Revision: PROSECUTOR scoped too (owner decision, same day)
- `SEES_ALL_CASES` is now AUDITOR, JUDGE and ADMIN; the frontend `seesAllCases` matches.
- The MANAGE_CASES writes (PUT, add member, remove member) now call `loadVisible`, so an off-team prosecutor gets 404.
- Denials use `AuditService.recordDeniedIndependently` (REQUIRES_NEW), so the audit row survives the write
  transaction's rollback.

**Tests:**
- `CaseRecordScopeIntegrationTest`: PROSECUTOR moved to the scoped side of the matrix. An off-team prosecutor's PUT, POST
  member and DELETE member all return 404, the case is unchanged, and at least 4 ACCESS_DENIED rows exist for that user
  (2 reads in the matrix + 3 writes = 5; without REQUIRES_NEW the 3 write rows would roll back, leaving 2).
- `CaseScopedReadIntegrationTest`: the custodian and the outsider prosecutor now get 404 on the case's evidence list.
- `CaseServiceTest`: all three scoped roles use `findVisibleTo`; the three oversight roles use the full list.

```
./mvnw test -Dtest='CaseServiceTest,CaseRecordScopeIntegrationTest,CaseScopedReadIntegrationTest,Phase3ControllersTest,EvidenceRegistrationIntegrationTest'
Tests run: 9  Phase3ControllersTest / 1 CaseRecordScopeIntegrationTest / 1 CaseScopedReadIntegrationTest /
           3  EvidenceRegistrationIntegrationTest / 14 CaseServiceTest
Tests run: 28, Failures: 0, Errors: 0, Skipped: 0   BUILD SUCCESS
```
