package com.blockevidence.backend.integrity;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * C5: the {@code integritySweep} component of /actuator/health - the latest sweep's time and result. Details are shown
 * to ADMIN only (management.endpoint.health.show-details: when-authorized). Deliberately UP even when the last sweep
 * found tampering: the service is working and the alert has gone out; turning health DOWN would fail the deploy
 * health check (deploy/health-check.sh) and the container restart policy over a data finding, not a fault. UNKNOWN
 * (which does not lower the overall status) until the first sweep on this instance has completed.
 */
@Component("integritySweep")
public class IntegritySweepHealthIndicator implements HealthIndicator {

    private final IntegritySweepService sweep;

    public IntegritySweepHealthIndicator(IntegritySweepService sweep) {
        this.sweep = sweep;
    }

    @Override
    public Health health() {
        return sweep.lastReport().map(r -> Health.up()
                        .withDetail("lastRunAt", r.finishedAt().toString())
                        .withDetail("result", r.result())
                        .withDetail("itemsChecked", r.itemsChecked())
                        .withDetail("tampered", r.tampered().size())
                        .withDetail("contentNotFound", r.contentNotFound().size())
                        .withDetail("missingOnLedger", r.missingOnLedger().size())
                        .withDetail("resynced", r.resynced().size())
                        .withDetail("orphanPins", r.orphanPins().size())
                        .withDetail("errors", r.errors().size())
                        .build())
                .orElseGet(() -> Health.unknown().withDetail("detail", "No integrity sweep has completed on this instance yet").build());
    }
}
