package com.blockevidence.backend.service;

import com.blockevidence.backend.ledger.LedgerEvidenceRecord;
import com.blockevidence.backend.ledger.LedgerService;
import com.blockevidence.backend.security.AuthenticatedUser;

/**
 * Test helper: an EvidenceAccessService that lets every caller see every item, for unit tests written BEFORE A5 that
 * test something else (encryption, retries, custody steps). The A5 rule itself is tested against the real class in
 * EvidenceAccessServiceTest and the A5 integration test - nothing here stands in for those.
 */
public final class TestAccess {

    private TestAccess() {
    }

    public static EvidenceAccessService permissive(LedgerService ledger) {
        return new EvidenceAccessService(ledger, null, null, null, null, null) {
            @Override
            public boolean canRead(AuthenticatedUser user, LedgerEvidenceRecord record) {
                return true;
            }

            @Override
            public ReadScope scopeFor(AuthenticatedUser user) {
                return ReadScope.EVERYTHING;
            }
        };
    }
}
