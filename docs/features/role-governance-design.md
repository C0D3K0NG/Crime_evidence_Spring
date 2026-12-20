# Role governance, Phase 0: design (docs only)

## Scope
The owner asked for a design, with no code, to replace one-shared-login-per-role with:
- one account per person;
- quorum-approved roles, with the ledger recording every proposal, vote, outcome and revocation.

Output: `docs/ROLE_GOVERNANCE_DESIGN.md`, THREAT_MODEL §6, DECISIONS D-118 to D-122.

## How it was scoped
I read the material the design builds on:
- the current chaincode `authorise()` (MSP check, then `role` and `hf.EnrollmentID` from the certificate, then a match
  against the arguments);
- the role table in `policy.go`, the `ApproveDisposal` single-judge path and the ledger model;
- `scripts/fabric/enroll_users.sh` (it reads roles from Postgres);
- `docs/A2_IDENTITY_DESIGN.md` §3.5–§5: the cutover lesson, and that peers have no CRL;
- CONSTRAINTS C-02, C-05, C-06 and C-08, and THREAT_MODEL §2–§4.

## What the reading changed in the design
- **Enforcement is placed in `authorise()`, against an on-ledger grant,** not at the CA. The registrar alone could otherwise
  still create a working JUDGE, and peers would not honour a revocation.
- **Vote deadlines are documented as only as honest as the submitting client,** because Fabric transaction timestamps are
  client-supplied (the chaincode already uses `GetTxTimestamp`).
- **Two-judge disposal is designed but off by default (count 1),** because it changes the existing B5 flow. This follows
  the owner's STOP rule.
- **Private data collections are not recommended,** because the network has one org (Org1MSP for every user).

## Verified
This phase changed docs only. The phase-end suites were run to show nothing else changed; results are in TEST_CHECKLIST
RG.0.

## Revision 1: owner answers (2026-12-20)
I applied the owner's 11 answers to §1–§12. D-118 to D-122 are now ACCEPTED.

I then ran a feasibility and self-power check of every rule (design §13), by hand, against:
- the 11-account DEMO seed;
- a literal one-lead-per-org production genesis.

**Found:**
- REVOKE and REINSTATE using the subject's grant rule cannot revoke any lead or judge, because no second holder exists
  and the subject cannot vote.
- "2 judges" cannot suspend a judge.
- One lead per org deadlocks GRANT JUDGE, GRANT COLLECTOR, SUSPEND and 2-judge DISPOSAL.
- COURT and POLICE each have single-org quorums.

These became D-123 (PROPOSED), with questions in design §11.2. The check is a reasoned table, not executed code; Phase 1
turns each row into a Go test (TEST_CHECKLIST RG.0.6).

## Revision 2: D-123 accepted, re-run (2026-12-20)
I applied the owner's §11.2 answers: GRANT JUDGE is now cross-org, and the revoke, reinstate, judge-suspension and
designation rules are set. I added the depletion guard (§1.3 rule 15), the production minimum of 3 judges and 2 senior
police (DEMO is exempt, on purpose), and the viva text.

I re-ran the check (§13.4) against the DEMO seed and a 9-person minimal production genesis.

**Passed:**
- No person alone can complete any action.
- Every changed rule spans at least 2 orgs.
- One suspended judge leaves the court able to act.

**Failed in production:**
- A senior officer cannot be removed (the guard, with only 2 seniors).
- LAB and PROSECUTION have no succession.
- Two judges out at once stalls the court.

These became D-124 (PROPOSED). The check is a reasoned table; Phase 1 turns its rows into Go tests (RG.0.6).

## Revision 3: D-124 accepted, final run (2026-12-20)
- **Applied:** 3 senior police; 1 ordinary analyst and 1 ordinary prosecutor at genesis; the succession guard (rule 16);
  the 12-person production minimum; the two-judges-out limit in KNOWN_GAPS E5 and THREAT_MODEL §6.
- **Final run (§13.5):** no failing rows. Rows 5, 6 and 6b now pass, 6c and 12 are two-step by design, and 11 is the
  accepted limit.
- **Design is final.** Next is Phase 1 (additive chaincode), only when the owner says so.
