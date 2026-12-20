package com.blockevidence.backend.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import com.blockevidence.backend.config.UploadProperties;
import com.blockevidence.backend.crypto.AesGcmCodec;
import com.blockevidence.backend.crypto.ContentKeyService;
import com.blockevidence.backend.domain.Cid;
import com.blockevidence.backend.domain.EvidenceMetadata;
import com.blockevidence.backend.domain.EvidenceType;
import com.blockevidence.backend.dto.DisposalDecisionBody;
import com.blockevidence.backend.dto.DisposalRequestBody;
import com.blockevidence.backend.dto.EvidenceResponse;
import com.blockevidence.backend.dto.FileDescriptor;
import com.blockevidence.backend.dto.HistoryEntryResponse;
import com.blockevidence.backend.dto.RegisterEvidenceRequest;
import com.blockevidence.backend.dto.UpdateEvidenceRequest;
import com.blockevidence.backend.dto.VerificationResponse;
import com.blockevidence.backend.exception.ApiException;
import com.blockevidence.backend.ledger.LedgerActor;
import com.blockevidence.backend.ledger.LedgerErrorCode;
import com.blockevidence.backend.ledger.LedgerEvidenceRecord;
import com.blockevidence.backend.ledger.LedgerException;
import com.blockevidence.backend.ledger.LedgerHistoryEntry;
import com.blockevidence.backend.ledger.LedgerNewEvidence;
import com.blockevidence.backend.ledger.LedgerService;
import com.blockevidence.backend.model.CaseEvidenceLink;
import com.blockevidence.backend.model.CaseFile;
import com.blockevidence.backend.model.CaseMember;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.notification.NotificationService;
import com.blockevidence.backend.repository.CaseEvidenceLinkRepository;
import com.blockevidence.backend.repository.CaseFileRepository;
import com.blockevidence.backend.repository.CaseMemberRepository;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.AuthenticatedUser;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.storage.ContentNotFoundException;
import com.blockevidence.backend.storage.IpfsClient;
import com.blockevidence.backend.storage.StorageUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * B1-B5, C1, C3: evidence use cases. Called by EvidenceController; talks to the ledger only through
 * LedgerService and to IPFS only through IpfsClient (C-01).
 *
 * <p>Register order (ARCHITECTURE.md 5.4): resolve and validate the case (E3) first (cheapest check, so a bad
 * case number fails before any storage work), then hash-while-uploading the file to IPFS, then the metadata
 * document to IPFS, and only then the ledger write. The ledger is last so a failure can never leave a ledger
 * entry pointing at content that was never stored. If the ledger write fails, the pins made for it are removed
 * (compensation), except any the ledger still references, see {@link #compensate}. After the ledger write
 * succeeds, the off-chain case link (E3, {@code case_evidence}) is written; the ledger record's own {@code caseId}
 * string is unaffected if that insert fails (see the E3 write-up for the residual gap this leaves).
 */
@Service
public class EvidenceService {

    private static final Logger log = LoggerFactory.getLogger(EvidenceService.class);
    private static final int MAX_METADATA_BYTES = 1024 * 1024;
    // F5: mirrors sync.EventSyncListener's tier-1 local retry exactly (same attempt count and fixed delay,
    // docs/G3_SYNC_DESIGN.md section 9) - a proven, already-approved shape for "a short, bounded retry burst
    // on a transient failure", reused here rather than inventing a second retry policy.
    private static final int LEDGER_WRITE_RETRY_ATTEMPTS = 3;
    private static final long LEDGER_WRITE_RETRY_DELAY_MS = 200;

    private final LedgerService ledger;
    private final IpfsClient ipfs;
    private final VerificationService verification;
    private final JsonMapper json;
    private final UploadProperties upload;
    private final CaseFileRepository cases;
    private final CaseEvidenceLinkRepository caseLinks;
    private final CaseMemberRepository caseMembers;
    private final NotificationService notifications;
    private final ContentKeyService contentKeys;
    private final UserRepository users;
    private final EvidenceAccessService access;
    private final Clock clock;

    public EvidenceService(LedgerService ledger, IpfsClient ipfs, VerificationService verification, JsonMapper json,
            UploadProperties upload, CaseFileRepository cases, CaseEvidenceLinkRepository caseLinks,
            CaseMemberRepository caseMembers, NotificationService notifications, ContentKeyService contentKeys,
            UserRepository users, EvidenceAccessService access, Clock clock) {
        this.ledger = ledger;
        this.ipfs = ipfs;
        this.verification = verification;
        this.json = json;
        this.upload = upload;
        this.cases = cases;
        this.caseLinks = caseLinks;
        this.caseMembers = caseMembers;
        this.notifications = notifications;
        this.contentKeys = contentKeys;
        this.users = users;
        this.access = access;
        this.clock = clock;
    }

    private record StoredFile(String cid, String sha256, long size, String name, String contentType) {
    }

    private record StoredDocument(String cid, String sha256) {
    }

    /** {@code reason} is null exactly when {@code metadata} is present. */
    private record MetadataResult(EvidenceMetadata metadata, EvidenceResponse.MetadataUnavailableReason reason) {
        static MetadataResult unavailable(EvidenceResponse.MetadataUnavailableReason reason) {
            return new MetadataResult(null, reason);
        }

        boolean available() {
            return reason == null;
        }
    }

    // ---------------------------------------------------------------------------------- B1, B2, C1

    /**
     * Registers evidence. {@code user} is the ONLY source of who registered it (C-05): the request DTO has
     * no such field, so nothing a client sends can override it.
     */
    public EvidenceResponse register(RegisterEvidenceRequest request, MultipartFile file, AuthenticatedUser user) {
        boolean digital = request.type() == EvidenceType.DIGITAL;
        boolean hasFile = file != null && !file.isEmpty();
        if (digital && !hasFile) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FILE_REQUIRED", "DIGITAL evidence requires a file upload");
        }
        if (!digital && file != null && !file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FILE_NOT_ALLOWED", "PHYSICAL evidence cannot have a file");
        }
        if (hasFile) {
            requireAllowedContentType(file.getContentType());
        }
        // E3: the caseId must name a real case (checked first, before any IPFS work is spent). Case-insensitive,
        // same as the uniqueness check E1 uses, so "the same" number in different letter case still resolves.
        CaseFile caseFile = cases.findByCaseNumberIgnoreCase(request.caseId()).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "CASE_NOT_FOUND",
                        "No case with number '" + request.caseId() + "' exists; create it first (POST /api/cases)"));

        LedgerActor actor = actor(user);
        String evidenceId = "EV-" + UUID.randomUUID();
        List<String> pinned = new ArrayList<>();
        // F2 (docs/F2_F3_ENVELOPE_ENCRYPTION_DESIGN.md section 3): one AES-256 content key (ECK) for this
        // evidence item, reused for the file and every future metadata version. Never persisted; wrapped per
        // authorised user below and discarded once this method returns.
        byte[] eck = contentKeys.newKey();
        try {
            StoredFile stored = hasFile ? storeFile(file, pinned, eck) : null;
            EvidenceMetadata metadata = new EvidenceMetadata(EvidenceMetadata.SCHEMA_VERSION, evidenceId,
                    request.caseId(), request.type(), request.description(), request.location(), request.notes(),
                    request.collectedAt(), actor.userId(),
                    stored == null ? null : new EvidenceMetadata.FileInfo(stored.name(), stored.contentType(),
                            stored.size(), stored.sha256()),
                    1, null);
            StoredDocument document = storeMetadata(metadata, pinned, eck);
            // Design section 5: wrapping for the REGISTRANT is mandatory here, in the same try/compensate block
            // as the storage calls - a failure (e.g. no provisioned keypair) aborts registration and unpins,
            // exactly like any other pre-ledger storage failure, so nothing is ever created that nobody can read.
            contentKeys.wrapForRegistrant(evidenceId, user.userId(), eck);
            // Other current case members: best-effort (design section 5/8), still inside this block so it runs
            // before the ledger write, but a failure for one of THEM does not abort registration.
            for (CaseMember member : caseMembers.findByCaseIdOrderByAddedAtAsc(caseFile.getId())) {
                if (!member.getUserId().equals(user.userId())) {
                    contentKeys.wrapBestEffort(evidenceId, member.getUserId(), eck);
                }
            }
            createEvidenceWithRetry(new LedgerNewEvidence(evidenceId, request.caseId(), request.type(), document.cid(),
                    document.sha256(), stored == null ? null : stored.cid(), stored == null ? null : stored.sha256(),
                    stored == null ? null : stored.size()), actor);
        } catch (RuntimeException e) {
            compensate(pinned);
            throw e;
        }
        // The ledger write succeeded, so the evidence exists and is correct (its own caseId string is the source
        // of truth) regardless of what happens next; this just makes it findable from the case (E3).
        caseLinks.save(new CaseEvidenceLink(caseFile.getId(), evidenceId, user.userId(), clock.instant()));
        return get(evidenceId, false, user);
    }

    /**
     * F5: retries ONLY on a genuine Fabric-level MVCC read conflict
     * ({@link LedgerErrorCode#CONCURRENT_WRITE_CONFLICT}) - that transaction never committed (design note on the
     * enum itself), so resubmitting the EXACT SAME arguments is safe, and {@code evidenceId} is a fresh
     * server-generated id no other write could ever contend for (confirmed by reading the chaincode:
     * {@code CreateEvidence} reads/writes only keys derived from this call's own arguments, never a shared or
     * pre-existing one). Any other {@link LedgerException} - including the chaincode's own
     * {@code VERSION_CONFLICT} - is NOT retried: retrying a stale expectedVersion with the same arguments would
     * just fail the same way again, and this call carries none anyway (creation has no prior version to be
     * stale about). A caller of this method still gets {@link #compensate} on final failure, unchanged.
     */
    private void createEvidenceWithRetry(LedgerNewEvidence newEvidence, LedgerActor actor) {
        for (int attempt = 1; attempt <= LEDGER_WRITE_RETRY_ATTEMPTS; attempt++) {
            try {
                ledger.createEvidence(newEvidence, actor);
                return;
            } catch (LedgerException e) {
                if (e.ledgerCode() != LedgerErrorCode.CONCURRENT_WRITE_CONFLICT || attempt == LEDGER_WRITE_RETRY_ATTEMPTS) {
                    throw e;
                }
                log.warn("ledger write retry {}/{} for {} after a concurrent write conflict", attempt,
                        LEDGER_WRITE_RETRY_ATTEMPTS, newEvidence.evidenceId());
                sleep(LEDGER_WRITE_RETRY_DELAY_MS);
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private StoredFile storeFile(MultipartFile file, List<String> pinned, byte[] eck) {
        String name = safeFileName(file.getOriginalFilename());
        try {
            // C1's streaming property is preserved: plaintext flows in, is counted (to sanity-check the whole
            // upload was read), encrypted (F2), then hashed again - the hash pinned/recorded is of the CIPHERTEXT,
            // never the plaintext (design section 7), so VerificationService needs no key to check it later.
            HashingInputStream plainCount = new HashingInputStream(file.getInputStream());
            InputStream encrypted = AesGcmCodec.encryptingStream(eck, plainCount);
            try (HashingInputStream cipherHash = new HashingInputStream(encrypted)) {
                String cid = ipfs.pin(cipherHash, name);
                pinned.add(cid);
                if (plainCount.byteCount() != file.getSize()) {
                    // The whole upload must have been read; anything else means the CID is for truncated content.
                    throw new IllegalStateException("Uploaded " + plainCount.byteCount() + " bytes but the file has "
                            + file.getSize());
                }
                // The reported size is the PLAINTEXT byte count (what a person/report cares about), not the
                // longer ciphertext blob actually pinned (IV + tag overhead, AesGcmCodec.OVERHEAD_BYTES).
                return new StoredFile(cid, cipherHash.sha256Hex(), plainCount.byteCount(), name, file.getContentType());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private StoredDocument storeMetadata(EvidenceMetadata metadata, List<String> pinned, byte[] eck) {
        byte[] bytes = json.writeValueAsBytes(metadata);
        byte[] ciphertext = AesGcmCodec.encrypt(eck, bytes);
        String cid = ipfs.pin(new ByteArrayInputStream(ciphertext), metadata.evidenceId() + ".v"
                + metadata.metadataVersion() + ".json");
        pinned.add(cid);
        return new StoredDocument(cid, Sha256.hex(ciphertext));
    }

    /**
     * Undoes pins whose ledger write failed (F5, compensation only; retry is Phase 5). Safety rule: a
     * CID is unpinned ONLY if the ledger confirms no evidence references it. The same file registered
     * twice shares one CID, so blindly unpinning could destroy content another record depends on. If the
     * ledger cannot be asked (the likely reason we are here) nothing is unpinned: an orphaned pin costs
     * disk space, a wrongly removed pin loses evidence.
     */
    private void compensate(List<String> pinned) {
        for (String cid : pinned) {
            try {
                if (ledger.findEvidenceIdsByCid(cid).isEmpty()) {
                    ipfs.unpin(cid);
                }
            } catch (RuntimeException e) {
                log.warn("Left orphaned pin {} in place: could not confirm it is unreferenced ({})", cid,
                        e.getClass().getSimpleName());
            }
        }
    }

    // ------------------------------------------------------------------------------- B3, C3, versions

    // A5 (D-111): every method below that takes an evidence id passes the record through access.requireReadable
    // BEFORE doing anything else - an out-of-scope caller gets the same 404 as for a missing item (and an
    // ACCESS_DENIED audit row), and an out-of-scope WRITE fails before the ledger or IPFS is touched.

    public EvidenceResponse get(String evidenceId, boolean verify, AuthenticatedUser user) {
        LedgerEvidenceRecord record = access.requireReadable(user, load(evidenceId));
        VerificationResponse result = verify ? verification.verify(record) : VerificationResponse.notChecked(evidenceId);
        alertIfTampered(record, result);
        return toResponse(record, result, user);
    }

    public List<EvidenceResponse> findByCid(String cid, AuthenticatedUser user) {
        if (!Cid.isValid(cid)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CID", "Not a valid content identifier");
        }
        // A5: items outside the caller's scope are left out (and audited), never refused one by one - a 404 for the
        // whole call when nothing visible remains, exactly as when no item references the CID.
        List<EvidenceResponse> found = new java.util.ArrayList<>();
        for (String id : ledger.findEvidenceIdsByCid(cid)) {
            ledger.getEvidence(id).ifPresent(record -> {
                if (access.canRead(user, record)) {
                    found.add(toResponse(record, VerificationResponse.notChecked(id), user));
                } else {
                    access.denied(id);
                }
            });
        }
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "No evidence references this CID");
        }
        return found;
    }

    /** B4: any earlier version stays readable, with the metadata document that version pointed at. */
    public EvidenceResponse getVersion(String evidenceId, int version, AuthenticatedUser user) {
        access.requireReadable(user, evidenceId); // scope is decided on the CURRENT record, not the old version's
        LedgerEvidenceRecord record = ledger.getHistory(evidenceId).stream()
                .map(LedgerHistoryEntry::record)
                .filter(r -> r.version() == version)
                .findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND",
                        "Evidence " + evidenceId + " has no version " + version));
        return toResponse(record, VerificationResponse.notChecked(evidenceId), user);
    }

    public List<HistoryEntryResponse> history(String evidenceId, AuthenticatedUser user) {
        access.requireReadable(user, evidenceId);
        return ledger.getHistory(evidenceId).stream().map(entry -> {
            LedgerEvidenceRecord r = entry.record();
            return new HistoryEntryResponse(r.version(), entry.txId(), entry.timestamp(), r.lastAction().name(),
                    r.status(), r.metadataCid(), r.updatedBy(), r.updatedByRole(), r.lastReason());
        }).toList();
    }

    public VerificationResponse verify(String evidenceId, AuthenticatedUser user) {
        LedgerEvidenceRecord record = access.requireReadable(user, load(evidenceId));
        VerificationResponse result = verification.verify(record);
        alertIfTampered(record, result);
        return result;
    }

    /** H4: a tamper alert is NOT a ledger event (G3 never sees it) - raised here, the moment a verify call
     *  finds TAMPERED, independent of the sync pipeline. */
    private void alertIfTampered(LedgerEvidenceRecord record, VerificationResponse result) {
        if (result.status() == com.blockevidence.backend.domain.VerificationStatus.TAMPERED) {
            notifications.notifyTamperAlert(record.evidenceId(), record.caseId(), record.currentCustodian());
        }
    }

    // ------------------------------------------------------------------------------------------ B4

    public EvidenceResponse update(String evidenceId, UpdateEvidenceRequest request, AuthenticatedUser user) {
        LedgerEvidenceRecord current = access.requireReadable(user, load(evidenceId));
        if (current.version() != request.expectedVersion()) {
            // Checked here too so a stale request fails before anything is written to IPFS.
            throw new LedgerException(LedgerErrorCode.VERSION_CONFLICT, "Expected version " + request.expectedVersion()
                    + " but the record is at version " + current.version());
        }
        // F2 (design section 6): update() needs the ECK to encrypt the new version, so it must unwrap it first -
        // using the ACTING user's own wrapped copy. A side effect worth being explicit about: a user with no
        // wrapped-key row for this item cannot update it (403), which is new for encrypted evidence - today ANY
        // authenticated role can update ANY evidence item (A5 gap, KNOWN_GAPS section D).
        byte[] eck = contentKeys.unwrap(evidenceId, user.userId()).orElseThrow(() ->
                new ApiException(HttpStatus.FORBIDDEN, "KEY_NOT_AUTHORISED",
                        "You are not authorised to decrypt evidence " + evidenceId));
        EvidenceMetadata base = readVerifiedMetadata(current, eck);
        EvidenceMetadata next = new EvidenceMetadata(EvidenceMetadata.SCHEMA_VERSION, base.evidenceId(),
                base.caseId(), base.evidenceType(),
                request.description() != null ? request.description() : base.description(),
                request.location() != null ? request.location() : base.location(),
                request.notes() != null ? request.notes() : base.notes(),
                base.collectedAt(), base.collectorId(), base.file(), base.metadataVersion() + 1,
                current.metadataCid());

        List<String> pinned = new ArrayList<>();
        try {
            StoredDocument document = storeMetadata(next, pinned, eck);
            ledger.updateEvidence(evidenceId, request.expectedVersion(), document.cid(), document.sha256(),
                    request.reason(), actor(user));
        } catch (RuntimeException e) {
            compensate(pinned);
            throw e;
        }
        return get(evidenceId, false, user);
    }

    /**
     * The current metadata is the base of the next version, so it is hash-checked against the ledger first:
     * building on tampered metadata would launder the tampering into a fresh, ledger-blessed version. The hash
     * check is over the CIPHERTEXT (design section 7, unchanged shape from before F2); decryption is a new step
     * only after that check passes.
     */
    private EvidenceMetadata readVerifiedMetadata(LedgerEvidenceRecord record, byte[] eck) {
        byte[] ciphertext;
        try {
            ciphertext = ipfs.read(record.metadataCid(),
                    in -> in.readNBytes(MAX_METADATA_BYTES + AesGcmCodec.OVERHEAD_BYTES + 1));
        } catch (ContentNotFoundException e) {
            throw new ApiException(HttpStatus.CONFLICT, "METADATA_UNAVAILABLE",
                    "The current metadata document is missing from storage, so it cannot be updated");
        }
        if (ciphertext.length > MAX_METADATA_BYTES + AesGcmCodec.OVERHEAD_BYTES
                || !Sha256.hex(ciphertext).equals(record.metadataSha256())) {
            throw new ApiException(HttpStatus.CONFLICT, "INTEGRITY_CHECK_FAILED",
                    "The stored metadata does not match the ledger hash; refusing to build on it");
        }
        byte[] plaintext;
        try {
            plaintext = AesGcmCodec.decrypt(eck, ciphertext);
        } catch (IllegalArgumentException e) {
            // The GCM tag failed to verify - should not happen given the SHA-256 check just passed, but is a
            // second, independent integrity signal (design section 7), so it is treated the same way: refuse.
            throw new ApiException(HttpStatus.CONFLICT, "INTEGRITY_CHECK_FAILED", "The stored metadata could not be decrypted");
        }
        try {
            return json.readValue(plaintext, EvidenceMetadata.class);
        } catch (JacksonException e) {
            throw new ApiException(HttpStatus.CONFLICT, "INTEGRITY_CHECK_FAILED", "The stored metadata is unreadable");
        }
    }

    // ------------------------------------------------------------------------------------------ B5

    public EvidenceResponse requestDisposal(String evidenceId, DisposalRequestBody body, AuthenticatedUser user) {
        access.requireReadable(user, evidenceId);
        ledger.requestDisposal(evidenceId, body.expectedVersion(), body.reason(), actor(user));
        wrapForJudges(evidenceId);
        return afterWrite(evidenceId, user);
    }

    /**
     * Live audit item 4b (DECISIONS D-108): a JUDGE decides a disposal (Permissions.DECIDE_DISPOSAL), so they must
     * be able to read what they are approving. Once the ledger has ACCEPTED the request (the call above returned),
     * every enabled JUDGE gets a wrapped copy of this item's content key. Uses the same F3 re-wrap as a new case member
     * ({@link ContentKeyService#reWrapForNewUser}: the key is recovered from any existing holder, owner decision
     * 2026-12-20). That is best-effort per judge and never throws, so a judge without a provisioned keypair cannot fail
     * the request, which is already on the ledger. A judge who gets no key still sees "not authorised to decrypt",
     * exactly as before: nothing here touches the unwrap check.
     *
     * <p>Not revoked when the disposal is decided: a judge who has read the content cannot "un-read" it, and C-02 keeps the
     * item on record either way. Judges enabled LATER get nothing for requests already pending (stated in KNOWN_GAPS).
     */
    private void wrapForJudges(String evidenceId) {
        for (User judge : users.findByRoleAndEnabledTrue(Role.JUDGE)) {
            contentKeys.reWrapForNewUser(evidenceId, judge.getId());
        }
    }

    public EvidenceResponse approveDisposal(String evidenceId, DisposalDecisionBody body, AuthenticatedUser user) {
        access.requireReadable(user, evidenceId);
        ledger.approveDisposal(evidenceId, body.expectedVersion(), body.note(), actor(user));
        return afterWrite(evidenceId, user);
    }

    public EvidenceResponse rejectDisposal(String evidenceId, DisposalDecisionBody body, AuthenticatedUser user) {
        access.requireReadable(user, evidenceId);
        ledger.rejectDisposal(evidenceId, body.expectedVersion(), body.note(), actor(user));
        return afterWrite(evidenceId, user);
    }

    // ----------------------------------------------------------------------------------------- shared

    /**
     * The response to a write the caller was already allowed to make (scope checked BEFORE the ledger call). Not
     * re-checked on purpose: some writes take the caller OUT of scope - a receiver who rejects a transfer is no longer
     * its pending receiver - and answering a successful write with a 404 would be wrong.
     */
    EvidenceResponse afterWrite(String evidenceId, AuthenticatedUser user) {
        return toResponse(load(evidenceId), VerificationResponse.notChecked(evidenceId), user);
    }

    /** A5 list filter (no audit row - leaving an item out of a list is not a refusal): the item if the caller may see it. */
    public java.util.Optional<EvidenceResponse> findReadable(String evidenceId, AuthenticatedUser user) {
        return ledger.getEvidence(evidenceId).filter(record -> access.canRead(user, record))
                .map(record -> toResponse(record, VerificationResponse.notChecked(evidenceId), user));
    }

    private LedgerEvidenceRecord load(String evidenceId) {
        return ledger.getEvidence(evidenceId).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND",
                "Evidence " + evidenceId + " does not exist"));
    }

    private static LedgerActor actor(AuthenticatedUser user) {
        return new LedgerActor(user.userId().toString(), user.role());
    }

    private void requireAllowedContentType(String contentType) {
        String base = contentType == null ? "" : contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
        if (!upload.allowedContentTypes().contains(base)) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FILE_TYPE",
                    "File type '" + (base.isEmpty() ? "unknown" : base) + "' is not allowed");
        }
    }

    /** Client filenames are untrusted: drop any directory part and control characters, cap the length. */
    static String safeFileName(String original) {
        if (original == null) {
            return "upload";
        }
        String name = original.substring(Math.max(original.lastIndexOf('/'), original.lastIndexOf('\\')) + 1)
                .replaceAll("\\p{Cntrl}", "").strip();
        if (name.isEmpty()) {
            return "upload";
        }
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    /**
     * F2 (design section 6): the metadata document is now ciphertext, so displaying it needs the CALLER's own
     * ECK. No wrapped key for this (evidenceId, userId) means "not available to you" - the same degrade-not-fail
     * outcome F1 already used for a storage problem (a missing/unreadable document). Since the live audit
     * (2026-12-20) the response also says WHICH of those it was ({@code metadataUnavailableReason}), so the frontend
     * no longer tells a user without a key that storage is down. The no-key check stays FIRST: a user without a key
     * never causes an IPFS read, so they cannot use this endpoint to probe storage either.
     */
    private MetadataResult readMetadata(String evidenceId, UUID userId, String cid) {
        Optional<byte[]> eck = contentKeys.unwrap(evidenceId, userId);
        if (eck.isEmpty()) {
            return MetadataResult.unavailable(EvidenceResponse.MetadataUnavailableReason.NO_KEY);
        }
        try {
            byte[] ciphertext = ipfs.read(cid, in -> in.readNBytes(MAX_METADATA_BYTES + AesGcmCodec.OVERHEAD_BYTES + 1));
            if (ciphertext.length > MAX_METADATA_BYTES + AesGcmCodec.OVERHEAD_BYTES) {
                return MetadataResult.unavailable(EvidenceResponse.MetadataUnavailableReason.UNREADABLE);
            }
            byte[] plaintext = AesGcmCodec.decrypt(eck.get(), ciphertext);
            return new MetadataResult(json.readValue(plaintext, EvidenceMetadata.class), null);
        } catch (StorageUnavailableException e) {
            // F1: a storage problem must not hide the ledger information, so degrade instead of failing.
            log.warn("Metadata {} unavailable: {}", cid, e.getClass().getSimpleName());
            return MetadataResult.unavailable(EvidenceResponse.MetadataUnavailableReason.STORAGE_UNAVAILABLE);
        } catch (ContentNotFoundException e) {
            log.warn("Metadata {} unavailable: {}", cid, e.getClass().getSimpleName());
            return MetadataResult.unavailable(EvidenceResponse.MetadataUnavailableReason.CONTENT_MISSING);
        } catch (JacksonException | IllegalArgumentException e) {
            log.warn("Metadata {} unavailable: {}", cid, e.getClass().getSimpleName());
            return MetadataResult.unavailable(EvidenceResponse.MetadataUnavailableReason.UNREADABLE);
        }
    }

    private EvidenceResponse toResponse(LedgerEvidenceRecord r, VerificationResponse verificationResult, AuthenticatedUser user) {
        MetadataResult meta = readMetadata(r.evidenceId(), user.userId(), r.metadataCid());
        var d = r.disposal();
        return new EvidenceResponse(r.evidenceId(), r.caseId(), r.evidenceType(), r.status(), r.version(),
                r.currentCustodian(), r.metadataCid(), r.metadataSha256(), r.fileCid(), r.fileSha256(), r.fileSize(),
                r.createdBy(), r.createdAt(), r.updatedBy(), r.updatedAt(), r.lastAction().name(), r.lastReason(),
                new EvidenceResponse.Disposal(d.state().name(), d.requestedBy(), d.requestedAt(), d.reason()),
                meta.available(), meta.reason(), meta.metadata(), verificationResult);
    }

    // -------------------------------------------------------------------------------------- F2 Q3, download

    /**
     * Streams the decrypted file to an authorised caller. {@code onDescriptor} is invoked once, with the
     * plaintext name/type/size decrypted from the metadata document, BEFORE any body bytes are written to
     * {@code out} - so the controller can set HTTP headers first. Reuses {@link #readVerifiedMetadata}, which
     * gives file download the same ledger-hash integrity check {@code update()} already relies on, for free.
     */
    public void streamFile(String evidenceId, AuthenticatedUser user, Consumer<FileDescriptor> onDescriptor, OutputStream out) {
        // A5 before F2: out of scope is 404 (existence hidden); in scope but no key stays 403 KEY_NOT_AUTHORISED.
        LedgerEvidenceRecord record = access.requireReadable(user, load(evidenceId));
        if (record.fileCid() == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NO_FILE",
                    "Evidence " + evidenceId + " has no file (PHYSICAL evidence)");
        }
        byte[] eck = contentKeys.unwrap(evidenceId, user.userId()).orElseThrow(() ->
                new ApiException(HttpStatus.FORBIDDEN, "KEY_NOT_AUTHORISED",
                        "You are not authorised to decrypt evidence " + evidenceId));
        EvidenceMetadata.FileInfo info = readVerifiedMetadata(record, eck).file();
        if (info == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NO_FILE",
                    "Evidence " + evidenceId + " has no file (PHYSICAL evidence)");
        }
        onDescriptor.accept(new FileDescriptor(info.originalName(), info.contentType(), info.size()));
        ipfs.<Void>read(record.fileCid(), in -> {
            try (InputStream decrypted = AesGcmCodec.decryptingStream(eck, in)) {
                decrypted.transferTo(out);
            }
            return null;
        });
    }
}
