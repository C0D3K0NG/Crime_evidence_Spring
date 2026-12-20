package com.blockevidence.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.blockevidence.backend.TestSecrets;
import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditLogRepository;
import com.blockevidence.backend.domain.EvidenceType;
import com.blockevidence.backend.integrity.IntegritySweepReport;
import com.blockevidence.backend.integrity.IntegritySweepService;
import com.blockevidence.backend.integrity.SweepLock;
import com.blockevidence.backend.ledger.LedgerActor;
import com.blockevidence.backend.ledger.LedgerNewEvidence;
import com.blockevidence.backend.ledger.LedgerService;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.notification.NotificationRepository;
import com.blockevidence.backend.notification.NotificationType;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.service.Sha256;
import com.blockevidence.backend.storage.IpfsClient;
import com.blockevidence.backend.support.FakeIpfsClient;
import com.blockevidence.backend.sync.EvidenceProjectionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

/**
 * C5 (D-112) against a REAL Postgres: the advisory lock really excludes a second runner (two sessions), the forced
 * re-sync SQL really rewrites a row the version-guarded upsert would refuse to, the alert really lands as
 * notification + audit rows, and the result really shows in /actuator/health and GET /api/admin/integrity. Not
 * {@code @Transactional}: the lock and the repair commit on their own connections, which a rolled-back test
 * transaction could not see. The scheduler itself is off (src/test/resources/config/application.properties).
 */
@SpringBootTest(properties = "blockevidence.rate-limit.auth-requests-per-window=1000")
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("memory-ledger")
class IntegritySweepIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void requiredSecrets(DynamicPropertyRegistry registry) {
        registry.add("blockevidence.jwt.secret", () -> TestSecrets.JWT_SECRET);
        registry.add("blockevidence.encryption.master-key", () -> TestSecrets.ENCRYPTION_MASTER_KEY);
    }

    @TestConfiguration
    static class FakeIpfsConfiguration {
        @Bean
        @Primary
        IpfsClient ipfsClient() {
            return new FakeIpfsClient();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired IntegritySweepService sweep;
    @Autowired SweepLock lock;
    @Autowired LedgerService ledger;
    @Autowired IpfsClient ipfs;
    @Autowired EvidenceProjectionRepository projections;
    @Autowired NotificationRepository notifications;
    @Autowired AuditLogRepository auditLog;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired TransactionTemplate tx;
    @Autowired JsonMapper json;
    @Autowired Clock clock;
    @Autowired(required = false) com.blockevidence.backend.integrity.IntegritySweepScheduling scheduling;

    String login(User u) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", u.getEmail(), "password", "integration-test-password"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("accessToken").asString();
    }

    @Test
    void theSweepFindsTamperingRepairsTheReadModelAlertsAndReportsUnderAnExclusiveLock() throws Exception {
        assertThat(scheduling).as("the timer is off in tests; this test drives the sweep itself").isNull();
        String hash = passwordEncoder.encode("integration-test-password");
        User admin = users.save(new User("c5-admin@example.org", hash, "C5 Admin", "QA", Role.ADMIN, clock.instant()));
        User auditor = users.save(new User("c5-auditor@example.org", hash, "C5 Auditor", "QA", Role.AUDITOR, clock.instant()));

        // One DIGITAL item on the ledger, with real content in the (fake) node.
        FakeIpfsClient node = (FakeIpfsClient) ipfs;
        String id = "EV-" + UUID.randomUUID();
        byte[] meta = "{\"c5\":true}".getBytes(StandardCharsets.UTF_8);
        byte[] file = "c5 file bytes".getBytes(StandardCharsets.UTF_8);
        String metaCid = node.pin(new ByteArrayInputStream(meta), "m");
        String fileCid = node.pin(new ByteArrayInputStream(file), "f");
        String collector = UUID.randomUUID().toString();
        ledger.createEvidence(new LedgerNewEvidence(id, "C5-CASE", EvidenceType.DIGITAL, metaCid, Sha256.hex(meta), fileCid,
                Sha256.hex(file), (long) file.length), new LedgerActor(collector, Role.COLLECTOR));
        // A read-model row that was edited behind the ledger's back: version AHEAD of the ledger, wrong status.
        var r = ledger.getEvidence(id).orElseThrow();
        tx.executeWithoutResult(s -> projections.upsert(id, "C5-CASE", "DIGITAL", "RELEASED", 9, collector, collector,
                r.createdAt(), r.updatedAt(), "CREATED", null));
        node.corrupt(fileCid, "replaced on disk".getBytes(StandardCharsets.UTF_8));
        String orphan = node.pin(new ByteArrayInputStream("orphan".getBytes(StandardCharsets.UTF_8)), "o");

        // The lock excludes a second runner: while one holds it (its own Postgres session), another gets nothing.
        Optional<Optional<IntegritySweepReport>> whileHeld = Optional.ofNullable(
                lock.<Optional<IntegritySweepReport>>runExclusively(() -> sweep.runGuarded()));
        assertThat(whileHeld).as("the outer holder ran").isPresent();
        assertThat(whileHeld.get()).as("the nested run, on a different session, must be refused").isEmpty();

        IntegritySweepReport report = sweep.runGuarded().orElseThrow();

        assertThat(report.tampered()).containsExactly(id);
        assertThat(report.resynced()).containsExactly(id);
        assertThat(report.orphanPins()).containsExactly(orphan);
        assertThat(node.unpinned).as("D-024: orphans are reported, never unpinned").isEmpty();
        var repaired = projections.findById(id).orElseThrow();
        assertThat(repaired.getVersion()).as("forced back to the ledger's version").isEqualTo(1);
        assertThat(repaired.getStatus().name()).isEqualTo("COLLECTED");
        assertThat(notifications.findAll()).filteredOn(n -> id.equals(n.getEvidenceId())
                        && n.getType() == NotificationType.TAMPER_ALERT)
                .extracting(n -> n.getUserId()).contains(admin.getId(), auditor.getId());
        assertThat(auditLog.findAll()).filteredOn(a -> id.equals(a.getResource()))
                .extracting(a -> a.getAction()).contains(AuditAction.INTEGRITY_ALERT, AuditAction.PROJECTION_RESYNCED);

        String adminToken = login(admin);
        String health = mvc.perform(get("/actuator/health").header("Authorization", "Bearer " + adminToken))
                .andReturn().getResponse().getContentAsString();
        var component = json.readTree(health).path("components").path("integritySweep");
        assertThat(component.path("status").asString()).isEqualTo("UP");
        assertThat(component.path("details").path("result").asString()).isEqualTo("ALERTS");
        assertThat(component.path("details").path("tampered").asInt()).isEqualTo(1);
        String anonymous = mvc.perform(get("/actuator/health")).andReturn().getResponse().getContentAsString();
        assertThat(anonymous).doesNotContain("integritySweep");

        String body = mvc.perform(get("/api/admin/integrity").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(body).path("tampered").get(0).asString()).isEqualTo(id);
        assertThat(json.readTree(body).path("orphanPins").get(0).asString()).isEqualTo(orphan);
        mvc.perform(get("/api/admin/integrity").header("Authorization", "Bearer " + login(auditor)))
                .andExpect(status().isForbidden());

        // D-117: an on-demand run on the real background thread and the real advisory lock. 202 at once, then a newer
        // report appears in GET /api/admin/integrity within a few seconds.
        java.time.Instant before = sweep.lastReport().orElseThrow().finishedAt();
        mvc.perform(post("/api/admin/integrity/run").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isAccepted());
        long deadline = System.currentTimeMillis() + 30_000;
        while (sweep.isRunning() || !sweep.lastReport().orElseThrow().finishedAt().isAfter(before)) {
            assertThat(System.currentTimeMillis()).as("on-demand sweep finished within 30s").isLessThan(deadline);
            Thread.sleep(100);
        }
        assertThat(auditLog.findAll()).extracting(a -> a.getAction()).contains(AuditAction.INTEGRITY_SWEEP_REQUESTED);
    }
}
