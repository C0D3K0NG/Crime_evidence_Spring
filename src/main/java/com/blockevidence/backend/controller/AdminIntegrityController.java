package com.blockevidence.backend.controller;

import com.blockevidence.backend.integrity.IntegritySweepReport;
import com.blockevidence.backend.integrity.IntegritySweepService;
import com.blockevidence.backend.security.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** C5 (security review 2, D-112): the latest integrity sweep's full report, ADMIN only. */
@RestController
@RequestMapping("/api/admin/integrity")
@Tag(name = "Admin")
public class AdminIntegrityController {

    private final IntegritySweepService sweep;

    public AdminIntegrityController(IntegritySweepService sweep) {
        this.sweep = sweep;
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
}
