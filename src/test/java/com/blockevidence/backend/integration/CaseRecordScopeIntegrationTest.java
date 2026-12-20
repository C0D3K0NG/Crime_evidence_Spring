package com.blockevidence.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.blockevidence.backend.TestSecrets;
import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditLogRepository;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Retest follow-up 2 (A5 for case records, D-116) on a real Postgres, so the JPQL scope query itself is exercised. For
 * every system role there is one user ON the case team and one OFF it; each is checked on GET /api/cases (list), GET
 * /api/cases/{id} and GET /api/cases/{id}/evidence. Scoped roles (COLLECTOR, FORENSIC_ANALYST, PROSECUTOR) see the case
 * only as lead, creator or member; AUDITOR, JUDGE and ADMIN see it either way. A PROSECUTOR off the team also cannot
 * use the MANAGE_CASES writes on it. Not {@code @Transactional}: the
 * ACCESS_DENIED audit row is written in its own transaction and must be visible afterwards.
 */
@SpringBootTest(properties = "blockevidence.rate-limit.auth-requests-per-window=1000")
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("memory-ledger")
class CaseRecordScopeIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void requiredSecrets(DynamicPropertyRegistry registry) {
        registry.add("blockevidence.jwt.secret", () -> TestSecrets.JWT_SECRET);
        registry.add("blockevidence.encryption.master-key", () -> TestSecrets.ENCRYPTION_MASTER_KEY);
    }

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JsonMapper json;
    @Autowired Clock clock;
    @Autowired AuditLogRepository auditLog;

    final Map<String, User> people = new LinkedHashMap<>();
    final Map<String, String> tokens = new LinkedHashMap<>();

    void person(String name, Role role) throws Exception {
        User u = users.save(new User("cs-" + name + "@example.org", passwordEncoder.encode("integration-test-password"),
                "CS " + name, "QA", role, clock.instant()));
        people.put(name, u);
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", u.getEmail(), "password", "integration-test-password"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        tokens.put(name, json.readTree(body).path("accessToken").asString());
    }

    String bearer(String name) {
        return "Bearer " + tokens.get(name);
    }

    @Test
    void eachRoleOnAndOffTheTeamSeesExactlyTheCasesTheRuleAllows() throws Exception {
        for (Role role : Role.values()) {
            person(role.name() + "-member", role);
            person(role.name() + "-outsider", role);
        }
        person("lead", Role.COLLECTOR);

        // A case created by the PROSECUTOR member (who joins its team, D-108), led by "lead", with every other
        // "-member" added to the team.
        String created = mvc.perform(post("/api/cases").header("Authorization", bearer("PROSECUTOR-member"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("caseNumber", "CS-" + UUID.randomUUID(), "title", "Scoped case",
                                "description", "only the team may see this", "leadOfficerId", people.get("lead").getId().toString()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String caseId = json.readTree(created).path("id").asString();
        for (Role role : Role.values()) {
            if (role == Role.PROSECUTOR) {
                continue; // already on the team as the creator
            }
            mvc.perform(post("/api/cases/" + caseId + "/members").header("Authorization", bearer("PROSECUTOR-member"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("userId", people.get(role.name() + "-member").getId().toString(),
                                    "caseRole", "OBSERVER"))))
                    .andExpect(status().isOk());
        }

        Set<Role> seesAll = Set.of(Role.AUDITOR, Role.JUDGE, Role.ADMIN);
        List<String> wrong = new ArrayList<>();
        List<String> names = new ArrayList<>(people.keySet());
        for (String name : names) {
            Role role = people.get(name).getRole();
            boolean onTeam = name.endsWith("-member") || name.equals("lead");
            boolean expected = onTeam || seesAll.contains(role);

            Set<String> listed = new HashSet<>();
            for (JsonNode c : json.readTree(mvc.perform(get("/api/cases").header("Authorization", bearer(name)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString())) {
                listed.add(c.path("id").asString());
            }
            if (listed.contains(caseId) != expected) {
                wrong.add(name + " list contains=" + listed.contains(caseId) + " (want " + expected + ")");
            }
            int detail = mvc.perform(get("/api/cases/" + caseId).header("Authorization", bearer(name)))
                    .andReturn().getResponse().getStatus();
            if (detail != (expected ? 200 : 404)) {
                wrong.add(name + " GET /{id} -> " + detail);
            }
            int evidence = mvc.perform(get("/api/cases/" + caseId + "/evidence").header("Authorization", bearer(name)))
                    .andReturn().getResponse().getStatus();
            if (evidence != (expected ? 200 : 404)) {
                wrong.add(name + " GET /{id}/evidence -> " + evidence);
            }
        }
        assertThat(wrong).as("case scope matrix").isEmpty();

        // An out-of-scope read is indistinguishable from a missing case, and it is audited.
        String outOfScope = mvc.perform(get("/api/cases/" + caseId).header("Authorization", bearer("FORENSIC_ANALYST-outsider")))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        UUID missing = UUID.randomUUID();
        String absent = mvc.perform(get("/api/cases/" + missing).header("Authorization", bearer("FORENSIC_ANALYST-outsider")))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(outOfScope).path("error").asString()).isEqualTo("NOT_FOUND")
                .isEqualTo(json.readTree(absent).path("error").asString());
        assertThat(json.readTree(outOfScope).path("message").asString())
                .isEqualTo(json.readTree(absent).path("message").asString().replace(missing.toString(), caseId));
        assertThat(auditLog.findAll()).filteredOn(a -> a.getAction() == AuditAction.ACCESS_DENIED
                        && ("case:" + caseId).equals(a.getResource())
                        && people.get("FORENSIC_ANALYST-outsider").getId().equals(a.getUserId()))
                .isNotEmpty();

        // D-116 (revised): a PROSECUTOR off the team holds MANAGE_CASES but cannot use it on this case - every write is
        // the same 404, nothing changes, and each denial is audited even though the write transaction rolls back.
        String outsider = bearer("PROSECUTOR-outsider");
        int put = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/cases/" + caseId)
                        .header("Authorization", outsider).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "hijacked"))))
                .andReturn().getResponse().getStatus();
        int add = mvc.perform(post("/api/cases/" + caseId + "/members").header("Authorization", outsider)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("userId", people.get("PROSECUTOR-outsider").getId().toString(),
                                "caseRole", "PROSECUTOR"))))
                .andReturn().getResponse().getStatus();
        int remove = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/cases/" + caseId + "/members/" + people.get("FORENSIC_ANALYST-member").getId())
                        .header("Authorization", outsider))
                .andReturn().getResponse().getStatus();
        assertThat(List.of(put, add, remove)).containsOnly(404);
        JsonNode after = json.readTree(mvc.perform(get("/api/cases/" + caseId).header("Authorization", bearer("ADMIN-member")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(after.path("title").asString()).isEqualTo("Scoped case");
        Set<String> team = new HashSet<>();
        after.path("members").forEach(m -> team.add(m.path("userId").asString()));
        assertThat(team).contains(people.get("FORENSIC_ANALYST-member").getId().toString())
                .doesNotContain(people.get("PROSECUTOR-outsider").getId().toString());
        assertThat(auditLog.findAll()).filteredOn(a -> a.getAction() == AuditAction.ACCESS_DENIED
                        && ("case:" + caseId).equals(a.getResource())
                        && people.get("PROSECUTOR-outsider").getId().equals(a.getUserId()))
                .hasSizeGreaterThanOrEqualTo(4); // detail + evidence reads in the matrix, plus the 3 writes
    }
}
