package com.blockevidence.backend.controller;

import java.util.Map;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.exception.ApiException;
import com.blockevidence.backend.integrity.IntegritySweepReport;
import com.blockevidence.backend.integrity.IntegritySweepService;
import com.blockevidence.backend.security.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** C5 (security review 2, D-112): the latest integrity sweep's full report, ADMIN only. */
@RestController
@RequestMapping("/api/admin/integrity")
@Tag(name = "Admin")
public class AdminIntegrityController {

    private final IntegritySweepService sweep;
    private final AuditService audit;

    public AdminIntegrityController(IntegritySweepService sweep, AuditService audit) {
        this.sweep = sweep;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize(Permissions.VIEW_INTEGRITY_REPORT)
    @Operation(summary = "Latest integrity sweep", description = "ADMIN only. The last completed scheduled sweep on "
            + "this instance: items checked, TAMPERED / content NOT_FOUND / missing-on-ledger ids, projection rows "
            + "re-synced from the ledger, IPFS pins no ledger record references (reported, never unpinned), and "
            + "items that could not be checked. 204 if no sweep has completed since startup.")
    public ResponseEntity<IntegritySweepReport> latest() {
        return sweep.lastReport().map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    /**
     * Retest follow-up 3 (D-117): one sweep now, in the background. 202 as soon as it is handed off; the result shows
     * up in GET /api/admin/integrity (and the health component) when it finishes. 409 while a sweep - scheduled or on
     * demand - is already running here, so repeated clicks cannot queue sweeps. The /api/** rate limit (K4, 120/min
     * per user) applies like any other call. Each accepted request writes an INTEGRITY_SWEEP_REQUESTED audit row.
     */
    @PostMapping("/run")
    @PreAuthorize(Permissions.RUN_INTEGRITY_SWEEP)
    @Operation(summary = "Run an integrity sweep now", description = "ADMIN only. Starts one sweep in the background "
            + "and returns 202 immediately; poll GET /api/admin/integrity for the result. 409 SWEEP_RUNNING if a sweep "
            + "is already running on this instance.")
    public ResponseEntity<Map<String, String>> run() {
        if (!sweep.startInBackground()) {
            throw new ApiException(HttpStatus.CONFLICT, "SWEEP_RUNNING", "An integrity sweep is already running");
        }
        try {
            audit.recordAction(AuditAction.INTEGRITY_SWEEP_REQUESTED, "integrity-sweep", "on-demand run started");
        } catch (RuntimeException e) {
            // The sweep has already started; a failed audit write must not turn its 202 into a 500 (and a retry into 409).
            org.slf4j.LoggerFactory.getLogger(AdminIntegrityController.class).warn("Could not audit an on-demand sweep: {}", e.toString());
        }
        return ResponseEntity.accepted().body(Map.of("status", "STARTED"));
    }
}
