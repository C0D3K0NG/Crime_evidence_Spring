package com.blockevidence.backend.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.blockevidence.backend.security.AuthenticatedUser;
import com.blockevidence.backend.service.EvidenceAccessService;
import com.blockevidence.backend.dto.DashboardResponse;
import com.blockevidence.backend.security.Permissions;
import com.blockevidence.backend.service.DashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** H2. Aggregate counts only, same read policy as evidence itself (any authenticated role). */
@RestController
@RequestMapping("/api/dashboard")
@Tag(name = "Dashboard", description = "Aggregate counts over the G3 off-chain read model - totals by status/"
        + "type, top 20 cases by evidence count, activity for the last 30 days by day.")
public class DashboardController {

    private final DashboardService dashboardService;
    private final EvidenceAccessService access;

    public DashboardController(DashboardService dashboardService, EvidenceAccessService access) {
        this.dashboardService = dashboardService;
        this.access = access;
    }

    @GetMapping
    @PreAuthorize(Permissions.READ_EVIDENCE)
    @Operation(summary = "Dashboard summary", description = "Any authenticated role, counted over the caller's A5 "
            + "scope only (AUDITOR/JUDGE/ADMIN: everything; others: their cases, items they registered, hold, are "
            + "receiving or hold a key for). No personal data beyond the opaque user ids already exposed elsewhere.")
    public DashboardResponse dashboard(@AuthenticationPrincipal AuthenticatedUser user) {
        return dashboardService.dashboard(access.scopeFor(user));
    }
}
