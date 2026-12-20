# Content-key access gaps (live audit 2026-12-20, F2/F3 + E2 + B5)

**Found (live):**
- (a) A case's creator was not on the team, so they could not decrypt its evidence.
- (b) A FORENSIC_ANALYST could mark evidence ANALYZED but could not read or download it.
- (c) A JUDGE decided disposals without being able to read the description.

**Scoping:** reading `CaseService.addMember` showed (b) was not a missing re-wrap. Adding a member already re-wraps every linked item's key (F3, `ContentKeyService.reWrapForNewUser`); the audit's analyst had simply never been added. `reWrapForNewUser` recovers the key from ANY holder's wrapped copy, not only the acting user's. I asked the owner, who chose: **keep any-holder** (it allows a key-less PROSECUTOR/ADMIN team manager to grant access), and **skip ADMIN creators** (ADMIN has no evidence permissions, and a team seat would hand it every key of the case).

## Built (D-108)
- `CaseService.create`: a PROSECUTOR creator is added as CaseRole PROSECUTOR, unless they are also the lead (one row only). ADMIN is never added.
- `addMember`: unchanged, and a new regression test pins the re-wrap.
- `EvidenceService.requestDisposal`: after the ledger accepts, it calls `reWrapForNewUser` for every `UserRepository.findByRoleAndEnabledTrue(JUDGE)`. This is best-effort and never throws. A refused request (ledger error) wraps nothing.
- Unchanged: `ContentKeyService.unwrap` returning empty means "not authorised to decrypt" (403 KEY_NOT_AUTHORISED on download, metadata hidden on GET). No path grants a key without a stored wrapped copy.

## Verified
```
./mvnw test -Dtest='CaseServiceTest,EvidenceServiceTest,EvidenceServiceRetryTest,LifecycleServicesTest'
[INFO] Tests run: 12 ... CaseServiceTest      (aProsecutorWhoCreatesACaseJoinsItsTeam..., aProsecutorWhoNamesThemselvesLeadIsOnTheTeamOnce,
                                               anAdminWhoCreatesACaseIsNotAddedToItsTeam, addingAMemberReWrapsTheContentKeyOfEveryLinkedEvidenceItemForThem)
[INFO] Tests run: 30 ... EvidenceServiceTest  (requestingDisposalWrapsTheContentKeyForEveryEnabledJudge..., aRefusedDisposalRequestWrapsNothing,
                                               theUnavailableReasonSeparatesNoKeyFromStorageTrouble)
[INFO] Tests run: 59, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS

./mvnw test -Dtest='EvidenceRegistrationIntegrationTest'     (Testcontainers Postgres, real RSA keys, in-memory ledger)
  contentKeyAccessFollowsCaseCreationTeamMembershipAndDisposalRequests:
   the prosecutor creator is on the team -> the analyst gets NO_KEY + 403 on the file -> added as member -> readable
   -> the judge gets NO_KEY -> disposal requested -> the judge can read + file 200 -> /api/users has only id/name/role
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
Live (local backend, throwaway DB):
- Case LA-2026-1 created by the prosecutor with lead = collector: members `[LEAD_OFFICER collector, PROSECUTOR prosecutor]`.
- The judge on EV-c4e8… before the disposal request saw `metadataAvailable=False NO_KEY`; after it, `True Knife photo`.
- In the browser, the prosecutor added the analyst through the dropdown, and the analyst then read "Seized phone image" (it was NO_KEY before).
