package com.blockevidence.backend.service;

import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.crypto.ContentKeyService;
import com.blockevidence.backend.domain.CaseRole;
import com.blockevidence.backend.dto.AddMemberRequest;
import com.blockevidence.backend.dto.CaseResponse;
import com.blockevidence.backend.dto.CreateCaseRequest;
import com.blockevidence.backend.dto.EvidenceResponse;
import com.blockevidence.backend.dto.UpdateCaseRequest;
import com.blockevidence.backend.exception.ApiException;
import com.blockevidence.backend.model.CaseEvidenceLink;
import com.blockevidence.backend.model.CaseFile;
import com.blockevidence.backend.model.CaseMember;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.repository.CaseEvidenceLinkRepository;
import com.blockevidence.backend.repository.CaseFileRepository;
import com.blockevidence.backend.repository.CaseMemberRepository;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.AuthenticatedUser;
import com.blockevidence.backend.security.Role;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * E1/E2/E3: cases, their team, and the evidence linked to them. Called by CaseController. Entirely off-chain (C-06): the ledger
 * only ever sees the case NUMBER as a plain string on evidence records; {@code case_evidence} (E3) is what turns that string
 * into a real link, maintained by {@link EvidenceService#register}, not here (a case never creates or edits evidence).
 *
 * <p>Removing a team member deletes one membership row. That is not evidence, so C-02 (never delete evidence records) does not apply;
 * this is the only delete in the codebase and it is deliberately narrow: the lead officer cannot be removed. Changing the lead officer
 * never deletes anything; it changes roles in place.
 */
@Service
public class CaseService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CaseService.class);

    /** Who may lead a case: roles that work evidence. */
    static final Set<Role> CAN_LEAD = EnumSet.of(Role.COLLECTOR, Role.FORENSIC_ANALYST, Role.PROSECUTOR);

    private final CaseFileRepository cases;
    private final CaseMemberRepository members;
    private final CaseEvidenceLinkRepository evidenceLinks;
    private final UserRepository users;
    private final EvidenceService evidenceService;
    private final ContentKeyService contentKeys;
    private final AuditService audit;
    private final Clock clock;

    /**
     * Retest follow-up 2 (D-116, revised by the owner 2026-12-20): roles that see every case record. AUDITOR and JUDGE are
     * the read-only oversight roles (A5, same as for evidence); ADMIN manages teams and never gets content (D-108).
     * PROSECUTOR is deliberately NOT here: like every other role it sees the cases it leads, created (a creating
     * prosecutor also joins the team, D-108) or is on the team of, so case titles, descriptions and teams do not leak
     * across prosecutors. Seeing a case record is not seeing its evidence - GET /{id}/evidence stays filtered per item
     * by EvidenceAccessService.
     */
    static final Set<Role> SEES_ALL_CASES = EnumSet.of(Role.AUDITOR, Role.JUDGE, Role.ADMIN);

    public CaseService(CaseFileRepository cases, CaseMemberRepository members, CaseEvidenceLinkRepository evidenceLinks,
            UserRepository users, EvidenceService evidenceService, ContentKeyService contentKeys, AuditService audit,
            Clock clock) {
        this.cases = cases;
        this.members = members;
        this.evidenceLinks = evidenceLinks;
        this.users = users;
        this.evidenceService = evidenceService;
        this.contentKeys = contentKeys;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public CaseResponse create(CreateCaseRequest request, AuthenticatedUser creator) {
        if (cases.existsByCaseNumberIgnoreCase(request.caseNumber())) {
            throw new ApiException(HttpStatus.CONFLICT, "CASE_NUMBER_TAKEN", "A case with this number already exists");
        }
        User lead = requireLeadOfficer(request.leadOfficerId());
        CaseFile saved = cases.save(new CaseFile(request.caseNumber(), request.title(), request.description(), lead.getId(),
                creator.userId(), clock.instant()));
        members.save(new CaseMember(saved.getId(), lead.getId(), CaseRole.LEAD_OFFICER, creator.userId(), clock.instant()));
        // Live audit item 4a (DECISIONS D-108): the creator was not on the team, so they could not decrypt the case's
        // evidence (register wraps the key only for the registrant and current members). A PROSECUTOR creator now
        // joins as PROSECUTOR, unless they named themselves lead (already a member, and the unique case+user key
        // forbids a second row). An ADMIN creator is deliberately NOT added (owner decision 2026-12-20): ADMIN reads but
        // never works evidence (Permissions), and team membership would hand ADMIN every content key of the case.
        if (creator.role() == Role.PROSECUTOR && !creator.userId().equals(lead.getId())) {
            members.save(new CaseMember(saved.getId(), creator.userId(), CaseRole.PROSECUTOR, creator.userId(),
                    clock.instant()));
        }
        return toResponse(saved);
    }

    // Not @Transactional(readOnly): an out-of-scope read writes an ACCESS_DENIED audit row, which a read-only transaction
    // would refuse (and the failure would mark the caller's transaction rollback-only). Each repository call runs in
    // its own short transaction instead; nothing here needs a consistent snapshot across calls.
    public CaseResponse get(UUID caseId, AuthenticatedUser user) {
        return toResponse(loadVisible(caseId, user));
    }

    public List<CaseResponse> list(AuthenticatedUser user) {
        List<CaseFile> visible = seesAllCases(user) ? cases.findAllByOrderByCreatedAtDesc()
                : user == null ? List.of() : cases.findVisibleTo(user.userId());
        return visible.stream().map(this::toResponse).toList();
    }

    static boolean seesAllCases(AuthenticatedUser user) {
        return user != null && SEES_ALL_CASES.contains(user.role());
    }

    /** D-116: a scoped user sees a case they lead, created, or are on the team of. */
    boolean canSee(AuthenticatedUser user, CaseFile c) {
        if (user == null) {
            return false;
        }
        if (seesAllCases(user) || user.userId().equals(c.getLeadOfficerId()) || user.userId().equals(c.getCreatedBy())) {
            return true;
        }
        return members.existsByCaseIdAndUserId(c.getId(), user.userId());
    }

    /**
     * Loads a case for a read, or answers exactly as if it did not exist (same 404 body as {@link #load}) and writes an
     * ACCESS_DENIED audit row - the D-111 pattern for evidence, so a scoped user cannot probe which case ids exist.
     * The audit write is best-effort: its failure must not turn the 404 into a 500.
     */
    private CaseFile loadVisible(UUID caseId, AuthenticatedUser user) {
        CaseFile c = load(caseId);
        if (!canSee(user, c)) {
            try {
                // Own transaction: the write paths below call this inside theirs, which the 404 then rolls back.
                audit.recordDeniedIndependently(AuditAction.ACCESS_DENIED, "case:" + caseId, "case outside the caller's team (A5)");
            } catch (RuntimeException e) {
                log.warn("Could not audit a denied read of case {}: {}", caseId, e.toString());
            }
            throw notFound(caseId);
        }
        return c;
    }

    /**
     * E3: the full ledger records linked to this case, oldest first. One ledger call per item (like
     * {@code EvidenceService.findByCid}); this is a summary endpoint, not expected to be called per row of a list.
     */
    public List<EvidenceResponse> evidence(UUID caseId, AuthenticatedUser user) {
        // D-116: the case itself must be visible first; then each item is filtered by EvidenceAccessService (D-111).
        loadVisible(caseId, user);
        // A5 (D-111): only the linked items the caller may see; a non-member sees the case but none of its evidence
        // unless they registered, hold, are receiving or hold a key for an item.
        return evidenceLinks.findByCaseIdOrderByLinkedAtAsc(caseId).stream()
                .map(link -> evidenceService.findReadable(link.getEvidenceId(), user))
                .flatMap(java.util.Optional::stream).toList();
    }

    @Transactional
    public CaseResponse update(UUID caseId, UpdateCaseRequest request, AuthenticatedUser actor) {
        // D-116: MANAGE_CASES says the role may manage cases; this says it may manage THIS one. A scoped PROSECUTOR off
        // the team gets the same 404 as for a read, so the write paths cannot be used to probe or alter hidden cases.
        CaseFile file = loadVisible(caseId, actor);
        UUID newLead = null;
        if (request.leadOfficerId() != null && !request.leadOfficerId().equals(file.getLeadOfficerId())) {
            newLead = requireLeadOfficer(request.leadOfficerId()).getId();
        }
        file.update(request.title(), request.description(), newLead);
        final UUID incomingLead = newLead;
        if (incomingLead != null) {
            // The new lead becomes LEAD_OFFICER; the previous lead stays on the team as an INVESTIGATOR. Both are role changes on
            // existing rows (the unique key is case+user, and Hibernate flushes inserts before deletes, so delete-then-insert of
            // the same pair violates it: docs/bugs/case-lead-change-unique-violation.md).
            members.findByCaseIdOrderByAddedAtAsc(caseId).stream()
                    .filter(m -> m.getCaseRole() == CaseRole.LEAD_OFFICER)
                    .forEach(m -> {
                        m.changeRole(CaseRole.INVESTIGATOR);
                        members.save(m);
                    });
            members.findByCaseIdAndUserId(caseId, incomingLead).ifPresentOrElse(m -> {
                m.changeRole(CaseRole.LEAD_OFFICER);
                members.save(m);
            }, () -> members.save(new CaseMember(caseId, incomingLead, CaseRole.LEAD_OFFICER, actor.userId(), clock.instant())));
        }
        return toResponse(cases.save(file));
    }

    @Transactional
    public CaseResponse addMember(UUID caseId, AddMemberRequest request, AuthenticatedUser actor) {
        CaseFile file = loadVisible(caseId, actor);
        if (request.caseRole() == CaseRole.LEAD_OFFICER) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "USE_LEAD_OFFICER_FIELD",
                    "The lead officer is set through the case's leadOfficerId, not as a member role");
        }
        User user = users.findById(request.userId()).filter(User::isEnabled).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "The user does not exist or is inactive"));
        if (members.findByCaseIdAndUserId(caseId, user.getId()).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_A_MEMBER", "This user is already on the case team");
        }
        members.save(new CaseMember(caseId, user.getId(), request.caseRole(), actor.userId(), clock.instant()));
        // F3 (design section 5): access just GRANTED - re-wrap the content key of every evidence item already
        // linked to this case for the new member. Best-effort per item inside ContentKeyService; membership
        // itself must succeed even if a key backfill has a hiccup on one item.
        for (CaseEvidenceLink link : evidenceLinks.findByCaseIdOrderByLinkedAtAsc(caseId)) {
            contentKeys.reWrapForNewUser(link.getEvidenceId(), user.getId());
        }
        return toResponse(file);
    }

    @Transactional
    public CaseResponse removeMember(UUID caseId, UUID userId, AuthenticatedUser actor) {
        CaseFile file = loadVisible(caseId, actor);
        if (userId.equals(file.getLeadOfficerId())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CANNOT_REMOVE_LEAD_OFFICER",
                    "The lead officer cannot be removed; assign a different lead officer first");
        }
        CaseMember member = members.findByCaseIdAndUserId(caseId, userId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "That user is not on this case team"));
        members.delete(member);
        // F3 (design section 5/8): access just REVOKED - delete the removed user's wrapped copy for every
        // evidence item linked to this case. Not retroactive (a stated limit): content already decrypted before
        // this point is not protected, and the ECK itself is not rotated.
        for (CaseEvidenceLink link : evidenceLinks.findByCaseIdOrderByLinkedAtAsc(caseId)) {
            contentKeys.revoke(link.getEvidenceId(), userId);
        }
        return toResponse(file);
    }

    private User requireLeadOfficer(UUID userId) {
        User lead = users.findById(userId).filter(User::isEnabled).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "The lead officer does not exist or is inactive"));
        if (!CAN_LEAD.contains(lead.getRole())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LEAD_OFFICER",
                    "A user with role " + lead.getRole() + " cannot lead a case");
        }
        return lead;
    }

    private CaseFile load(UUID caseId) {
        return cases.findById(caseId).orElseThrow(() -> notFound(caseId));
    }

    private static ApiException notFound(UUID caseId) {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Case " + caseId + " does not exist");
    }

    private CaseResponse toResponse(CaseFile c) {
        List<CaseResponse.Member> team = members.findByCaseIdOrderByAddedAtAsc(c.getId()).stream()
                .map(m -> new CaseResponse.Member(m.getUserId(), m.getCaseRole(), m.getAddedBy(), m.getAddedAt())).toList();
        // E3: ids only here (cheap, no ledger call); GET /api/cases/{id}/evidence has the full records.
        List<String> evidenceIds = evidenceLinks.findByCaseIdOrderByLinkedAtAsc(c.getId()).stream()
                .map(CaseEvidenceLink::getEvidenceId).toList();
        return new CaseResponse(c.getId(), c.getCaseNumber(), c.getTitle(), c.getDescription(), c.getLeadOfficerId(),
                c.getStatus(), c.getCreatedBy(), c.getCreatedAt(), team, evidenceIds);
    }
}
