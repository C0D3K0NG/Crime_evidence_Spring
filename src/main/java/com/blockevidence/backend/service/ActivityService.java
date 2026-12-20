package com.blockevidence.backend.service;

import org.springframework.data.domain.Page;
import com.blockevidence.backend.dto.ActivityEntryResponse;
import com.blockevidence.backend.dto.PageResponse;
import com.blockevidence.backend.sync.EvidenceActivity;
import com.blockevidence.backend.sync.EvidenceActivityRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * H3 (design docs/G3_SYNC_DESIGN.md section 11): recent actions, from evidence_activity (G3), ordered by
 * ledger_at DESC. A5 (2026-12-20, D-111): limited to the caller's ReadScope; {@code caseId} only narrows it further.
 */
@Service
public class ActivityService {

    private static final int MAX_PAGE_SIZE = 200;

    private final EvidenceActivityRepository activities;

    public ActivityService(EvidenceActivityRepository activities) {
        this.activities = activities;
    }

    public PageResponse<ActivityEntryResponse> feed(String caseId, int page, int size, EvidenceAccessService.ReadScope scope) {
        var pageable = PageRequest.of(page, Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        if (scope.isEmpty()) {
            return PageResponse.of(Page.<EvidenceActivity>empty(pageable).map(ActivityService::toResponse));
        }
        boolean byCase = caseId != null && !caseId.isBlank();
        var result = scope.everything()
                ? (byCase ? activities.findByCaseIdOrderByLedgerAtDesc(caseId, pageable)
                        : activities.findAllByOrderByLedgerAtDesc(pageable))
                : (byCase ? activities.findByCaseIdAndEvidenceIdInOrderByLedgerAtDesc(caseId, scope.idList(), pageable)
                        : activities.findByEvidenceIdInOrderByLedgerAtDesc(scope.idList(), pageable));
        return PageResponse.of(result.map(ActivityService::toResponse));
    }

    private static ActivityEntryResponse toResponse(EvidenceActivity a) {
        return new ActivityEntryResponse(a.getTxId(), a.getEvidenceId(), a.getCaseId(), a.getVersion(),
                a.getAction().name(), a.getActorId(), a.getActorRole(), a.getReason(), a.getLedgerAt());
    }
}
