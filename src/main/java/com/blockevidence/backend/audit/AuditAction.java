package com.blockevidence.backend.audit;

/**
 * A6. {@code TOKEN_USED_AFTER_DEACTIVATION} is deliberately distinct from {@code VIEW}: it is what the same
 * request would otherwise have logged, EXCEPT the acting user's account is disabled - the specific visibility
 * gap the owner asked to close (the Phase 1 access-token-lag limitation: a token can stay valid for up to 15
 * minutes after deactivation; this does not fix that TTL, it makes any use of it during that window visible).
 */
public enum AuditAction {
    VIEW,
    DOWNLOAD,
    ACCESS_DENIED,
    AUTH_FAILED,
    TOKEN_USED_AFTER_DEACTIVATION,
    /** K4 (2026-12-20): a request refused with 429 by security.RateLimitFilter. Written once per client/user per
     *  window, not once per refused request, so a flood cannot fill this table. Fits audit_log.action VARCHAR(40);
     *  stored as the name (EnumType.STRING), so no migration. */
    RATE_LIMITED,
    /** C5 (security review 2): the scheduled integrity sweep found an item TAMPERED, its content NOT_FOUND, or a
     *  read-model row with no ledger record. Written by the system (no user, no IP). */
    INTEGRITY_ALERT,
    /** C5: the sweep found the Postgres projection out of step with the ledger and rewrote it from the ledger. */
    PROJECTION_RESYNCED,
    /** Retest follow-up 3 (D-117): an ADMIN started an integrity sweep on demand (POST /api/admin/integrity/run). */
    INTEGRITY_SWEEP_REQUESTED
}
