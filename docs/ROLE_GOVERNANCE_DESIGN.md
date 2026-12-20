# Role governance design: one account per person, quorum-approved roles, recorded on the ledger

Status: **PHASE 0, DESIGN.** D-118 to D-122 were ACCEPTED by the owner on 2026-12-20 (answers to the first round of open
questions, recorded in §11.1). D-123 (rule refinements found by the feasibility check) was ACCEPTED on 2026-12-20 (§11.2).
D-124 (three gaps found by the re-run in §13.4) was ACCEPTED on 2026-12-20 (§11.3). **The design is final;** the last
check (§13.5) has no failing rows. Nothing here is built, and Phase 1 has not started. Branch: `design/role-governance`.

Builds on:
- `docs/A2_IDENTITY_DESIGN.md`: per-user certificates carrying `role` and `hf.EnrollmentID`.
- `docs/CHAINCODE_DESIGN.md`: the error codes and role table.
- CONSTRAINTS C-02, C-05, C-06 and C-08.
- KNOWN_GAPS (A4 user management is not built).

## 0. The problem and the idea, in five lines

1. Today there is one seeded login per role (`collector@...`, `judge@...`). Whoever knows a password *is* that role, and
   nobody can tell which person acted.
2. Roles come from `users.role` in Postgres and from a certificate attribute the registrar sets. Either one person with
   DB write access or the registrar alone can make someone a JUDGE.
3. **The idea:**
   - every person gets their own account;
   - a role is granted only when an M-of-N quorum of independent, already-trusted people approve it;
   - every proposal, vote, outcome, suspension and revocation is a ledger transaction signed by the person doing it.
4. **The enforcement point is the chaincode:** an evidence write is accepted only if the signer holds an ACTIVE grant on
   the ledger for the role in their certificate. A certificate or a DB row alone is no longer enough.
5. **What it cannot fix while the backend holds everyone's signing key (C-08):** a compromised backend can cast everyone's
   votes. §10 is explicit about this.

## 1. Orgs, roles, designations and quorum rules

### 1.1 Concepts (owner answers 1, 3, 6)

**Orgs and the role tied to each.** One role per person, and each role belongs to exactly one org, so the org follows
from the role and the chaincode refuses any grant whose (role, org) pair is not in this table:

| Org | Role | Designation available |
|---|---|---|
| POLICE | COLLECTOR | `SENIOR` (senior police officer) |
| LAB | FORENSIC_ANALYST | `HEAD` (lab head) |
| PROSECUTION | PROSECUTOR | `HEAD` (head of prosecution) |
| COURT | JUDGE | none |
| OVERSIGHT | AUDITOR | `HEAD` (oversight head) |
| IT | ADMIN | none |

**Grant:** "person P holds role R (in its org), with designation D or none". One ACTIVE or SUSPENDED grant per person.
Designations are a flag on the grant, not a second role.

**Org lead:** a holder of `SENIOR`@POLICE or `HEAD`@LAB / PROSECUTION / OVERSIGHT. The rules below say "lead of org X".
Judges are not leads: COURT has no designation, and a judge counts in rules as a judge.

**Eligibility predicate:** `{role?, org?, lead?}`. The voter's current ACTIVE grant must match it.

**Designations** are fixed at genesis (answer 3). After that, adding or removing one is a `DESIGNATION` proposal decided
by quorum, like a role.

### 1.2 The rules (versioned on-ledger configuration `GOVCONFIG`, D-119)

Each rule is a list of **slots**, each filled by distinct approvers, plus optional `distinctOrgs`, a `rejectThreshold` and
a deadline. Values marked † come from D-123 (ACCEPTED 2026-12-20); everything else follows the first-round answers.

| Kind | Who may propose | Approvers needed | Reject at | Deadline |
|---|---|---|---|---|
| GRANT COLLECTOR | ADMIN, or a POLICE lead | 2 POLICE leads | 2 | 7 days |
| GRANT FORENSIC_ANALYST | ADMIN, or the LAB lead | 1 LAB lead + 1 POLICE grant holder (any) | 1 | 7 days |
| GRANT PROSECUTOR | ADMIN, or the PROSECUTION lead | 1 PROSECUTION lead + 1 judge | 1 | 7 days |
| GRANT JUDGE † | an existing JUDGE only | 2 judges + 1 lead of another org (non-COURT) | 1 | 7 days |
| GRANT AUDITOR | a JUDGE, or the OVERSIGHT lead | 1 judge + 1 LAB lead | 1 | 7 days |
| GRANT ADMIN | leads of **two different orgs** (a proposer plus a co-sponsor, §1.3 rule 9) | 3 leads or judges from 3 different orgs | 1 | 7 days |
| DESIGNATION add or remove (SENIOR@POLICE, HEAD@LAB, HEAD@PROSECUTION, HEAD@OVERSIGHT) † | a judge, or a lead of another org | 1 judge + 1 lead of an org other than the subject's and other than COURT † | 1 | 7 days |
| REVOKE (any grant) † | anyone eligible to approve it | 3 leads or judges from at least 2 different orgs † | 1 | 72 h |
| REINSTATE (a suspended grant) † | anyone eligible to approve it | same as REVOKE † | 1 | 7 days |
| SUSPEND a non-judge | a judge | 2 judges | 1 | 24 h voting window; **takes effect the moment the quorum is reached** (answer 11) |
| SUSPEND a judge † | a judge | 1 other judge + 1 lead of a different org | 1 | 24 h, immediate on quorum |

All REVOKE, SUSPEND and designation-removal outcomes are also subject to the depletion guard (§1.3 rule 15).
| CONFIG (change any of these rules) | a lead or a judge | 3 leads or judges from 3 different orgs | 1 | 14 days |
| DISPOSAL (Phase 5) | n/a: the item's RequestDisposal is the proposal | N distinct judges, **N configurable, default 2** (answer 8) | 1 (any judge's RejectDisposal) | until decided, as today |

The rules are stored in `GOVCONFIG` as JSON, for example:

```json
{ "version": 1,
  "rules": {
    "GRANT:JUDGE": { "proposers": [{"role": "JUDGE"}],
                     "slots": [{"count": 2, "eligible": [{"role": "JUDGE"}]}],
                     "rejectThreshold": 1, "deadlineHours": 168 },
    "GRANT:ADMIN": { "proposers": [{"lead": true}], "sponsors": {"count": 2, "distinctOrgs": true, "eligible": [{"lead": true}]},
                     "slots": [{"count": 3, "eligible": [{"lead": true}, {"role": "JUDGE"}]}],
                     "distinctOrgs": 3, "rejectThreshold": 1, "deadlineHours": 168 },
    "DISPOSAL":    { "slots": [{"count": 2, "eligible": [{"role": "JUDGE"}]}] } } }
```

### 1.3 Rules the chaincode enforces whatever the configuration says (they cannot be configured away)

1. **No self-vote, no self-proposal, no self-sponsoring.** The subject of a proposal can do none of the three.
2. **No double vote.** One vote per voter per proposal (key `VOTE~p~voter`). A vote cannot be changed.
3. **The proposer cannot be the only approver.** An APPROVED outcome needs at least one approver other than the proposer
   and any co-sponsor.
4. **Slots fill deterministically.** Each approving vote goes to the first open slot its voter is eligible for, in rule
   order. A voter fills at most one slot. `distinctOrgs: n` means the counted approvers' grants span at least n orgs.
5. **Only eligible people can vote,** rejections included. Ineligible votes are refused (`FORBIDDEN_ROLE`).
6. **Rejection** happens as soon as eligible REJECT votes reach `rejectThreshold`.
7. **Expiry.**
   - `deadline = createdAt + deadlineHours`.
   - A vote with a transaction timestamp after the deadline is refused.
   - Anyone with an ACTIVE grant may call `ExpireProposal` once the deadline has passed.
   - A proposal can never be approved after its deadline.
8. **One open proposal per (subject, kind).**
9. **Co-sponsorship (ADMIN grants).** A proposal whose rule has `sponsors` starts in state AWAITING_SPONSOR. Votes are
   refused until co-sponsors bring the sponsor count to the required number, from distinct orgs. The deadline runs from
   creation, so an unsponsored proposal expires.
10. **ADMIN can never propose, sponsor or vote on JUDGE, AUDITOR or ADMIN grants** (answer 2). This is hard-coded,
    independent of `proposers`, so no config change can give ADMIN that power.
11. **Configuration floor** (answer 4). `ProposeConfig` is refused, and so is any config being applied, if:
    - any rule's approvals add up to fewer than 2;
    - any rule's slots could be filled by the subject (the hard rule 1 above cannot be relaxed, and a config that tried
      would be refused rather than ignored);
    - a required kind is missing;
    - an ADMIN proposer predicate covers JUDGE, AUDITOR or ADMIN;
    - a (role, org) pair falls outside the §1.1 table.
12. **Config is frozen per proposal.** A proposal is decided by the `GOVCONFIG` version it was created under.
13. **Voiding on suspension or revocation** (answer 5). In the transaction that moves a grant to SUSPENDED or REVOKED:
    - every vote that person cast on a still-open proposal is marked VOIDED, and every co-sponsorship they gave there is
      withdrawn;
    - each affected proposal's tally and slots are recomputed from its remaining valid votes;
    - already-final proposals are not touched;
    - a proposal the person *made* stays open (a proposal is only a request), but it fails sponsorship again if they were
      a required sponsor.
14. **Suspension takes effect when its quorum is reached,** in the same transaction as the deciding vote (answer 11).
    From the next block the person's writes and votes are refused.
15. **Depletion guard** (D-123 item 4). A REVOKE, a SUSPEND, or a REMOVE of the SENIOR designation is refused
    (`INVALID_STATE`) if applying it would leave fewer than **2 ACTIVE judges** or fewer than **2 ACTIVE senior police**.
    - It is checked when the deciding vote is cast, against the state at that moment. Fabric's read-set validation means
      two concurrent proposals cannot both pass on the same last-but-one judge.
    - It is hard-coded; no config can lower it.
    - Reason: GRANT JUDGE needs 2 judges and GRANT COLLECTOR needs 2 senior police. Below 2, neither can ever be met
      again, and no rule could recover.
16. **Succession guard** (D-124 item 2). In the same check, a REVOKE, a SUSPEND or a designation REMOVE is refused if it
    would leave POLICE, LAB, PROSECUTION or OVERSIGHT with **no ACTIVE lead and no other ACTIVE member** who could be
    designated lead.
    - **Why:** a lead can always be restored by DESIGNATION, which needs a judge and a lead of another org, so it never
      depends on the org itself. That only works if somebody is left to designate.
    - **Removing the last person of an org** therefore takes two steps: grant a successor, then remove.
    - **COURT is covered by rule 15.** IT has no lead designation, and a new ADMIN is granted by cross-org quorum, so it
      needs no guard.

## 2. Ledger data model (IDs and hashes only, F4 / C-06)

| Key | Value fields | Notes |
|---|---|---|
| `GOVCONFIG` | `docType, version, rulesJson, configSha256, setByProposal, setAt, enforceGrants` | One key; every change is a new version, and history comes from `GetHistoryForKey`. |
| `GENESIS` | `docType, label (DEMO or PRODUCTION), committee[] (userId, role, org, designation), configVersion, createdTxId, createdAt, acknowledged[] (userId, txId)` | Written once (§4). |
| `PROPOSAL~<proposalId>` | `docType, proposalId (UUID), kind, subjectId (userId / grantId / evidenceId), role, org, designation, proposerId, sponsors[], configVersion, reasonSha256, createdAt, deadline, state, approvals, rejections, slotsFilled[], decidedAt, outcomeGrantId` | `reasonSha256` = SHA-256(reason text + per-record random salt). Text and salt stay in Postgres. |
| `VOTE~<proposalId>~<voterId>` | `docType, proposalId, voterId, voterRole, voterOrg, decision (APPROVE/REJECT), state (VALID/VOIDED), voidedByProposal, reasonSha256, castAt, slotIndex` | Its existence enforces "no double vote"; VOIDED votes stay visible. |
| `VOTEBYVOTER~<voterId>~<proposalId>` | empty | Index used to find a person's open votes when voiding (§1.3 rule 13). |
| `GRANT~<grantId>` | `docType, grantId, userId, role, org, designation, state, grantedByProposal, grantedAt, changedByProposal, changedAt` | Lifecycle comes from key history. |
| `GRANTBYUSER~<userId>` | `grantId` | The chaincode reads this to find a signer's grant in one lookup. |

**Proposal states:** `AWAITING_SPONSOR -> PROPOSED -> APPROVED | REJECTED | EXPIRED`. AWAITING_SPONSOR can also go
straight to EXPIRED. The three outcomes are terminal.

**Grant states:**
- `PENDING_ACK -> ACTIVE` (genesis only, §4);
- `ACTIVE <-> SUSPENDED`;
- `ACTIVE | SUSPENDED -> REVOKED`, which is terminal.

**Vote states:** `VALID`, or `VOIDED` (with a reference to the proposal that caused it).

**Off-chain (Postgres, Phase 2):** `role_proposals` and `role_votes` hold reason text, salts and display data. They are a
mirror, never the authority, kept in step by a G3-style event sync.

## 3. New chaincode functions and how each validates its caller

### 3.1 The common caller check: `governanceActor(ctx)`
It extends A2's `authorise()`:
1. MSP is in `allowedMSPs`.
2. The certificate has `role`, `org`, `grant` and `hf.EnrollmentID`.
3. `GRANTBYUSER~<hf.EnrollmentID>` points to the certificate's `grant`, and that grant is ACTIVE with role and org equal
   to the certificate's. Anything else is refused with `FORBIDDEN_ROLE`.
4. It returns `{id, role, org, designation, lead}` **from the grant.** The designation is never read from the certificate,
   so a designation change needs no new certificate.

### 3.2 Functions

| Function | Caller check | Validates, then writes |
|---|---|---|
| `InitGovernance(label, configJson, committeeJson)` | Certificate attribute `gov.genesis=true` (no grants exist yet) | `GENESIS` absent; label is DEMO or PRODUCTION; config passes the §1.3 rule 11 floor; committee members are valid UUIDs, and each (role, org, designation) is in the §1.1 table. For label PRODUCTION only, the 12-person minimum (D-123 item 4, D-124), else `INVALID_ARGUMENT`: **3 judges, 3 senior police, a lab head and 1 ordinary forensic analyst, a head of prosecution and 1 ordinary prosecutor, the oversight head, and an admin**. DEMO is exempt (§4.2). Writes `GOVCONFIG` v1, `GENESIS`, and a PENDING_ACK `GRANT` + `GRANTBYUSER` per member. |
| `AcknowledgeGenesis()` | `hf.EnrollmentID` is a committee member; role and org match the genesis grant | That member's grant goes PENDING_ACK -> ACTIVE. Proposals are refused until every member has acknowledged. |
| `ProposeGrant(proposalId, subjectId, role, designation, reasonSha256)` | `governanceActor`; caller matches the rule's `proposers`; rule 10 (ADMIN limits); caller is not the subject | Subject has no ACTIVE or SUSPENDED grant and no open GRANT proposal; org derived from role. Writes `PROPOSAL` in AWAITING_SPONSOR or PROPOSED. |
| `SponsorProposal(proposalId)` | `governanceActor`; caller matches `sponsors.eligible`; not the subject; org differs from the existing sponsors; rule 10 | State AWAITING_SPONSOR and before the deadline. Adds the sponsor and moves to PROPOSED once the count is met. |
| `ProposeDesignation(proposalId, grantId, action ADD/REMOVE, designation, reasonSha256)`, `ProposeRevocation(...)`, `ProposeReinstatement(...)`, `ProposeSuspension(...)`, `ProposeConfig(proposalId, configJson, reasonSha256)` | Same; the caller must match the rule's proposers | Target grant in the right state; the designation is allowed for that org (§1.1); the config passes the floor and its version is current+1. |
| `CastVote(proposalId, decision, reasonSha256)` | `governanceActor`; not the subject; matches a slot predicate of the frozen rule; rule 10 | State PROPOSED; no existing vote; timestamp between createdAt and deadline. Writes `VOTE` + `VOTEBYVOTER`, recomputes slots, and **decides in the same transaction** if quorum or rejection is reached. That applies the outcome (create, suspend, revoke, reinstate, re-designate or new config), including the rule-13 voiding when the outcome is SUSPEND or REVOKE. |
| `ExpireProposal(proposalId)` | Any ACTIVE grant | Deadline passed. Sets EXPIRED. |
| Queries: `GetProposal`, `GetVotes`, `GetGrant(userId)`, `GetActiveGrants`, `GetGovernanceConfig`, `GetGenesis` | MSP check only (like today's reads) | Stored JSON. |
| **Changed (Phase 4):** `authorise()` | When `GOVCONFIG.enforceGrants` is true, also runs §3.1 step 3 | This is the enforcement switch. It is flipped only by a CONFIG proposal. |
| **Changed (Phase 5):** `ApproveDisposal`, `RejectDisposal` | The judge's role check plus a grant check | With a `DISPOSAL` rule present, ApproveDisposal records a judge vote on the pending request and disposes when N distinct judges have approved. RejectDisposal by any one judge rejects, as today. |

New error code `GOV_NOT_FOUND` (mapped to 404). The others are reused.

## 4. Bootstrap: genesis (answer 7)

### 4.1 Ceremony (the same steps for demo and production)
1. The committee and its label are fixed: **DEMO** for the dev seed, **PRODUCTION** for a real deployment.
2. The registrar enrolls a one-off `genesis-operator` identity (`gov.genesis=true`) and enrolls each member with `role`,
   `org` and `grant` attributes. The grant ids are generated before the ceremony and written into `committeeJson`.
3. `genesis-operator` submits `InitGovernance(label, config, committee)`.
4. **Each member acknowledges with their own identity.** A grant becomes ACTIVE only with its owner's signature.
5. The `genesis-operator` certificate is revoked at the CA, and the key file is destroyed and the destruction recorded.

### 4.2 Demo genesis: the dev seed accounts, labelled DEMO everywhere
- `GENESIS.label = "DEMO"`.
- Every seeded name starts with "DEMO".
- The UI shows a "DEMO governance" banner whenever the genesis label is DEMO.
- The dev seeder only ever runs in the `dev` profile; **production never seeds** (unchanged rule, now with 11 accounts).
- **The DEMO seed is below the production minimum on purpose** (owner, D-123 item 4). It has 2 judges, not 3, so the seed
  stays small. `InitGovernance` exempts the DEMO label from the minimum, and the UI banner says so.
  - **Consequence:** the depletion guard (§1.3 rule 15) refuses any suspension or revocation of a demo judge or a demo
    senior officer, because it would leave 1.
  - **To demo those:** first grant "DEMO Judge 3" (J1 proposes; J1 + J2 + Lab Head approve), or designate DEMO Collector
    as SENIOR (J1 + Lab Head). The demo script will include that step.
  - **OVERSIGHT has one member in the demo,** so the succession guard (§1.3 rule 16) refuses removing the oversight head
    until a second auditor is granted (J1 + Lab Head).

The dev seed accounts (answer 9). The six existing emails stay with the same roles, so existing scripts keep working;
five are new. Passwords stay `BLOCKEVIDENCE_DEV_SEED_PASSWORD`, unchanged.

| Email | Name | Role | Org | Designation | In DEMO genesis |
|---|---|---|---|---|---|
| `judge@blockevidence.local` | DEMO Judge 1 | JUDGE | COURT | — | yes |
| `judge2@blockevidence.local` (new) | DEMO Judge 2 | JUDGE | COURT | — | yes |
| `senior-police@blockevidence.local` (new) | DEMO Senior Officer 1 | COLLECTOR | POLICE | SENIOR | yes |
| `senior-police2@blockevidence.local` (new) | DEMO Senior Officer 2 | COLLECTOR | POLICE | SENIOR | yes |
| `lab-head@blockevidence.local` (new) | DEMO Lab Head | FORENSIC_ANALYST | LAB | HEAD | yes |
| `prosecution-head@blockevidence.local` (new) | DEMO Head of Prosecution | PROSECUTOR | PROSECUTION | HEAD | yes |
| `auditor@blockevidence.local` | DEMO Oversight Head | AUDITOR | OVERSIGHT | HEAD | yes |
| `admin@blockevidence.local` | DEMO Admin | ADMIN | IT | — | yes |
| `collector@blockevidence.local` | DEMO Collector | COLLECTOR | POLICE | — | yes |
| `forensic-analyst@blockevidence.local` | DEMO Forensic Analyst | FORENSIC_ANALYST | LAB | — | yes |
| `prosecutor@blockevidence.local` | DEMO Prosecutor | PROSECUTOR | PROSECUTION | — | yes |

All 11 are in the DEMO genesis (answer 7: "the dev seed accounts"). A demo of a *normal* grant then uses a twelfth
account created live, for example "DEMO New Collector", proposed by `admin@` and approved by both senior officers.

### 4.3 Production genesis: procedure for the deploying authority
1. **The deploying authority** (the body putting the system into service) names, in writing, at least these 12 people
   across 6 orgs (enforced by `InitGovernance`):
   - **COURT:** 3 judges.
   - **POLICE:** 3 senior police officers.
   - **LAB:** the lab head and 1 forensic analyst.
   - **PROSECUTION:** the head of prosecution and 1 prosecutor.
   - **OVERSIGHT:** the oversight head.
   - **IT:** the system administrator.
2. **Why that minimum:** with fewer, new judges or collectors can never be approved, a judge or senior officer can never
   be removed, or LAB or PROSECUTION could lose every member able to grant (§13.2, §13.4). With it, any one person can
   be removed and every rule still works (§13.5).
3. **Identity is checked off-system** by the authority: each named person proves who they are and receives their own
   account (ADMIN creates it; no role yet).
4. **The ceremony (§4.1) runs with the authority's representative present.** The genesis tx id, block number and the
   signed list of names go into the deployment record, with names kept off-chain (F4).
5. **Every later grant is made by quorum;** genesis is never repeated (§4.4).

### 4.4 Proving genesis happened once
- `InitGovernance` refuses if `GENESIS` exists, and there is no function that changes or deletes it.
- `GetHistoryForKey(GENESIS)` shows one creating write plus one acknowledgement update per member.
- `GENESIS.createdTxId` with `qscc GetTransactionByID` shows who signed it.
- Every genesis grant has `grantedByProposal = "GENESIS"`, and every later grant names a real proposal.
- **Not covered:** a peer admin installing modified chaincode (§10).

## 5. Enrollment changes (`scripts/fabric/enroll_users.sh`)

1. **The ledger is the source of truth.**
   - The script reads `GetActiveGrants()` and joins with Postgres only for display.
   - A user without an ACTIVE grant gets no certificate.
   - The `role`, `org` and `grant` attributes come from the grant.
2. **Revocation:** a new `revoke_users.sh` finds REVOKED grants that still have a wallet entry.
   - It runs `fabric-ca-client revoke -e <userId> -r affiliationchange` (or `keycompromise`), then `gencrl`, and deletes
     the wallet entry.
   - Peers still do not check the CRL (A2 residual 4); the chaincode's grant check refuses the old certificate instead.
3. **Suspension is ledger-only:** the wallet entry is disabled and the certificate is *not* revoked, because CA revocation
   cannot be undone and a suspension can be lifted.
4. **A designation change needs no new certificate,** because the designation is read from the grant (§3.1 step 4).

## 6. Emergency suspension and two-judge disposal

- **Suspension.**
  - A judge proposes; the quorum is 2 judges for a non-judge, or 1 other judge + 1 lead of a different org for a judge †.
  - The depletion guard (§1.3 rule 15) refuses a suspension that would leave fewer than 2 active judges or senior police.
  - The deciding vote suspends **immediately**, in that transaction. From the next block the person's writes and votes
    are refused, and their votes on open proposals are voided (§1.3 rule 13).
  - The backend mirrors the suspension: refresh tokens revoked (existing H1 mechanism), login blocked.
  - The voting window is 24 h; an unreached quorum expires.
  - Lifting it is a REINSTATE proposal †.
- **Two-judge disposal** (answer 8, **switched on in Phase 5**, owner-approved change to the B5 flow).
  - RequestDisposal is unchanged.
  - Each ApproveDisposal by a distinct judge is a vote. The item is DISPOSED when N judges (default 2) have approved.
  - Any judge's RejectDisposal rejects the request.
  - The judge's own suspension voids their pending disposal vote.
  - The evidence page shows "1 of 2 judges approved". The Java change is Phase 5.
  - **Consequence of the floor:** N can never be set below 2 by a config change, so going back to one judge needs a
    chaincode redeploy (§8, Phase 5 rollback).

## 7. Vote privacy (answer 10, accepted)

**Accepted: open votes.** The voter id and decision are on the channel. Reasons stay in Postgres; the ledger holds
SHA-256(reason + per-record salt).

**Rejected (D-121):**
- **Commit-reveal:** two deadlines, a voter who never reveals stalls the vote, and the backend holds the salts anyway.
- **Private data collections:** with one Fabric org every peer is in the collection, so they hide nothing.

## 8. Rollout plan (the A2 lesson: enforce only after every active user holds an approved grant)

All phases are tested on the **local WSL Fabric network** first. Chaincode changes are lifecycle upgrades (a new
sequence); there is never a `network.sh down` and ledger state is never reset. Production is a separate, owner-run step.

| Phase | What changes | What could break | Local test | Rollback (and what cannot be rolled back) |
|---|---|---|---|---|
| **1. Chaincode, additive** | Governance functions and keys; §1.3 hard rules and the config floor; `org` and `grant` read when present; `authorise()` unchanged | Nothing: the evidence functions are untouched, and every existing Go test must still pass | `go test ./...` (new tests for every row of §13); WSL deploy as a new sequence; the existing Newman flows | Commit the previous package as the next sequence. **Cannot undo:** governance keys written during tests (harmless, unread). |
| **2. Backend and UI** | A4 accounts (ADMIN creates; no role until a grant); `LedgerService` governance methods (C-01); `role_proposals` and `role_votes` (Flyway, additive); propose, sponsor, vote and inbox UI; governance event sync; **dev seeder grows to the 11 accounts in §4.2** | The demo logins: five new accounts, and names prefixed "DEMO"; old emails and roles kept | Java unit and integration tests; WSL run against the phase 1 chaincode; the full existing suite | Revert the image; tables are additive. **Cannot undo:** test proposals and votes on the ledger. |
| **3. Genesis and backfill** | DEMO genesis on WSL; grants for any other enabled users by quorum; `enroll_users.sh` reads ledger grants; certificates carry `org` and `grant` | Nothing yet (no enforcement) | `governance_readiness.sh`: every enabled Postgres user next to its ledger grant, which must report 0 missing | Old wallet entries are kept until phase 4 is stable. **Cannot undo:** the genesis record (permanent by design), which is why it is rehearsed on WSL first. |
| **4. Enforcement (hard cutover)** | A CONFIG proposal sets `enforceGrants=true`; the JWT role comes from the mirrored ACTIVE grant | **Every write by someone without a grant fails.** Gate: readiness reports 0 missing immediately before the vote | All existing flows (register, transfer, disposal, verify, audit, case scope) replayed as granted users; a grantless certificate is refused; a revoked grant is refused on the next write | A CONFIG proposal setting `enforceGrants=false` (quorum, rehearsed); emergency: redeploy the phase 3 chaincode as a new sequence. **Cannot undo:** writes refused during a bad cutover. |
| **5. Suspension tooling, revocation, two-judge disposal** | `revoke_users.sh`; suspension mirrored to login; a `DISPOSAL` rule with N=2 added by a CONFIG proposal; the UI shows "1 of 2" | **The disposal flow changes** (owner-approved): one judge no longer disposes | Two judges dispose; one judge rejects; a suspended judge's vote is voided; the requester is not a judge (they can't be); suspension blocks writes and login | Removing the `DISPOSAL` rule needs a chaincode redeploy (the floor forbids N=1 by config). **Cannot undo:** items already disposed (C-02: never deleted, never "undisposed"), CA revocations. |
| **6. Production** (only when you say so) | Phases 1–5 on AWS in order, each its own deploy; PRODUCTION genesis by §4.3 | As above, plus real users | Each step rehearsed on WSL with the same scripts | As above. |

## 9. Effect on existing flows

| Flow | Effect | When |
|---|---|---|
| Register, transfer, verify, audit, case scope | No change for a granted actor | Phase 4 adds the grant requirement, protected by the readiness gate |
| Disposal (B5) | N distinct judges (default 2) | Phase 5, approved by the owner (answer 8) |
| Login and JWT role | Role from the mirrored ledger grant, no longer from `users.role` | Phase 4 |
| Demo logins | 11 seeded DEMO accounts (§4.2); the old six emails keep their roles | Phase 2 |

## 10. Threat model summary (full text in `docs/THREAT_MODEL.md` §6)

**Fixes:**
- Shared logins: every action names a person.
- A single DB writer, ADMIN or registrar cannot create a working role holder.
- No single person can grant or keep power (§13.3).
- Revocation and suspension take effect at the chaincode.
- Every approval is signed and permanent.

**Does not fix:**
- (a) **The backend holds every user's key (C-08),** so it can cast every vote.
- (b) **One VM, one Fabric org:** a peer admin can deploy chaincode without the rules.
- (c) **Client-supplied transaction timestamps** make deadlines only as honest as the backend.
- (d) **The registrar can mint a second certificate for an existing granted person.** The `grant` attribute narrows this
  but doesn't stop it.
- (e) **Collusion of a full quorum is allowed by definition.** §13.3 lists where one org alone forms a quorum.

## 11. Questions

### 11.1 Answered by the owner, 2026-12-20 (first round)
1. **Orgs:** POLICE, LAB, PROSECUTION, COURT, OVERSIGHT, IT; AUDITOR is in OVERSIGHT and ADMIN in IT.
2. **Proposers:**
   - ADMIN proposes only COLLECTOR, FORENSIC_ANALYST and PROSECUTOR;
   - JUDGE grants are proposed only by a JUDGE;
   - AUDITOR grants by a JUDGE or the OVERSIGHT head;
   - ADMIN grants by leads of two different orgs;
   - ADMIN can never propose JUDGE, AUDITOR or ADMIN.
3. **Designations:** fixed at genesis, and changed by quorum afterwards.
4. **CONFIG rule** accepted, with a floor: no quorum below 2 and no self-approval.
5. **Suspended or revoked voters:** their votes on open proposals are voided and the tally recomputed; final outcomes
   stand.
6. **One role per person;** designations are flags on the role.
7. **Genesis:** DEMO genesis = the dev seed accounts, labelled DEMO; PRODUCTION genesis = one lead per org, named by the
   deploying authority (procedure in §4.3).
8. **Two-judge disposal** is switched on in Phase 5, with N configurable and default 2.
9. **Dev seed:** the 11 accounts in §4.2, in the dev profile only.
10. **Open votes** with salted reason hashes.
11. **Deadlines:** grants 7 days, revocations 72 h, suspension voting 24 h, with a suspension effective immediately on
    quorum.

### 11.2 Second round, answered by the owner 2026-12-20 (D-123, ACCEPTED)
1. **REVOKE and REINSTATE rule:** accept "3 leads or judges from at least 2 orgs" instead of the subject's grant rule?
   The grant rule cannot revoke a lab head, a head of prosecution, a judge or a senior officer on the demo seed.
2. **SUSPEND for a judge:** accept "1 other judge + 1 lead"? With 2 judges, a judge otherwise cannot be suspended.
3. **DESIGNATION rule:** accept "1 judge + 1 lead of another org (not the subject's org, not COURT)"?
4. **Production genesis minimum:** accept that the deploying authority must name 2 judges and 2 senior police officers,
   8 people in all, rather than one per org? And accept the guard that refuses a revoke or suspension leaving fewer than
   2 active judges or senior police (§13.2)? A 3-judge production minimum is my recommendation.
5. **Single-org quorums (§13.3):** keep, or add a cross-org approver? Today 2 judges (COURT alone) can create a judge and
   suspend any non-judge, and 2 senior officers (POLICE alone) can create a collector. My recommendation is +1 lead from
   another org for GRANT JUDGE (3 approvers, 2 orgs). I'd keep GRANT COLLECTOR and SUSPEND as they are (in-org hiring
   and a temporary emergency measure) and document them.

**Answers:**
1. Yes.
2. Yes, with the lead from a different org.
3. Yes.
4. The production minimum is **3 judges and 2 senior police**, with the guard that no change may leave fewer than 2
   active judges or 2 senior police. The DEMO seed keeps 2 judges, below the minimum on purpose.
5. Yes, for GRANT JUDGE (2 judges + 1 lead of another org). Collector grants and suspensions of non-judges stay as they
   are.

### 11.3 Third round, raised by the §13.4 re-run (answered 2026-12-20; D-124, ACCEPTED)
1. **Senior police minimum 3?** With exactly 2, the guard means a rogue senior officer can never be suspended or revoked.
   They can also block a third senior from being created: they hold one of the 2 approvals GRANT COLLECTOR needs, and in
   production there is no ordinary collector to designate. My recommendation is a production minimum of 3 senior police,
   the same reasoning as 3 judges.
2. **Succession for LAB and PROSECUTION?** If the only lab head or head of prosecution is suspended or revoked, nobody can
   grant a new analyst, auditor (the auditor rule needs a LAB lead) or prosecutor. There is also nobody to designate as
   the new head. My recommendation:
   - the production genesis includes at least one ordinary forensic analyst and one ordinary prosecutor;
   - the guard extends to "no change may leave LAB or PROSECUTION with no active lead *and* no other active member who
     could be designated".
3. **Two judges out at once:** accept as a documented limit? With 3 judges, one judge can be out and the court still
   acts. If a second is suspended, or simply obstructs (they hold a veto on GRANT JUDGE), the court cannot add a judge. A
   fix would be 4 judges or a cross-org emergency rule; my recommendation is to document it and not fix it now.

**Answers (D-124, ACCEPTED):**
1. Yes, 3 senior police.
2. Yes, 1 ordinary analyst and 1 ordinary prosecutor, plus the succession guard (§1.3 rule 16). The production minimum
   is 12 people.
3. Documented as a known limit (KNOWN_GAPS E5, THREAT_MODEL §6), with both alternatives and why neither was chosen.

## 12. Viva summary (plain words, one page)

**What was wrong.** Each role had one shared login. If a judge account approved a disposal, we could not say *which*
judge, and anyone who learned the password became a judge. Making someone a judge was a one-person act: one database row,
or one certificate from the certificate authority.

**What the design does.** Everyone gets their own account. A new account can do nothing until it is given a role, and a
role is only given when several independent, already-trusted people agree. A new judge needs two existing judges and the head of
another organisation. A new prosecutor needs the head of prosecution and a judge. A new administrator must be put forward by the heads of two
different organisations and approved by people from three. The administrator can never propose a judge, an auditor or
another administrator. Each proposal, each vote and each outcome is written to the blockchain, signed by the person who
did it, and can never be edited or deleted. Votes are open, because in a justice system it matters who approved whom;
only the written reasons stay private, and the ledger keeps a fingerprint of them that proves later what was written.

**Why it holds.** The rule is enforced inside the smart contract. When anyone records, transfers or disposes of evidence,
the contract checks that they hold a role that was approved by quorum on the ledger. A certificate or database entry that
did not come from a vote is refused. Nobody can vote on their own case, nobody can vote twice, and nobody can approve
their own proposal alone. Even the rules for changing the rules cannot be lowered below two approvers. If someone is
suspended, by two judges and with immediate effect, their votes on anything still open are cancelled and recounted.
Disposing of evidence will need two judges, not one.

**How it started.** A founding "genesis" committee was recorded once. For the demo it is the eleven seeded accounts,
clearly labelled DEMO. For a real deployment it is the heads named by the authority that runs the system, with at
least twelve people: three judges, three senior officers, and a head plus one ordinary member in the lab and the
prosecution office. We checked every rule and found that with fewer, someone could become impossible to remove, or an
organisation could lose everyone able to approve new members. The contract also refuses any change that would leave
fewer than two active judges or senior officers, or an organisation with nobody left to promote. The demo deliberately has only two judges, so in the demo a judge can only be
suspended after a third is added. The contract refuses to run genesis twice, and anyone can check the ledger to see it
happened exactly once.

**Rolling it out safely.** The earlier identity change taught us that switching on a rule before everyone is ready stops
all work. So enforcement is switched on, by a quorum vote, only after a script shows every active user already holds an
approved role.

**What it does not solve, honestly.** The web server still holds everyone's signing keys, so if the server itself is
taken over, an attacker could cast everyone's votes. Everything runs on one machine for one organisation. Two senior
officers can still make a new collector, and two judges can suspend a non-judge, within their own organisation. We chose
that deliberately: it is in-house hiring and a temporary emergency brake. One limit is accepted and documented: the
system survives any one judge being unavailable, but if two of the three are unavailable at the same time, no new judge
can be added until one returns. The fix for the deeper issues is the production design: each organisation runs its own blockchain nodes,
and each person signs with a key on their own device.

## 13. Feasibility and self-power check

Sections 13.1–13.3 are the **first run**, made before D-123; † marks the D-123 rules, now accepted. Section 13.4 is the
**re-run** with the accepted rules.

### 13.1 Method
For each rule, two questions:
- **Feasibility:** can the quorum be met from the DEMO seed alone (§4.2), with the subject excluded and the proposer not
  the only approver? Then the same against a literal "one lead per org" PRODUCTION genesis.
- **Self-power:** what is the smallest set of people who can complete it, how many orgs they span, and can one org or one
  person do it alone?

DEMO seed, for reference:
- **COURT:** J1, J2.
- **POLICE:** S1, S2 (senior), C (collector).
- **LAB:** LH (head), FA.
- **PROSECUTION:** PH (head), P.
- **OVERSIGHT:** OH (head, auditor).
- **IT:** A (admin).

### 13.2 Feasibility

| Action (subject) | Proposer | Approvers that meet it on the DEMO seed | DEMO ok? | Production, one lead per org only? |
|---|---|---|---|---|
| GRANT COLLECTOR (new person) | A or S1 | S1 + S2 | ✓ | ✗: needs 2 POLICE leads, and there is no way to create a second (a SENIOR designation needs an existing collector, and a collector needs 2 leads). **Deadlock** |
| GRANT FORENSIC_ANALYST (new) | A or LH | LH + any POLICE holder (S1) | ✓ | ✓ (LH + the senior officer) |
| GRANT PROSECUTOR (new) | A or PH | PH + J1 | ✓ | ✓ |
| GRANT JUDGE (new) | J1 | J1 + J2 (J2 is the approver other than the proposer) | ✓ | ✗: only one judge exists, and a second judge needs two. **Deadlock** |
| GRANT AUDITOR (new) | J1 or OH | J1 + LH | ✓ | ✓ |
| GRANT ADMIN (new) | LH, co-sponsored by PH (2 orgs) | LH + PH + J1 (LAB, PROSECUTION, COURT) | ✓ | ✓ |
| DESIGNATION add SENIOR to C † | J1 | J1 + LH (lead of a non-POLICE, non-COURT org) | ✓ | ✓, but there is no ordinary collector to promote (see GRANT COLLECTOR) |
| DESIGNATION remove HEAD from LH † | J1 | J1 + PH | ✓ | ✓ |
| REVOKE a judge (J2) † | J1 | J1 + LH + PH (3, from 3 orgs ≥ 2) | ✓ | ✓ |
| REVOKE a senior officer (S1) † | J1 | J1 + J2 + LH | ✓ | ✓ (J + LH + PH) |
| REVOKE the lab head, using the *subject's grant rule* instead | — | needs a LAB lead other than LH: none | ✗ | ✗: why D-123 replaces it |
| SUSPEND a non-judge | J1 | J1 + J2 | ✓ | ✗: one judge (so the same 2-judge minimum fixes it) |
| SUSPEND a judge (J2) † | J1 | J1 + LH | ✓ | ✗ with one judge (nobody else can) |
| SUSPEND a judge with "2 judges", the owner's literal rule | J1 | needs 2 judges other than J2: only J1 | ✗ | ✗: why D-123 adds the judge variant |
| REINSTATE (any) † | as REVOKE | 3 leads or judges, ≥ 2 orgs | ✓ | ✓ |
| CONFIG | J1 | J1 + LH + PH (3 orgs) | ✓ | ✓ |
| DISPOSAL, N=2 | (RequestDisposal by C or P) | J1 + J2 | ✓ | ✗ with one judge: **no evidence could ever be disposed** |

**Result.**
- **DEMO seed:** every action can be met, with the D-123 rules (†). Without them, revoking a lead or a judge, and
  suspending a judge, cannot be.
- **Production with one lead per org:** GRANT COLLECTOR, GRANT JUDGE, SUSPEND and DISPOSAL (N=2) deadlock.
- **The fix:** production genesis needs at least 2 judges and 2 senior officers (§4.3). With those, every row is met: the
  production minimum has the same governance shape as the DEMO seed's 8 leads, admin and judges. The chaincode enforces
  this minimum in `InitGovernance` (§3.2).
- **The minimum is not enough on its own.** If one of only 2 judges is revoked or suspended, the single remaining judge
  can never meet GRANT JUDGE or 2-judge DISPOSAL again, and no rule can recover from that. The same holds for senior
  police and GRANT COLLECTOR.
  - **Mitigation (D-123 item 4):** the chaincode refuses a REVOKE or SUSPEND that would leave fewer than 2 ACTIVE judges
    or fewer than 2 ACTIVE senior police, unless a GRANT proposal for a replacement is already open.
  - **Recommendation:** production should have 3 judges.
  - The DEMO seed has exactly 2 of each, so a demo of judge revocation must first grant a third judge.

### 13.3 Self-power: can one person or one org do it alone?

| Action | Smallest set that can complete it | Orgs spanned (min) | One person alone? | One org alone? |
|---|---|---|---|---|
| GRANT COLLECTOR | S1 (propose) + S1, S2 (approve) | 1 (POLICE) | No: 2 distinct approvers, and the proposer is not the only one | **Yes, POLICE** (in-org hiring; collectors get no governance vote except as "any POLICE holder" in GRANT FORENSIC_ANALYST) |
| GRANT FORENSIC_ANALYST | LH + S1 | 2 | No | No |
| GRANT PROSECUTOR | PH + J1 | 2 | No | No |
| GRANT JUDGE | J1 + J2 | 1 (COURT) | No | **Yes, COURT.** Judges then sit in the PROSECUTOR, AUDITOR, REVOKE, CONFIG, ADMIN and DISPOSAL quorums, so COURT can grow its own voting weight. D-123 question 5 recommends +1 lead from another org. |
| GRANT AUDITOR | J1 + LH | 2 | No | No |
| GRANT ADMIN | 2 sponsors from 2 orgs + 3 approvers from 3 orgs | 3 | No | No |
| DESIGNATION † | J1 + a lead of another non-COURT org | 2 | No | No (neither COURT nor the subject's org) |
| REVOKE / REINSTATE † | 3 leads or judges | 2 | No | No (COURT alone, 2 judges, is not enough: 3 approvers from ≥ 2 orgs) |
| SUSPEND a non-judge | J1 + J2 | 1 (COURT) | No | **Yes, COURT**, but it only *removes* power, temporarily, and lifting or making it permanent needs ≥ 2 orgs. It is an emergency brake by design. |
| SUSPEND a judge † | J1 + a lead | 2 | No | No |
| CONFIG | 3 leads or judges | 3 | No | No; and no config can go below the floor |
| DISPOSAL (N=2) | J1 + J2 | 1 (COURT) | No | Yes, COURT, by design: disposal is a judicial decision. The request must come from POLICE or PROSECUTION (C or P), so 2 orgs touch every disposal. |
| ADMIN escalation | ADMIN may only propose COLLECTOR, FORENSIC_ANALYST, PROSECUTOR and never vote | — | No | No: IT alone cannot complete any action |

**Conclusion.**
- **No single person** can complete any action. Every quorum has at least 2 distinct approvers (the floor), the subject is
  excluded, and the proposer cannot be the only approver.
- **No single org can grant power to another org's role, or make an ADMIN, AUDITOR or PROSECUTOR.**
- **Three single-org quorums remain, all inside the deciding org's own role:** POLICE making collectors, COURT making
  judges, and COURT suspending or disposing. GRANT JUDGE is the one that compounds, because judges vote elsewhere, so it
  is the one I recommend tightening (D-123 question 5).

### 13.4 Re-run with D-123 accepted (2026-12-20): changed or failing rows only

**What was checked against:**
- **DEMO seed:** judges J1, J2; senior police S1, S2; collector C; lab head LH and analyst FA; head of prosecution PH and
  prosecutor P; oversight head OH; admin A.
- **Minimal PRODUCTION genesis:** judges J1, J2, J3; senior police S1, S2; LH; PH; OH; A. That is 9 people, with no
  ordinary collector, analyst or prosecutor.
- The approvers shown exclude the subject, the proposer is never the only approver, and the depletion guard (§1.3 rule
  15) is applied.

Rows not shown are unchanged from §13.2 and §13.3 and still pass both checks.

| # | Action (subject) | DEMO: approvers / result | PRODUCTION min: approvers / result | Orgs (min) | One org alone? | One person alone? |
|---|---|---|---|---|---|---|
| 1 | GRANT JUDGE (changed rule) | J1 proposes; J1 + J2 + LH ✓ | J1 proposes; J1 + J2 + LH ✓ | 2 | **No** (was COURT) | No |
| 2 | SUSPEND a judge (changed rule) | J1 + LH meet the quorum, but the **guard refuses** (2 → 1). ✗ on purpose, demo below minimum; grant J3 first | Any one of J1/J2/J3: another judge + LH ✓, guard 3 → 2 ok | 2 | No | No |
| 3 | REVOKE a judge | Guard refuses (2 → 1). ✗ on purpose; grant J3 first | J1 + J2 + LH (≥2 orgs) ✓; guard 3 → 2 ok | 2 | No: 3 judges are one org, so a lead is needed | No |
| 4 | **The court with one judge suspended** (production question) | n/a (refused, row 2) | J1, J2 remain: GRANT JUDGE J1 + J2 + lead ✓; DISPOSAL N=2 J1 + J2 ✓; SUSPEND a non-judge ✓; GRANT PROSECUTOR and AUDITOR ✓; REINSTATE J3 (J1 + J2 + LH) ✓; a second judge suspension is refused by the guard until a replacement judge is granted | — | — | — |
| 5 | REVOKE or SUSPEND a senior officer, or REMOVE the SENIOR designation | Guard refuses (2 → 1). Fix: designate C as SENIOR first (J1 + LH), then act ✓ | Guard refuses (2 → 1), and **there is no ordinary collector to designate.** A new one needs S1 + S2, so the officer being removed must approve their own replacement's grant. **✗ FAIL: a rogue senior officer can't be stopped** | — | — | — |
| 6 | REVOKE or SUSPEND the lab head (or the head of prosecution) | J1 + J2 + PH ✓; then designate FA as HEAD (J1 + PH) ✓, so LAB recovers | REVOKE ✓ (J1 + J2 + PH). Then **LAB has no lead and no member**: GRANT FA, GRANT AUDITOR (needs a LAB lead) and any new LAB head are impossible. Same for PROSECUTION and GRANT PROSECUTOR. **✗ FAIL: permanent** | 2 | No | No |
| 7 | DESIGNATION add or remove (changed rule) | Add SENIOR to C: J1 + LH ✓; remove HEAD from LH: J1 + PH ✓ | Remove HEAD from OH: J1 + LH ✓; no ordinary members to add designations to (see 5, 6) | 2 | No | No |
| 8 | REVOKE or REINSTATE (changed rule) | J1 + LH + PH ✓ | J1 + J2 + LH ✓ | 2 | **No** | No |
| 9 | GRANT COLLECTOR (unchanged, owner kept it) | S1 + S2 ✓ | S1 + S2 ✓ | 1 | **Yes, POLICE.** Fails "no single org can grant"; kept by owner decision (D-123 item 5) | No |
| 10 | SUSPEND a non-judge (unchanged, owner kept it) | J1 + J2 ✓ | Any 2 of 3 judges ✓ | 1 | **Yes, COURT.** Fails "no single org can suspend"; kept by owner decision (temporary; lifting or revoking needs ≥ 2 orgs) | No |
| 11 | Two judges out at once (production) | n/a | J3 suspended, J2 obstructs: GRANT JUDGE needs J1 + J2, and J2 can veto; the guard blocks suspending or revoking J2. **Court stuck** until J2 cooperates or J3 is reinstated (J2 can veto that too) | — | — | — |

**Results against your three conditions:**
1. **Every quorum can still be met:**
   - **Demo:** yes. Suspending or revoking a judge or a senior officer first needs a third judge or senior, by design.
   - **Production minimum:** yes from genesis, but **no after removing** a senior officer (row 5), the lab head or the
     head of prosecution (row 6).
2. **No single org or person can grant, revoke or suspend on its own:**
   - **No person:** true for every row.
   - **No org:** true for every rule you changed. Two exceptions remain by your decision: POLICE making collectors
     (row 9) and COURT suspending non-judges (row 10).
3. **Suspending any one judge never leaves the court unable to act (production):** true (rows 2 and 4). The limit is
   two judges out at once (row 11).

**Fixes, ACCEPTED as D-124 (§11.3); final run in §13.5:**
- a minimum of 3 senior police (row 5);
- at least one ordinary analyst and one ordinary prosecutor at genesis, plus a succession guard (row 6). With both, the
  production minimum is 12 people;
- row 11 documented as a known limit.

### 13.5 Final run with D-124 accepted (2026-12-20): changed rows only

**Production minimum (12 people):**
- **COURT:** judges J1, J2, J3.
- **POLICE:** senior police S1, S2, S3.
- **LAB:** lab head LH and analyst FA.
- **PROSECUTION:** head of prosecution PH and prosecutor P.
- **OVERSIGHT:** oversight head OH.
- **IT:** admin A.

The DEMO seed is unchanged, except that the succession guard (§1.3 rule 16) now applies to it. Every row not shown is
unchanged from §13.4 and passes.

| # | Action | DEMO | PRODUCTION (12) | One org alone? | One person alone? |
|---|---|---|---|---|---|
| 5 | Remove a senior officer (S3): suspend, revoke, or drop SENIOR | Guard refuses (2 → 1); designate C as SENIOR first, then act ✓ | Suspend: J1 + J2 ✓. Revoke: J1 + J2 + LH ✓. Drop SENIOR: J1 + LH ✓. The guard allows 3 → 2. Replacement: GRANT COLLECTOR S1 + S2, then SENIOR by J1 + LH ✓. **PASS** (was FAIL) | No for revoke and designation; suspend is COURT-only by your decision (row 10) | No |
| 6 | Remove the lab head | Revoke J1 + J2 + PH ✓; FA is left, so the guard allows it; make FA head (J1 + PH) ✓ | Same: revoke ✓; FA remains; FA made head (J1 + PH) ✓; then GRANT FA (new head + any police) ✓ and GRANT AUDITOR (judge + LAB lead) ✓. **PASS** (was FAIL) | No | No |
| 6b | Remove the head of prosecution | Revoke J1 + J2 + LH ✓; make P head (J1 + LH) ✓ | Same ✓; GRANT PROSECUTOR (new head + judge) ✓. **PASS** (was FAIL) | No | No |
| 6c | Remove the last member of LAB or PROSECUTION (e.g. FA after LH is already gone) | Succession guard refuses; grant a successor first ✓ | Same ✓. Refusing is the intended behaviour, and the org always keeps someone to promote | — | — |
| 12 | Remove the oversight head (OVERSIGHT's only member) | Succession guard refuses; grant a second auditor (J1 proposes; J1 + LH) ✓, then revoke (J1 + J2 + LH) ✓ | Same ✓. Two steps, never stuck: GRANT AUDITOR does not need OVERSIGHT | No | No |
| 11 | Two judges unavailable at once | n/a | Known limit, documented and accepted (KNOWN_GAPS E5, THREAT_MODEL §6); not a failure under the accepted design | — | — |

**Result: no failing rows remain.**
- Every quorum can be met from both geneses.
- **No single person** can complete any action.
- **No single org** can grant, revoke or suspend, except the two you kept: POLICE making collectors, COURT suspending
  non-judges.
- In production, **any one person can be removed** (a judge, a senior officer or a lead), and the court and every org can
  still act.

**Note on row 11:** the same accepted limit applies to POLICE, which has no ordinary collector at genesis. If two of the
3 senior officers are unavailable at once, no new collector can be made until one returns. It is recorded under the same
KNOWN_GAPS entry, so it raises no new question.
