// Live audit item 5b (DECISIONS D-109): which roles may use which WRITE action, copied from the backend's
// security/Permissions.java @PreAuthorize expressions. UX only - it hides buttons a role would get a 403 for. The
// server stays the source of truth (Spring checks, then the chaincode checks again), so a stale entry here can only
// show a button that then fails, never grant anything. Keep this file in step with Permissions.java.

export type Role = "COLLECTOR" | "FORENSIC_ANALYST" | "PROSECUTOR" | "JUDGE" | "AUDITOR" | "ADMIN";

const can = (...roles: Role[]) => (role: string | undefined | null): boolean =>
    !!role && (roles as string[]).includes(role);

/** Permissions.REGISTER_OR_UPDATE_EVIDENCE: register (New Evidence) and edit metadata. */
export const canRegisterOrUpdateEvidence = can("COLLECTOR", "FORENSIC_ANALYST");
/** Permissions.REQUEST_DISPOSAL */
export const canRequestDisposal = can("COLLECTOR", "PROSECUTOR");
/** Permissions.DECIDE_DISPOSAL: approve / reject. */
export const canDecideDisposal = can("JUDGE");
/** Permissions.CHANGE_STATUS */
export const canChangeStatus = can("COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR");
/** Permissions.HOLD_CUSTODY: initiate / accept / reject / cancel a transfer, and be a transfer's receiver. */
export const canHoldCustody = can("COLLECTOR", "FORENSIC_ANALYST", "PROSECUTOR", "JUDGE");
/** Permissions.MANAGE_CASES: New Case, edit case, add / remove member. */
export const canManageCases = can("ADMIN", "PROSECUTOR");

// Security review 2, A5 (DECISIONS D-111): roles that see every evidence item's ledger fields. Everyone else sees only
// items in their own cases, items they registered, hold or are being handed, or hold a key for; the backend answers
// 404 for anything else and filters every list itself. The UI uses this only to word that 404 honestly.
export const seesAllEvidence = can("AUDITOR", "JUDGE", "ADMIN");

// Retest follow-up 2 (D-116, revised): roles that see every CASE record (CaseService.SEES_ALL_CASES). Everyone else,
// PROSECUTOR included, sees the cases they lead, created or are on the team of. Wording only.
export const seesAllCases = can("AUDITOR", "JUDGE", "ADMIN");

// Retest follow-up 3 (D-117): Permissions.VIEW_INTEGRITY_REPORT / RUN_INTEGRITY_SWEEP.
export const canRunIntegrityCheck = can("ADMIN");
