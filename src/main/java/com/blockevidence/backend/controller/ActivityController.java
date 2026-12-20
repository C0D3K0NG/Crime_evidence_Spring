package com.blockevidence.backend.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.blockevidence.backend.security.AuthenticatedUser;
import com.blockevidence.backend.service.EvidenceAccessService;
import com.blockevidence.backend.dto.ActivityEntryResponse;
import com.blockevidence.backend.dto.PageResponse;
import com.blockevidence.backend.security.Permissions;
import com.blockevidence.backend.service.ActivityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** H3. */
@RestController
@RequestMapping("/api/activity")
@Tag(name = "Activity", description = "The live activity feed, served from G3's off-chain read model, never "
        + "the ledger directly.")
public class ActivityController {

    private final ActivityService activityService;
    private final EvidenceAccessService access;

    public ActivityController(ActivityService activityService, EvidenceAccessService access) {
        this.activityService = activityService;
        this.access = access;
    }

    @GetMapping
    @PreAuthorize(Permissions.READ_EVIDENCE)
    @Operation(summary = "Recent activity", description = "Any authenticated role. Ledger events on items in the "
            + "caller's A5 scope, newest first; `caseId` narrows the result further. `size` is capped at 200.")
    public PageResponse<ActivityEntryResponse> feed(@RequestParam(required = false) String caseId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return activityService.feed(caseId, page, size, access.scopeFor(user));
    }
}
