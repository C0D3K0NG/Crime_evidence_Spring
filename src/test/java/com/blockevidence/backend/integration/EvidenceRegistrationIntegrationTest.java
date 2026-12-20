package com.blockevidence.backend.integration;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import com.blockevidence.backend.TestSecrets;
import com.blockevidence.backend.crypto.UserKeyService;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.storage.IpfsClient;
import com.blockevidence.backend.support.FakeIpfsClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * L2 (FEATURE_LIST: "Real Postgres and mocked IPFS/Fabric for the main flows"): a genuine end-to-end run of the
 * B1/B2/B3/C2/E1/E3 flow - login, create a case, register DIGITAL evidence, read it back, verify it - through
 * the REAL HTTP surface (real security filter chain, real Flyway migrations, real JPA/repositories) against a
 * REAL Postgres (Testcontainers), with Fabric mocked by the already-existing {@code memory-ledger} profile and
 * IPFS mocked by the already-existing {@link FakeIpfsClient} - exactly the two substitutions FEATURE_LIST names,
 * no new mocking mechanism. WireMock was considered and rejected: {@code HttpIpfsClientTest} already thoroughly
 * covers {@code HttpIpfsClient}'s own HTTP-level behaviour with a plain JDK {@code HttpServer}, so a second,
 * heavier HTTP-mocking dependency would duplicate that coverage rather than add any (DECISIONS).
 *
 * <p>This is genuinely new coverage no unit test offers: real Flyway migrations actually running against a real
 * database, real unique constraints/foreign keys actually enforced, and the real security filter chain actually
 * authenticating a real issued JWT - none of which a mocked-repository unit test exercises.
 */
// K4: every MockMvc request comes from 127.0.0.1, and these tests log in more than the 5/min login budget allows.
// The limiter itself is covered by RateLimitFilterTest and ForwardedClientIpIntegrationTest; here it is out of the way.
@SpringBootTest(properties = "blockevidence.rate-limit.auth-requests-per-window=1000")
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("memory-ledger")
@Transactional // rolls back everything each test writes, including through MockMvc requests, so the
                // static (class-shared) Testcontainers Postgres instance stays clean between test methods
class EvidenceRegistrationIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void requiredSecrets(DynamicPropertyRegistry registry) {
        // No default exists for either (C-07) - the app refuses to start without them, real or test.
        registry.add("blockevidence.jwt.secret", () -> TestSecrets.JWT_SECRET);
        registry.add("blockevidence.encryption.master-key", () -> TestSecrets.ENCRYPTION_MASTER_KEY);
    }

    /** Replaces the real {@code HttpIpfsClient} bean with the same in-memory double every other test in this
     *  suite already trusts - see the class javadoc for why this is preferred over a new HTTP-mocking library. */
    @TestConfiguration
    static class FakeIpfsConfiguration {
        @Bean
        @Primary
        IpfsClient ipfsClient() {
            return new FakeIpfsClient();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired UserKeyService userKeys;
    @Autowired JsonMapper json;
    @Autowired Clock clock;

    User collector;
    User admin;

    @BeforeEach
    void seedUsers() {
        String hash = passwordEncoder.encode("integration-test-password");
        collector = users.save(new User("l2-collector@example.org", hash, "L2 Collector", "QA", Role.COLLECTOR, clock.instant()));
        admin = users.save(new User("l2-admin@example.org", hash, "L2 Admin", "QA", Role.ADMIN, clock.instant()));
        // F2/F3: register() mandatorily wraps the content key for the registrant, which needs a provisioned
        // keypair - DevUserSeeder does this in production; a test that inserts users directly must do it too.
        userKeys.provision(collector.getId());
        userKeys.provision(admin.getId());
    }

    String login(String email) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "integration-test-password"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("accessToken").asString();
    }

    @Test
    void registerReadBackAndVerifyAgainstRealPostgresWithMockedIpfsAndFabric() throws Exception {
        String collectorToken = login(collector.getEmail());
        String adminToken = login(admin.getEmail());

        // E1: a case must exist first (E3 requires it for registration).
        String caseBody = mvc.perform(post("/api/cases").header("Authorization", "Bearer " + adminToken)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("caseNumber", "L2-CASE-1", "title", "L2 integration check",
                                "leadOfficerId", collector.getId().toString()))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String caseId = json.readTree(caseBody).path("id").asString();

        // B1/B2/C1: register DIGITAL evidence with a real multipart upload.
        byte[] content = "the seized phone image, byte for byte, L2 integration check".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile metadataPart = new MockMultipartFile("metadata", "", "application/json",
                "{\"caseId\":\"L2-CASE-1\",\"type\":\"DIGITAL\",\"description\":\"L2 phone\"}".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile filePart = new MockMultipartFile("file", "phone.txt", "text/plain", content);

        String registerBody = mvc.perform(multipart("/api/evidence").file(metadataPart).file(filePart)
                        .header("Authorization", "Bearer " + collectorToken))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        var registered = json.readTree(registerBody);
        String evidenceId = registered.path("evidenceId").asString();
        assertThat(evidenceId).matches("EV-[0-9a-f-]{36}");
        assertThat(registered.path("caseId").asString()).isEqualTo("L2-CASE-1");
        assertThat(registered.path("metadataAvailable").asBoolean()).isTrue();
        assertThat(registered.path("metadata").path("description").asString()).isEqualTo("L2 phone");

        // B3: read it back - a genuinely separate request, proving the write actually persisted.
        String fetchedBody = mvc.perform(get("/api/evidence/" + evidenceId).header("Authorization", "Bearer " + collectorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var fetched = json.readTree(fetchedBody);
        assertThat(fetched.path("evidenceId").asString()).isEqualTo(evidenceId);
        assertThat(fetched.path("status").asString()).isEqualTo("COLLECTED");

        // C2: verify() re-fetches and re-hashes for real, against the FakeIpfsClient's stored bytes.
        String verifyBody = mvc.perform(get("/api/evidence/" + evidenceId + "/verify").header("Authorization", "Bearer " + collectorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(verifyBody).path("status").asString()).isEqualTo("VERIFIED");

        // E3, real Postgres: the case now genuinely lists this evidence (a real foreign-keyed row, not a mock).
        String caseEvidenceBody = mvc.perform(get("/api/cases/" + caseId + "/evidence").header("Authorization", "Bearer " + collectorToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(caseEvidenceBody).contains(evidenceId);
    }

    /**
     * Live audit 2026-12-20, items 4a/4b/5a/5d, end to end on real Postgres: who can decrypt what, and when.
     * Each step is a real HTTP request through the real filter chain; the content-key rows are real
     * {@code evidence_content_keys} rows written by the real ContentKeyService.
     */
    @Test
    void contentKeyAccessFollowsCaseCreationTeamMembershipAndDisposalRequests() throws Exception {
        String hash = passwordEncoder.encode("integration-test-password");
        User prosecutor = users.save(new User("l2-prosecutor@example.org", hash, "L2 Prosecutor", "QA", Role.PROSECUTOR, clock.instant()));
        User analyst = users.save(new User("l2-analyst@example.org", hash, "L2 Analyst", "QA", Role.FORENSIC_ANALYST, clock.instant()));
        User judge = users.save(new User("l2-judge@example.org", hash, "L2 Judge", "QA", Role.JUDGE, clock.instant()));
        userKeys.provision(prosecutor.getId());
        userKeys.provision(analyst.getId());
        userKeys.provision(judge.getId());
        String prosecutorToken = login(prosecutor.getEmail());
        String collectorToken = login(collector.getEmail());
        String analystToken = login(analyst.getEmail());
        String judgeToken = login(judge.getEmail());

        // 4a: a PROSECUTOR creating the case joins its team.
        String caseBody = mvc.perform(post("/api/cases").header("Authorization", "Bearer " + prosecutorToken)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("caseNumber", "L2-CASE-KEYS", "title", "key access",
                                "leadOfficerId", collector.getId().toString()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var createdCase = json.readTree(caseBody);
        String caseId = createdCase.path("id").asString();
        assertThat(caseBody).contains(prosecutor.getId().toString());

        MockMultipartFile metadataPart = new MockMultipartFile("metadata", "", "application/json",
                "{\"caseId\":\"L2-CASE-KEYS\",\"type\":\"DIGITAL\",\"description\":\"L2 key test\"}".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile filePart = new MockMultipartFile("file", "f.txt", "text/plain", "bytes".getBytes(StandardCharsets.UTF_8));
        String evidenceId = json.readTree(mvc.perform(multipart("/api/evidence").file(metadataPart).file(filePart)
                        .header("Authorization", "Bearer " + collectorToken))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("evidenceId").asString();

        // ... so they can read evidence registered on it afterwards.
        assertThat(readAs(prosecutorToken, evidenceId).path("metadata").path("description").asString()).isEqualTo("L2 key test");

        // A5 (security review 2, D-111): an analyst off the team does not see the item at all - the same 404 as a
        // missing one, for the record and for the file. (Before A5 they saw the ledger fields with NO_KEY.)
        mvc.perform(get("/api/evidence/" + evidenceId).header("Authorization", "Bearer " + analystToken))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/evidence/" + evidenceId + "/file").header("Authorization", "Bearer " + analystToken))
                .andExpect(status().isNotFound());

        // 4b: adding them to the team re-wraps the key of the evidence already linked.
        mvc.perform(post("/api/cases/" + caseId + "/members").header("Authorization", "Bearer " + prosecutorToken)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", analyst.getId().toString(),
                                "caseRole", "FORENSIC_ANALYST"))))
                .andExpect(status().isOk());
        assertThat(readAs(analystToken, evidenceId).path("metadataAvailable").asBoolean()).isTrue();

        // 4b + 5a: a judge sees every item (A5 oversight role) but cannot read its content until a disposal is
        // requested - told NO_KEY (not "storage unreachable"), and the download is 403, not 404.
        var judgeView = readAs(judgeToken, evidenceId);
        assertThat(judgeView.path("metadataAvailable").asBoolean()).isFalse();
        assertThat(judgeView.path("metadataUnavailableReason").asString()).isEqualTo("NO_KEY");
        mvc.perform(get("/api/evidence/" + evidenceId + "/file").header("Authorization", "Bearer " + judgeToken))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/evidence/" + evidenceId + "/disposal").header("Authorization", "Bearer " + prosecutorToken)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("expectedVersion", 1, "reason", "case closed"))))
                .andExpect(status().isOk());
        assertThat(readAs(judgeToken, evidenceId).path("metadata").path("description").asString()).isEqualTo("L2 key test");
        mvc.perform(get("/api/evidence/" + evidenceId + "/file").header("Authorization", "Bearer " + judgeToken))
                .andExpect(status().isOk());

        // 5d: the user directory gives pickers id, name and role, and never an email.
        String directory = mvc.perform(get("/api/users").header("Authorization", "Bearer " + analystToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(directory).contains(judge.getId().toString(), "L2 Judge", "JUDGE").doesNotContain("@example.org");
        var first = json.readTree(directory).get(0);
        assertThat(first.propertyNames()).containsExactlyInAnyOrder("id", "name", "role");
        mvc.perform(get("/api/users")).andExpect(status().isUnauthorized());
    }

    tools.jackson.databind.JsonNode readAs(String token, String evidenceId) throws Exception {
        return json.readTree(mvc.perform(get("/api/evidence/" + evidenceId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void aRequestWithNoTokenIsRejectedByTheRealSecurityFilterChain() throws Exception {
        mvc.perform(get("/api/evidence/EV-" + UUID.randomUUID())).andExpect(status().isUnauthorized());
    }
}
