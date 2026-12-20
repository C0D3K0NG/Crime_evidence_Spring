# A5: case-scoped read access (security review 2, item 1, D-111)

## How it was found and scoped
The security review (BOLA): any authenticated role could read any item's ledger fields by id, and lists, the dashboard,
the activity feed and notifications showed everything. FEATURE_LIST A5 says AUDITOR and JUDGE are read-only oversight
roles. ADMIN keeps reading ledger fields (and still never content).

## What was built
- `service/EvidenceAccessService`: `canRead`, `requireReadable` (404 + ACCESS_DENIED audit) and `scopeFor`.
- Every per-item read and write path calls it (FLOW.md §24).
- Lists use the scope:
  - SearchService through `EvidenceProjectionSpecifications.within`;
  - CaseService.evidence through `findReadable`;
  - DashboardService, ActivityService and NotificationService through new `...In` repository queries.
- Frontend: `seesAllEvidence` in `lib/permissions.ts`. The evidence page's 404 text tells a scoped user the item may be
  outside their cases.

## What was tried and what didn't work
- An `@PostAuthorize` approach was dropped: it runs after the ledger and IPFS work, and it cannot filter pages.
- The first full run had 1 failure:
  `EvidenceRegistrationIntegrationTest.contentKeyAccessFollowsCaseCreationTeamMembershipAndDisposalRequests:209 Status expected:<200> but was:<404>`.
  This was intended: last session's test read as a non-member analyst. Under A5 that read is now 404 for both the record
  and the file. The NO_KEY assertion moved to the judge, who sees every item but has no key until a disposal is requested.

## Verified (commands and actual output)
```
./mvnw test -Dtest='EvidenceAccessServiceTest'
[INFO] Tests run: 30, Failures: 0, Errors: 0, Skipped: 0
./mvnw test -Dtest='CaseScopedReadIntegrationTest'
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 45 s
./mvnw test -Dtest='LifecycleServicesTest'
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0
./mvnw test -Dtest='CaseServiceTest,EvidenceControllerTest,Phase3ControllersTest,SecurityAndErrorFormatTest'
[INFO] Tests run: 51, Failures: 0, Errors: 0, Skipped: 0
```

What the integration matrix covers, on real Postgres:
- **Users:** collector, member analyst, pending receiver, accepted custodian, outsider analyst, outsider prosecutor,
  judge, auditor, admin.
- **Endpoints:** /{id}, /history, /chain-of-custody, /verify, /report, /by-cid, /versions/{v} and /file. Each user gets
  200 or 404 as the rule says; /file is 200 or 403 when in scope (the key decides).
- **Lists:** search, the case evidence list, activity and the dashboard total match each user's scope exactly.
- **Writes and side effects:**
  - an outsider's status write gives 404 and leaves the version unchanged;
  - an ACCESS_DENIED audit row is written;
  - a receiver who rejects still sees the item (F3 key);
  - removing a member gives that member 404.

Mutation check: adding FORENSIC_ANALYST to SEES_ALL made the matrix fail ("outsiderAnalyst GET /{id} ... 200 (want 404)").
The file was then restored from a backup and the restore confirmed with grep.

## Demo-flow impact
- A JUDGE deciding a disposal is unaffected (sees all).
- A PROSECUTOR who is not on the case team can no longer see that case's items or request their disposal. Add them to
  the team first: case creators join automatically (D-108).
- A FORENSIC_ANALYST must be on the case (or hold the item) to see it or mark it ANALYZED.
- Scoped roles' dashboard and activity counts are lower than before.
