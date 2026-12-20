package com.blockevidence.backend.service;

import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.crypto.EvidenceContentKeyRepository;
import com.blockevidence.backend.exception.ApiException;
import com.blockevidence.backend.ledger.LedgerEvidenceRecord;
import com.blockevidence.backend.ledger.LedgerService;
import com.blockevidence.backend.repository.CaseEvidenceLinkRepository;
import com.blockevidence.backend.repository.CaseMemberRepository;
import com.blockevidence.backend.security.AuthenticatedUser;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.sync.EvidenceProjectionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * A5 (security review 2, 2026-12-20, DECISIONS D-111): the ONE place that decides whether a user may see an evidence
 * item at all - its ledger fields, history, custody timeline, verification, report, and its presence in any list or
 * count. Content (metadata/file) additionally still needs a wrapped key (F2/F3, ContentKeyService.unwrap); this check
 * comes first and does not replace that one.
 *
 * <p>Rule: AUDITOR, JUDGE and ADMIN see every item (oversight/read-only roles; ADMIN still never gets content - it is in
 * no wrap path). Everyone else (COLLECTOR, FORENSIC_ANALYST, PROSECUTOR) sees an item only if they are
 * <ul>
 *   <li>a member of the case it is linked to (case_evidence -> case_members),</li>
 *   <li>its registrant (ledger createdBy),</li>
 *   <li>its current custodian,</li>
 *   <li>the receiver of its PENDING custody transfer, or</li>
 *   <li>a holder of a wrapped content key for it (e.g. kept after a case they left, or wrapped explicitly).</li>
 * </ul>
 *
 * <p>Two entry points, so the per-item check and the list filters cannot drift apart:
 * {@link #requireReadable} for one record (every read and write endpoint calls it BEFORE doing anything, so an
 * out-of-scope write fails before the ledger is touched), and {@link #scopeFor} for list/aggregate queries, built from
 * the same five sources. A refusal is a 404 with exactly the body a missing item produces (the item's existence is not
 * revealed) plus an ACCESS_DENIED audit row (A6).
 */
@Service
public class EvidenceAccessService {

    private static final Logger log = LoggerFactory.getLogger(EvidenceAccessService.class);

    /** Roles that read every item's ledger fields. Content still needs a wrapped key. */
    static final Set<Role> SEES_ALL = EnumSet.of(Role.AUDITOR, Role.JUDGE, Role.ADMIN);

    private final LedgerService ledger;
    private final CaseEvidenceLinkRepository links;
    private final CaseMemberRepository members;
    private final EvidenceContentKeyRepository contentKeys;
    private final EvidenceProjectionRepository projections;
    private final AuditService audit;

    public EvidenceAccessService(LedgerService ledger, CaseEvidenceLinkRepository links, CaseMemberRepository members,
            EvidenceContentKeyRepository contentKeys, EvidenceProjectionRepository projections, AuditService audit) {
        this.ledger = ledger;
        this.links = links;
        this.members = members;
        this.contentKeys = contentKeys;
        this.projections = projections;
        this.audit = audit;
    }

    /** The response for a missing item AND for an item outside the caller's scope: identical on purpose. */
    public static ApiException notFound(String evidenceId) {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Evidence " + evidenceId + " does not exist");
    }

    public boolean seesEverything(AuthenticatedUser user) {
        return user != null && SEES_ALL.contains(user.role());
    }

    /** The per-item rule. Cheapest checks first: the record's own fields need no query. */
    public boolean canRead(AuthenticatedUser user, LedgerEvidenceRecord record) {
        if (user == null) {
            return false;
        }
        if (seesEverything(user)) {
            return true;
        }
        String me = user.userId().toString();
        if (me.equalsIgnoreCase(record.createdBy()) || me.equalsIgnoreCase(record.currentCustodian())) {
            return true;
        }
        var transfer = record.transfer();
        if (transfer != null && transfer.state() == LedgerEvidenceRecord.TransferState.PENDING
                && me.equalsIgnoreCase(transfer.to())) {
            return true;
        }
        boolean member = links.findByEvidenceId(record.evidenceId())
                .map(link -> members.existsByCaseIdAndUserId(link.getCaseId(), user.userId()))
                .orElse(false);
        return member || contentKeys.existsByEvidenceIdAndUserId(record.evidenceId(), user.userId());
    }

    /**
     * Throws the not-found 404 (and audits ACCESS_DENIED) if {@code user} may not see {@code record}. Callers have
     * already loaded the record, so a genuinely missing item has produced the same 404 before reaching here.
     */
    public LedgerEvidenceRecord requireReadable(AuthenticatedUser user, LedgerEvidenceRecord record) {
        if (!canRead(user, record)) {
            denied(record.evidenceId());
            throw notFound(record.evidenceId());
        }
        return record;
    }

    /** Loads the current record and applies {@link #requireReadable}: the guard for write paths and history reads. */
    public LedgerEvidenceRecord requireReadable(AuthenticatedUser user, String evidenceId) {
        LedgerEvidenceRecord record = ledger.getEvidence(evidenceId).orElseThrow(() -> notFound(evidenceId));
        return requireReadable(user, record);
    }

    /** Audits a refusal without throwing: used where an item is silently left out (by-cid) rather than refused. */
    public void denied(String evidenceId) {
        try {
            audit.recordDenied(AuditAction.ACCESS_DENIED, evidenceId, "outside the caller's case scope (A5)");
        } catch (RuntimeException e) {
            // An audit failure must not turn a 404 into a 500 (or reveal the item through a different error).
            log.warn("Could not audit an A5 denial on {}: {}", evidenceId, e.toString());
        }
    }

    /**
     * The set form of {@link #canRead}, for search, dashboard, activity and notifications. One SQL query covers case
     * membership, registrant, custodian and wrapped keys (from the G3 projection, which can lag the ledger by the
     * sync interval); pending-transfer receivers come from the ledger's own index, as the custody inbox does.
     */
    public ReadScope scopeFor(AuthenticatedUser user) {
        if (seesEverything(user)) {
            return ReadScope.EVERYTHING;
        }
        Set<String> ids = new HashSet<>(projections.findReadableEvidenceIds(user.userId(), user.userId().toString()));
        try {
            ids.addAll(ledger.findPendingTransferIds(user.userId().toString()));
        } catch (RuntimeException e) {
            // A ledger outage must not empty the user's whole evidence list; they lose only the pending-inbox items
            // they are not otherwise involved with, until the ledger answers again.
            log.warn("A5 scope for {}: pending transfers unavailable ({}), continuing without them", user.userId(),
                    e.toString());
        }
        return new ReadScope(false, Set.copyOf(ids));
    }

    /** Either every item, or exactly these ids. {@link #ids()} is only meaningful when {@code everything} is false. */
    public record ReadScope(boolean everything, Set<String> ids) {

        public static final ReadScope EVERYTHING = new ReadScope(true, Set.of());

        public boolean permits(String evidenceId) {
            return everything || ids.contains(evidenceId);
        }

        /** True when nothing at all is visible: callers skip their query (an empty SQL IN list is invalid). */
        public boolean isEmpty() {
            return !everything && ids.isEmpty();
        }

        public Collection<String> idList() {
            return List.copyOf(ids);
        }
    }
}
