package com.blockevidence.backend.dto;

import java.time.Instant;

import com.blockevidence.backend.domain.EvidenceMetadata;
import com.blockevidence.backend.domain.EvidenceStatus;
import com.blockevidence.backend.domain.EvidenceType;

/**
 * B3: an evidence item as the API shows it. The top-level fields are the LEDGER's view (the source of
 * truth for integrity). {@code metadata} is the descriptive document fetched from IPFS; it is null with
 * {@code metadataAvailable=false} when it cannot be shown, so ledger information is never lost because
 * storage is down (F1); {@code metadataUnavailableReason} says why. {@code verification} is NOT_CHECKED unless the caller asked for it.
 */
public record EvidenceResponse(
        String evidenceId,
        String caseId,
        EvidenceType evidenceType,
        EvidenceStatus status,
        int version,
        String currentCustodian,
        String metadataCid,
        String metadataSha256,
        String fileCid,
        String fileSha256,
        Long fileSize,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        String lastAction,
        String lastReason,
        Disposal disposal,
        boolean metadataAvailable,
        MetadataUnavailableReason metadataUnavailableReason,
        EvidenceMetadata metadata,
        VerificationResponse verification) {

    /**
     * Live audit 2026-12-20 (item 5a): WHY {@code metadataAvailable} is false, null when it is true. Before this
     * field the frontend could not tell a user without a content key from an IPFS outage, and showed "storage
     * unreachable" to both. Telling a caller "you hold no key for this item" reveals nothing they could not already
     * learn from a 403 KEY_NOT_AUTHORISED on download.
     */
    public enum MetadataUnavailableReason {
        /** The caller has no wrapped content key for this item (F2/F3): not on the case team / not a transfer receiver. */
        NO_KEY,
        /** IPFS could not be reached or timed out (F1). */
        STORAGE_UNAVAILABLE,
        /** IPFS answered but does not have the document at this CID. */
        CONTENT_MISSING,
        /** The document was fetched but is oversized, fails to decrypt, or is not valid JSON. */
        UNREADABLE
    }

    /** {@code state} is NONE or PENDING; the other fields are set only while PENDING. */
    public record Disposal(String state, String requestedBy, Instant requestedAt, String reason) {
    }
}
