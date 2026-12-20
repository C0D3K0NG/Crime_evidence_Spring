package com.blockevidence.backend.integrity;

import java.time.Instant;
import java.util.List;

/**
 * C5: what one sweep found. Lists hold evidence ids (or CIDs for {@code orphanPins}); {@code errors} are items the
 * sweep could not check this time (e.g. IPFS down), each "id: reason", so a partial sweep is visible as partial.
 * Contains no personal data and no content - ids, CIDs and counts only - so it is safe for the ADMIN endpoint and log.
 */
public record IntegritySweepReport(
        Instant startedAt,
        Instant finishedAt,
        int itemsChecked,
        int verified,
        List<String> tampered,
        List<String> contentNotFound,
        List<String> missingOnLedger,
        List<String> resynced,
        List<String> orphanPins,
        List<String> errors) {

    public boolean clean() {
        return tampered.isEmpty() && contentNotFound.isEmpty() && missingOnLedger.isEmpty() && errors.isEmpty();
    }

    public String result() {
        if (!tampered.isEmpty() || !contentNotFound.isEmpty() || !missingOnLedger.isEmpty()) {
            return "ALERTS";
        }
        return errors.isEmpty() ? "CLEAN" : "INCOMPLETE";
    }
}
