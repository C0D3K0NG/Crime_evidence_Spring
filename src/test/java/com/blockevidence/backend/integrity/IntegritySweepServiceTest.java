package com.blockevidence.backend.integrity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.domain.EvidenceStatus;
import com.blockevidence.backend.domain.EvidenceType;
import com.blockevidence.backend.ledger.InMemoryLedgerService;
import com.blockevidence.backend.ledger.LedgerActor;
import com.blockevidence.backend.ledger.LedgerAction;
import com.blockevidence.backend.ledger.LedgerNewEvidence;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.notification.NotificationService;
import com.blockevidence.backend.repository.CaseEvidenceLinkRepository;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.service.Sha256;
import com.blockevidence.backend.service.VerificationService;
import com.blockevidence.backend.support.FakeIpfsClient;
import com.blockevidence.backend.sync.EvidenceProjection;
import com.blockevidence.backend.sync.EvidenceProjectionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.boot.health.contributor.Status;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * C5 (D-112) with the suite's existing fakes: the in-memory ledger, the fake IPFS node and the REAL VerificationService
 * (the same check GET /verify runs). Repositories are mocks so each test states exactly what Postgres "contains".
 */
class IntegritySweepServiceTest {

    final Clock clock = Clock.fixed(Instant.parse("2026-12-20T06:00:00Z"), ZoneOffset.UTC);
    final InMemoryLedgerService ledger = new InMemoryLedgerService(clock);
    final FakeIpfsClient ipfs = new FakeIpfsClient();
    final EvidenceProjectionRepository projections = mock(EvidenceProjectionRepository.class);
    final CaseEvidenceLinkRepository links = mock(CaseEvidenceLinkRepository.class);
    final UserRepository users = mock(UserRepository.class);
    final NotificationService notifications = mock(NotificationService.class);
    final AuditService audit = mock(AuditService.class);
    final TransactionTemplate tx = mock(TransactionTemplate.class);
    final List<EvidenceProjection> projected = new ArrayList<>();
    boolean lockFree = true;
    final SweepLock lock = new SweepLock() {
        @Override
        public <T> T runExclusively(Supplier<T> work) {
            return lockFree ? work.get() : null;
        }
    };
    final IntegritySweepService sweep = new IntegritySweepService(ledger, ipfs, new VerificationService(ipfs, clock),
            projections, links, users, notifications, audit, lock, tx, clock);

    final String collector = UUID.randomUUID().toString();
    final UUID auditorId = UUID.randomUUID();
    final UUID adminId = UUID.randomUUID();

    IntegritySweepServiceTest() {
        when(projections.findAll()).thenReturn(projected);
        when(links.findAll()).thenReturn(List.of());
        when(users.findByRoleAndEnabledTrue(Role.AUDITOR)).thenReturn(List.of(user(auditorId, Role.AUDITOR)));
        when(users.findByRoleAndEnabledTrue(Role.ADMIN)).thenReturn(List.of(user(adminId, Role.ADMIN)));
        // Run the repair callback inline, as the real TransactionTemplate would (inside a transaction).
        org.mockito.Mockito.doAnswer(inv -> {
            inv.<java.util.function.Consumer<org.springframework.transaction.TransactionStatus>>getArgument(0).accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
    }

    User user(UUID id, Role role) {
        User u = new User(role.name().toLowerCase() + "@example.org", "h", "N", "D", role, clock.instant());
        ReflectionTestUtils.setField(u, "id", id);
        return u;
    }

    String pin(String text) {
        return ipfs.pin(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), "x");
    }

    /** A DIGITAL item on the ledger with real pinned content, and (optionally) its matching projection row. */
    record Item(String id, String metadataCid, String fileCid) {
    }

    Item item(boolean withProjection) {
        String id = "EV-" + UUID.randomUUID();
        byte[] meta = ("{\"m\":\"" + id + "\"}").getBytes(StandardCharsets.UTF_8);
        byte[] file = ("file of " + id).getBytes(StandardCharsets.UTF_8);
        String metaCid = ipfs.pin(new ByteArrayInputStream(meta), "m");
        String fileCid = ipfs.pin(new ByteArrayInputStream(file), "f");
        ledger.createEvidence(new LedgerNewEvidence(id, "CASE-1", EvidenceType.DIGITAL, metaCid, Sha256.hex(meta), fileCid,
                Sha256.hex(file), (long) file.length), new LedgerActor(collector, Role.COLLECTOR));
        if (withProjection) {
            projected.add(projection(id, 1, EvidenceStatus.COLLECTED, collector));
        }
        return new Item(id, metaCid, fileCid);
    }

    EvidenceProjection projection(String id, int version, EvidenceStatus status, String custodian) {
        EvidenceProjection p = BeanUtils.instantiateClass(EvidenceProjection.class);
        ReflectionTestUtils.setField(p, "evidenceId", id);
        ReflectionTestUtils.setField(p, "caseId", "CASE-1");
        ReflectionTestUtils.setField(p, "evidenceType", EvidenceType.DIGITAL);
        ReflectionTestUtils.setField(p, "status", status);
        ReflectionTestUtils.setField(p, "version", version);
        ReflectionTestUtils.setField(p, "currentCustodian", custodian);
        ReflectionTestUtils.setField(p, "createdBy", collector);
        ReflectionTestUtils.setField(p, "lastAction", LedgerAction.CREATED);
        return p;
    }

    @Test
    void aCleanSystemReportsCleanAndAlertsNobody() {
        item(true);
        item(true);

        IntegritySweepReport r = sweep.runGuarded().orElseThrow();

        assertThat(r.result()).isEqualTo("CLEAN");
        assertThat(r.itemsChecked()).isEqualTo(2);
        assertThat(r.verified()).isEqualTo(2);
        assertThat(r.orphanPins()).isEmpty();
        verify(notifications, never()).notifyIntegrityAlert(any(), any(), any(), anyCollection());
        verify(projections, never()).forceResync(any(), any(), any(), any(), anyInt(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aTamperedFileAlertsEveryAuditorAndAdminOnceAndStaysInEveryReport() {
        Item good = item(true);
        Item bad = item(true);
        ipfs.corrupt(bad.fileCid(), "swapped by an attacker".getBytes(StandardCharsets.UTF_8));

        IntegritySweepReport first = sweep.runGuarded().orElseThrow();

        assertThat(first.result()).isEqualTo("ALERTS");
        assertThat(first.tampered()).containsExactly(bad.id());
        assertThat(first.verified()).isEqualTo(1);
        verify(notifications).notifyIntegrityAlert(eq(bad.id()), eq("CASE-1"), contains("TAMPERED"),
                eq(List.of(auditorId, adminId)));
        verify(audit).recordSystem(eq(AuditAction.INTEGRITY_ALERT), eq(bad.id()), contains("TAMPERED"));
        verify(notifications, never()).notifyIntegrityAlert(eq(good.id()), any(), any(), anyCollection());

        IntegritySweepReport second = sweep.runGuarded().orElseThrow();
        assertThat(second.tampered()).containsExactly(bad.id());
        verify(notifications, times(1)).notifyIntegrityAlert(eq(bad.id()), any(), any(), anyCollection());
        assertThat(sweep.lastReport()).contains(second);
    }

    @Test
    void lostContentIsNotFoundAndAlerted() {
        Item lost = item(true);
        ipfs.lose(lost.metadataCid());

        IntegritySweepReport r = sweep.runGuarded().orElseThrow();

        assertThat(r.contentNotFound()).containsExactly(lost.id());
        verify(notifications).notifyIntegrityAlert(eq(lost.id()), any(), contains("NOT_FOUND"), anyCollection());
    }

    @Test
    void aProjectionOutOfStepWithTheLedgerIsRewrittenFromTheLedgerAndAudited() {
        Item drifted = item(false);
        projected.add(projection(drifted.id(), 7, EvidenceStatus.RELEASED, UUID.randomUUID().toString())); // edited row
        Item unsynced = item(false); // no projection row yet: known to the sweep through its E3 case link
        when(links.findAll()).thenReturn(List.of(new com.blockevidence.backend.model.CaseEvidenceLink(UUID.randomUUID(),
                unsynced.id(), UUID.randomUUID(), clock.instant())));

        IntegritySweepReport r = sweep.runGuarded().orElseThrow();

        assertThat(r.resynced()).containsExactlyInAnyOrder(drifted.id(), unsynced.id());
        verify(projections).forceResync(eq(drifted.id()), eq("CASE-1"), eq("DIGITAL"), eq("COLLECTED"), eq(1),
                eq(collector), eq(collector), any(), any(), eq("CREATED"), any());
        verify(audit).recordSystem(eq(AuditAction.PROJECTION_RESYNCED), eq(drifted.id()),
                contains("version 7 -> 1"));
        verify(audit).recordSystem(eq(AuditAction.PROJECTION_RESYNCED), eq(unsynced.id()), contains("no projection row"));
        assertThat(r.result()).as("a repaired read model is not an alert").isEqualTo("CLEAN");
    }

    @Test
    void orphanPinsAreReportedAndNeverUnpinned() {
        item(true);
        String orphan = pin("left behind by a rolled-back registration");

        IntegritySweepReport r = sweep.runGuarded().orElseThrow();

        assertThat(r.orphanPins()).containsExactly(orphan);
        assertThat(ipfs.unpinned).isEmpty();
        assertThat(ipfs.pins).contains(orphan);
    }

    @Test
    void anEarlierVersionsMetadataIsNotAnOrphan() {
        Item i = item(true);
        byte[] v2 = "{\"m\":\"v2\"}".getBytes(StandardCharsets.UTF_8);
        String v2Cid = ipfs.pin(new ByteArrayInputStream(v2), "m");
        ledger.updateEvidence(i.id(), 1, v2Cid, Sha256.hex(v2), "corrected", new LedgerActor(collector, Role.COLLECTOR));
        projected.set(0, projection(i.id(), 2, EvidenceStatus.COLLECTED, collector));

        IntegritySweepReport r = sweep.runGuarded().orElseThrow();

        assertThat(r.orphanPins()).as("v1's metadata CID is still referenced by the ledger history").isEmpty();
    }

    @Test
    void aDatabaseRowWithNoLedgerRecordIsAlerted() {
        String ghost = "EV-" + UUID.randomUUID();
        projected.add(projection(ghost, 1, EvidenceStatus.COLLECTED, collector));

        IntegritySweepReport r = sweep.runGuarded().orElseThrow();

        assertThat(r.missingOnLedger()).containsExactly(ghost);
        verify(notifications).notifyIntegrityAlert(eq(ghost), any(), contains("no ledger record"), anyCollection());
    }

    @Test
    void anUnreachableNodeMakesThePartialSweepVisibleAndSkipsTheOrphanCheck() {
        item(true);
        ipfs.down = true;

        IntegritySweepReport r = sweep.runGuarded().orElseThrow();

        assertThat(r.result()).isEqualTo("INCOMPLETE");
        assertThat(r.errors()).hasSize(2).last().asString().startsWith("orphan check skipped");
        verify(notifications, never()).notifyIntegrityAlert(any(), any(), any(), anyCollection());
    }

    @Test
    void anotherInstanceHoldingTheLockMeansThisOneSkips() {
        item(true);
        lockFree = false;

        assertThat(sweep.runGuarded()).isEmpty();
        assertThat(sweep.lastReport()).isEmpty();
        verify(projections, never()).findAll();
    }

    // ------------------------------------------------- retest follow-up 3 (D-117): on-demand runs

    /** A background "thread" the test releases by hand, so "a sweep is running" is a fact, not a race. */
    final List<Runnable> queued = new ArrayList<>();
    final IntegritySweepService onDemand = new IntegritySweepService(ledger, ipfs, new VerificationService(ipfs, clock),
            projections, links, users, notifications, audit, lock, tx, clock, queued::add);

    @Test
    void anOnDemandRunReturnsAtOnceRefusesASecondUntilItFinishesAndThenReports() {
        item(true);

        assertThat(onDemand.startInBackground()).isTrue();
        assertThat(queued).hasSize(1);
        assertThat(onDemand.lastReport()).as("nothing has run yet: the request returned before the sweep").isEmpty();
        assertThat(onDemand.isRunning()).isTrue();
        assertThat(onDemand.startInBackground()).as("second click while running").isFalse();
        assertThat(onDemand.runGuarded()).as("the timer firing meanwhile skips too").isEmpty();
        assertThat(queued).hasSize(1);

        queued.remove(0).run();

        assertThat(onDemand.isRunning()).isFalse();
        assertThat(onDemand.lastReport()).hasValueSatisfying(r -> assertThat(r.result()).isEqualTo("CLEAN"));
        assertThat(onDemand.startInBackground()).as("free again").isTrue();
    }

    @Test
    void aFailingOnDemandRunStillReleasesTheFlag() {
        when(projections.findAll()).thenThrow(new IllegalStateException("database gone"));

        assertThat(onDemand.startInBackground()).isTrue();
        queued.remove(0).run();

        assertThat(onDemand.isRunning()).isFalse();
        assertThat(onDemand.startInBackground()).isTrue();
    }

    @Test
    void anotherInstanceHoldingTheLockMakesTheOnDemandRunAQuietSkip() {
        lockFree = false;

        assertThat(onDemand.startInBackground()).isTrue();
        queued.remove(0).run();

        assertThat(onDemand.lastReport()).isEmpty();
        assertThat(onDemand.isRunning()).isFalse();
    }

    @Test
    void theHealthComponentIsUnknownUntilTheFirstSweepThenUpWithTheResult() {
        IntegritySweepHealthIndicator health = new IntegritySweepHealthIndicator(sweep);
        assertThat(health.health().getStatus()).isEqualTo(Status.UNKNOWN);

        Item bad = item(true);
        ipfs.corrupt(bad.fileCid(), "x".getBytes(StandardCharsets.UTF_8));
        sweep.runGuarded();

        var h = health.health();
        assertThat(h.getStatus()).as("a data finding is not an outage").isEqualTo(Status.UP);
        assertThat(h.getDetails()).containsEntry("result", "ALERTS").containsEntry("tampered", 1)
                .containsEntry("lastRunAt", "2026-12-20T06:00:00Z");
    }
}
