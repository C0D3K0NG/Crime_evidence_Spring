package com.blockevidence.backend.integrity;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.domain.VerificationStatus;
import com.blockevidence.backend.dto.VerificationResponse;
import com.blockevidence.backend.ledger.LedgerEvidenceRecord;
import com.blockevidence.backend.ledger.LedgerHistoryEntry;
import com.blockevidence.backend.ledger.LedgerService;
import com.blockevidence.backend.model.CaseEvidenceLink;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.notification.NotificationService;
import com.blockevidence.backend.repository.CaseEvidenceLinkRepository;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.service.VerificationService;
import com.blockevidence.backend.storage.IpfsClient;
import com.blockevidence.backend.sync.EvidenceProjection;
import com.blockevidence.backend.sync.EvidenceProjectionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * C5 (security review 2, D-112): the periodic integrity and read-model check. For every evidence item it
 * <ol>
 *   <li>re-runs exactly the check GET /verify runs ({@link VerificationService#verify}, hashes the stored ciphertext
 *       against the ledger) - TAMPERED or NOT_FOUND raises an alert;</li>
 *   <li>compares the Postgres projection (status, custodian, version, case, type, registrant) with the ledger record
 *       and, if they differ, rewrites the projection from the ledger (the ledger is the source of truth) and logs it.
 *       The projection holds no CIDs, so there are none to compare - the CIDs are covered by step 1;</li>
 * </ol>
 * and then lists recursive IPFS pins that no version of any ledger record references (orphans, e.g. left by a failed
 * registration's rollback). Orphans are REPORTED only, never unpinned (D-024: an unpin is irreversible and the
 * reference set could be incomplete).
 *
 * <p>Which items: the ledger has no "list all" query (adding one is a chaincode change, out of scope), so the set is
 * every id the backend knows - the projection plus the case links. An item known to neither would be missed; that
 * needs both the G3 sync and the E3 link write to have failed for it (KNOWN_GAPS).
 *
 * <p>Alerts (a TAMPER_ALERT notification to every enabled AUDITOR and ADMIN, plus an INTEGRITY_ALERT audit row) are
 * raised when an item's problem is NEW: a still-tampered item is reported in every sweep's report but alerted once
 * per process lifetime, so a 6-hourly sweep does not send four identical alerts a day (D-112). Read-only towards the
 * ledger and IPFS; its only writes are the projection repair, notifications and audit rows.
 */
@Service
public class IntegritySweepService {

    private static final Logger log = LoggerFactory.getLogger(IntegritySweepService.class);

    private final LedgerService ledger;
    private final IpfsClient ipfs;
    private final VerificationService verification;
    private final EvidenceProjectionRepository projections;
    private final CaseEvidenceLinkRepository links;
    private final UserRepository users;
    private final NotificationService notifications;
    private final AuditService audit;
    private final SweepLock lock;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** Last problem alerted per item ("TAMPERED", "NOT_FOUND", "MISSING_ON_LEDGER"); cleared when it verifies again. */
    private final Map<String, String> alerted = new ConcurrentHashMap<>();
    private final AtomicReference<IntegritySweepReport> last = new AtomicReference<>();

    /**
     * Retest follow-up 3 (D-117): true while a sweep runs on THIS instance, scheduled or on demand. It is what lets POST
     * /api/admin/integrity/run answer 409 without waiting, and it stops a manual run and the timer overlapping inside
     * one JVM before either reaches the advisory lock. The lock still guards against a second instance.
     */
    private final AtomicBoolean running = new AtomicBoolean();

    /** Runs on-demand sweeps off the request thread. One daemon thread: at most one sweep runs anyway (the flag above),
     *  and a daemon never blocks JVM shutdown. Owned here rather than borrowed from Spring's shared task executor, so a
     *  long sweep cannot occupy a thread another feature expects to have. */
    private final Executor background;
    private final ExecutorService ownedExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public IntegritySweepService(LedgerService ledger, IpfsClient ipfs, VerificationService verification,
            EvidenceProjectionRepository projections, CaseEvidenceLinkRepository links, UserRepository users,
            NotificationService notifications, AuditService audit, SweepLock lock, TransactionTemplate tx, Clock clock) {
        this(ledger, ipfs, verification, projections, links, users, notifications, audit, lock, tx, clock, null);
    }

    /** Tests pass their own executor (e.g. Runnable::run, or one they can hold) to control when a background run happens. */
    IntegritySweepService(LedgerService ledger, IpfsClient ipfs, VerificationService verification,
            EvidenceProjectionRepository projections, CaseEvidenceLinkRepository links, UserRepository users,
            NotificationService notifications, AuditService audit, SweepLock lock, TransactionTemplate tx, Clock clock,
            Executor background) {
        if (background == null) {
            this.ownedExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "integrity-sweep-on-demand");
                t.setDaemon(true);
                return t;
            });
            this.background = this.ownedExecutor;
        } else {
            this.ownedExecutor = null;
            this.background = background;
        }
        this.ledger = ledger;
        this.ipfs = ipfs;
        this.verification = verification;
        this.projections = projections;
        this.links = links;
        this.users = users;
        this.notifications = notifications;
        this.audit = audit;
        this.lock = lock;
        this.tx = tx;
        this.clock = clock;
    }

    /** The latest COMPLETED sweep on this instance, for the health component and GET /api/admin/integrity. */
    public Optional<IntegritySweepReport> lastReport() {
        return Optional.ofNullable(last.get());
    }

    /** Runs a sweep under the cross-instance lock, on the caller's thread (the timer's). Empty if a sweep is already
     *  running on this instance (D-117) or another instance holds the lock. */
    public Optional<IntegritySweepReport> runGuarded() {
        if (!running.compareAndSet(false, true)) {
            log.info("Integrity sweep skipped: one is already running on this instance");
            return Optional.empty();
        }
        try {
            return lockedSweep();
        } finally {
            running.set(false);
        }
    }

    /** True while a sweep runs on this instance (timer or on demand). */
    public boolean isRunning() {
        return running.get();
    }

    /**
     * D-117: POST /api/admin/integrity/run. Claims the running flag and hands the sweep to the background thread, so the
     * request returns at once. False - nothing started - when a sweep is already running here; the controller turns
     * that into 409. If another INSTANCE holds the advisory lock, the background run finds it held and skips (logged):
     * the request cannot know that without waiting, and with one backend container it does not happen.
     */
    public boolean startInBackground() {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        try {
            background.execute(() -> {
                try {
                    lockedSweep();
                } catch (RuntimeException e) {
                    log.error("On-demand integrity sweep failed: {}", e.toString(), e);
                } finally {
                    running.set(false);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            running.set(false);
            throw e;
        }
    }

    private Optional<IntegritySweepReport> lockedSweep() {
        Optional<IntegritySweepReport> report = Optional.ofNullable(lock.runExclusively(this::sweep));
        if (report.isEmpty()) {
            log.info("Integrity sweep skipped: another instance holds the sweep lock");
        }
        return report;
    }

    @jakarta.annotation.PreDestroy
    void shutdown() {
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    /** The sweep itself, without the lock. Package-private: callers go through {@link #runGuarded}. */
    IntegritySweepReport sweep() {
        Instant started = clock.instant();
        Map<String, EvidenceProjection> projected = projections.findAll().stream()
                .collect(Collectors.toMap(EvidenceProjection::getEvidenceId, Function.identity(), (a, b) -> a));
        Set<String> ids = new TreeSet<>(projected.keySet());
        links.findAll().stream().map(CaseEvidenceLink::getEvidenceId).forEach(ids::add);

        int verified = 0;
        List<String> tampered = new ArrayList<>();
        List<String> notFound = new ArrayList<>();
        List<String> missingOnLedger = new ArrayList<>();
        List<String> resynced = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        Set<String> referenced = new HashSet<>();
        boolean referencesComplete = true;

        for (String id : ids) {
            try {
                Optional<LedgerEvidenceRecord> current = ledger.getEvidence(id);
                if (current.isEmpty()) {
                    missingOnLedger.add(id);
                    EvidenceProjection p = projected.get(id);
                    alertOnce(id, p == null ? null : p.getCaseId(), "MISSING_ON_LEDGER",
                            "Integrity sweep: evidence " + id + " is in the database but has no ledger record");
                    continue;
                }
                LedgerEvidenceRecord record = current.get();
                for (LedgerHistoryEntry entry : ledger.getHistory(id)) {
                    addCids(referenced, entry.record());
                }
                addCids(referenced, record);

                VerificationResponse result = verification.verify(record);
                if (result.status() == VerificationStatus.TAMPERED) {
                    tampered.add(id);
                    alertOnce(id, record.caseId(), "TAMPERED", "Integrity sweep: evidence " + id
                            + " is TAMPERED - its stored content does not match the hash recorded on the ledger");
                } else if (result.status() == VerificationStatus.NOT_FOUND) {
                    notFound.add(id);
                    alertOnce(id, record.caseId(), "NOT_FOUND", "Integrity sweep: the stored content of evidence " + id
                            + " could not be found (NOT_FOUND)");
                } else {
                    verified++;
                    alerted.remove(id);
                }

                String drift = drift(projected.get(id), record);
                if (drift != null) {
                    resync(record);
                    resynced.add(id);
                    log.warn("Integrity sweep: projection of {} was out of step with the ledger ({}); re-synced", id, drift);
                    audit.recordSystem(AuditAction.PROJECTION_RESYNCED, id, clip("re-synced from the ledger: " + drift));
                }
            } catch (RuntimeException e) {
                // One unreadable item (IPFS or a peer briefly down) must not abort the whole sweep; it is listed as an
                // error so the report shows the sweep was partial, and its CIDs may be missing from the reference set.
                referencesComplete = false;
                errors.add(id + ": " + e.getClass().getSimpleName());
                log.warn("Integrity sweep could not check {}: {}", id, e.toString());
            }
        }

        List<String> orphans = List.of();
        if (!referencesComplete) {
            errors.add("orphan check skipped: some items could not be read, so the reference set is incomplete");
        } else {
            try {
                orphans = ipfs.listPins().stream().filter(cid -> !referenced.contains(cid)).sorted().toList();
                if (!orphans.isEmpty()) {
                    log.warn("Integrity sweep: {} IPFS pin(s) referenced by no ledger record (reported only, not unpinned): {}",
                            orphans.size(), orphans);
                }
            } catch (RuntimeException e) {
                errors.add("orphan check skipped: IPFS pins could not be listed (" + e.getClass().getSimpleName() + ")");
            }
        }

        IntegritySweepReport report = new IntegritySweepReport(started, clock.instant(), ids.size(), verified,
                List.copyOf(tampered), List.copyOf(notFound), List.copyOf(missingOnLedger), List.copyOf(resynced),
                orphans, List.copyOf(errors));
        last.set(report);
        log.info("Integrity sweep {}: {} item(s), {} verified, {} tampered, {} content not found, {} missing on ledger, "
                + "{} re-synced, {} orphan pin(s), {} error(s)", report.result(), report.itemsChecked(), verified,
                tampered.size(), notFound.size(), missingOnLedger.size(), resynced.size(), orphans.size(), errors.size());
        return report;
    }

    private static void addCids(Set<String> referenced, LedgerEvidenceRecord r) {
        Stream.of(r.metadataCid(), r.fileCid()).filter(Objects::nonNull).forEach(referenced::add);
    }

    /** Null when the projection matches the ledger; otherwise a short description of the difference (ids only). */
    static String drift(EvidenceProjection p, LedgerEvidenceRecord r) {
        if (p == null) {
            return "no projection row";
        }
        List<String> diffs = new ArrayList<>();
        if (p.getVersion() != r.version()) {
            diffs.add("version " + p.getVersion() + " -> " + r.version());
        }
        if (p.getStatus() != r.status()) {
            diffs.add("status " + p.getStatus() + " -> " + r.status());
        }
        if (!Objects.equals(p.getCurrentCustodian(), r.currentCustodian())) {
            diffs.add("custodian " + p.getCurrentCustodian() + " -> " + r.currentCustodian());
        }
        if (!Objects.equals(p.getCaseId(), r.caseId())) {
            diffs.add("case " + p.getCaseId() + " -> " + r.caseId());
        }
        if (p.getEvidenceType() != r.evidenceType()) {
            diffs.add("type " + p.getEvidenceType() + " -> " + r.evidenceType());
        }
        if (!Objects.equals(p.getCreatedBy(), r.createdBy())) {
            diffs.add("registrant " + p.getCreatedBy() + " -> " + r.createdBy());
        }
        return diffs.isEmpty() ? null : String.join(", ", diffs);
    }

    private void resync(LedgerEvidenceRecord r) {
        tx.executeWithoutResult(status -> projections.forceResync(r.evidenceId(), r.caseId(), r.evidenceType().name(),
                r.status().name(), r.version(), r.currentCustodian(), r.createdBy(), r.createdAt(), r.updatedAt(),
                r.lastAction().name(), r.lastReason()));
    }

    private void alertOnce(String evidenceId, String caseId, String problem, String message) {
        if (problem.equals(alerted.put(evidenceId, problem))) {
            return; // already alerted for this exact problem; it stays in every report
        }
        List<UUID> recipients = Stream.of(Role.AUDITOR, Role.ADMIN)
                .flatMap(role -> users.findByRoleAndEnabledTrue(role).stream()).map(User::getId).distinct().toList();
        notifications.notifyIntegrityAlert(evidenceId, caseId, message, recipients);
        audit.recordSystem(AuditAction.INTEGRITY_ALERT, evidenceId, clip(problem + ": " + message));
    }

    /** audit_log.detail is bounded; drift lists on a heavily edited row could be long. */
    private static String clip(String s) {
        return s.length() <= 480 ? s : s.substring(0, 477) + "...";
    }
}
