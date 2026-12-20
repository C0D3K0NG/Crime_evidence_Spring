package com.blockevidence.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.blockevidence.backend.TestSecrets;
import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditLogRepository;
import com.blockevidence.backend.crypto.UserKeyService;
import com.blockevidence.backend.ledger.LedgerEvidenceEvent;
import com.blockevidence.backend.ledger.LedgerHistoryEntry;
import com.blockevidence.backend.ledger.LedgerService;
import com.blockevidence.backend.model.User;
import com.blockevidence.backend.repository.UserRepository;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.storage.IpfsClient;
import com.blockevidence.backend.support.FakeIpfsClient;
import com.blockevidence.backend.sync.EventProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A5 (security review 2, D-111): the case-scoped read rule through the REAL HTTP surface, real Postgres (the scope's
 * native UNION query and its joins actually run), the memory-ledger and the fake IPFS. Every read endpoint the review
 * listed is called for every user in the matrix below, and each answer is checked against the expected visibility:
 * visible = the endpoint's normal answer, not visible = 404 (same as a missing item). Lists and counts are checked to
 * contain exactly the visible items.
 *
 * <pre>
 *   item EV1  case A5-CASE, registered by the collector (also lead officer), the analyst is a case member
 *   item EV2  same case, pending transfer collector -> receiver (receiver is NOT a case member)
 *   item EV3  same case, transfer collector -> custodian, accepted (custodian is NOT a case member)
 *
 *   user                    role               relation                          sees
 *   collector               COLLECTOR          registrant, lead officer (member)  EV1 EV2 EV3
 *   analyst                 FORENSIC_ANALYST   case member                       EV1 EV2 EV3
 *   receiver                FORENSIC_ANALYST   pending receiver of EV2           EV2
 *   custodian               PROSECUTOR         current custodian of EV3          EV3
 *   outsiderAnalyst         FORENSIC_ANALYST   none                              -
 *   outsiderProsecutor      PROSECUTOR         none                              -
 *   judge / auditor / admin oversight                                            EV1 EV2 EV3
 * </pre>
 * The receiver and the custodian also hold a wrapped key once G3 processes the transfer (F3 Q2, an existing behaviour),
 * so for them two sources agree; EvidenceAccessServiceTest proves each source alone.
 */
@SpringBootTest(properties = "blockevidence.rate-limit.auth-requests-per-window=1000")
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("memory-ledger")
@Transactional
class CaseScopedReadIntegrationTest {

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
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired UserKeyService userKeys;
    @Autowired JsonMapper json;
    @Autowired Clock clock;
    @Autowired LedgerService ledger;
    @Autowired EventProcessor eventProcessor;
    @Autowired AuditLogRepository auditLog;

    final Map<String, String> tokens = new LinkedHashMap<>();
    final Map<String, User> people = new LinkedHashMap<>();
    long block = 1;

    User person(String name, Role role) throws Exception {
        User u = users.save(new User("a5-" + name + "@example.org", passwordEncoder.encode("integration-test-password"),
                "A5 " + name, "QA", role, clock.instant()));
        userKeys.provision(u.getId());
        people.put(name, u);
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", u.getEmail(), "password", "integration-test-password"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        tokens.put(name, json.readTree(body).path("accessToken").asString());
        return u;
    }

    String bearer(String name) {
        return "Bearer " + tokens.get(name);
    }

    JsonNode call(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        String body = mvc.perform(request).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    String register(String description) throws Exception {
        MockMultipartFile metadata = new MockMultipartFile("metadata", "", "application/json",
                ("{\"caseId\":\"A5-CASE\",\"type\":\"DIGITAL\",\"description\":\"" + description + "\"}")
                        .getBytes(StandardCharsets.UTF_8));
        MockMultipartFile file = new MockMultipartFile("file", "f.txt", "text/plain",
                ("content of " + description).getBytes(StandardCharsets.UTF_8));
        String body = mvc.perform(multipart("/api/evidence").file(metadata).file(file).header("Authorization", bearer("collector")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("evidenceId").asString();
    }

    int version(String evidenceId) {
        return ledger.getEvidence(evidenceId).orElseThrow().version();
    }

    void transfer(String evidenceId, String to) throws Exception {
        mvc.perform(post("/api/evidence/" + evidenceId + "/transfers").header("Authorization", bearer("collector"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("expectedVersion", version(evidenceId),
                                "toUserId", people.get(to).getId().toString(), "reason", "for analysis"))))
                .andExpect(status().isOk());
    }

    /** memory-ledger has no event listener (G3 is profile !memory-ledger): replay the ledger history through the real
     *  EventProcessor, exactly what the listener does, so the projection, activity feed and key wraps exist. */
    void sync(List<String> evidenceIds) {
        for (String id : evidenceIds) {
            for (LedgerHistoryEntry entry : ledger.getHistory(id)) {
                var r = entry.record();
                eventProcessor.apply(new LedgerEvidenceEvent(id, r.version(), entry.txId(), block++, r.lastAction()), r);
            }
        }
    }

    @Test
    void everyReadEndpointFollowsTheCaseScopeForEveryRoleAndRelation() throws Exception {
        person("collector", Role.COLLECTOR);
        person("analyst", Role.FORENSIC_ANALYST);
        person("receiver", Role.FORENSIC_ANALYST);
        person("custodian", Role.PROSECUTOR);
        person("outsiderAnalyst", Role.FORENSIC_ANALYST);
        person("outsiderProsecutor", Role.PROSECUTOR);
        person("judge", Role.JUDGE);
        person("auditor", Role.AUDITOR);
        person("admin", Role.ADMIN);

        JsonNode createdCase = call(post("/api/cases").header("Authorization", bearer("admin"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("caseNumber", "A5-CASE",
                        "title", "A5 scope", "leadOfficerId", people.get("collector").getId().toString()))));
        String caseId = createdCase.path("id").asString();
        mvc.perform(post("/api/cases/" + caseId + "/members").header("Authorization", bearer("admin"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "userId", people.get("analyst").getId().toString(), "caseRole", "FORENSIC_ANALYST"))))
                .andExpect(status().isOk());

        String ev1 = register("EV1");
        String ev2 = register("EV2");
        String ev3 = register("EV3");
        transfer(ev2, "receiver");
        transfer(ev3, "custodian");
        sync(List.of(ev1, ev2, ev3)); // the custodian's key for EV3 is wrapped here (F3 Q2), before they accept
        mvc.perform(post("/api/evidence/" + ev3 + "/transfers/accept").header("Authorization", bearer("custodian"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("expectedVersion", version(ev3), "note", "received"))))
                .andExpect(status().isOk());
        sync(List.of(ev3));

        Set<String> all = Set.of(ev1, ev2, ev3);
        Map<String, Set<String>> expected = new LinkedHashMap<>();
        expected.put("collector", all);
        expected.put("analyst", all);
        expected.put("receiver", Set.of(ev2));
        expected.put("custodian", Set.of(ev3));
        expected.put("outsiderAnalyst", Set.of());
        expected.put("outsiderProsecutor", Set.of());
        expected.put("judge", all);
        expected.put("auditor", all);
        expected.put("admin", all);

        Map<String, String> fileCids = new LinkedHashMap<>();
        for (String id : all) {
            fileCids.put(id, ledger.getEvidence(id).orElseThrow().fileCid());
        }

        List<String> mismatches = new ArrayList<>();
        for (var row : expected.entrySet()) {
            String who = row.getKey();
            for (String id : all) {
                boolean visible = row.getValue().contains(id);
                Map<String, Integer> answers = new LinkedHashMap<>();
                answers.put("GET /{id}", code(get("/api/evidence/" + id), who));
                answers.put("GET /{id}?verify=true", code(get("/api/evidence/" + id).param("verify", "true"), who));
                answers.put("GET /history", code(get("/api/evidence/" + id + "/history"), who));
                answers.put("GET /chain-of-custody", code(get("/api/evidence/" + id + "/chain-of-custody"), who));
                answers.put("GET /verify", code(get("/api/evidence/" + id + "/verify"), who));
                answers.put("GET /report", code(get("/api/evidence/" + id + "/report"), who));
                answers.put("GET /versions/1", code(get("/api/evidence/" + id + "/versions/1"), who));
                answers.put("GET /by-cid", code(get("/api/evidence/by-cid/" + fileCids.get(id)), who));
                for (var a : answers.entrySet()) {
                    int want = visible ? 200 : 404;
                    if (a.getValue() != want) {
                        mismatches.add(who + " " + a.getKey() + " on " + id + ": " + a.getValue() + " (want " + want + ")");
                    }
                }
                // The file is the one read that also needs a content key: out of scope 404 (A5 first), in scope but no
                // key 403 KEY_NOT_AUTHORISED (unchanged F2/F3 rule), in scope with a key 200.
                int file = code(get("/api/evidence/" + id + "/file"), who);
                if (!visible && file != 404) {
                    mismatches.add(who + " GET /file on " + id + ": " + file + " (want 404)");
                }
                if (visible && file != 200 && file != 403) {
                    mismatches.add(who + " GET /file on " + id + ": " + file + " (want 200 or 403)");
                }
            }

            Set<String> searched = ids(call(get("/api/evidence/search").param("size", "200")
                    .header("Authorization", bearer(who))).path("items"), "evidenceId");
            // Retest follow-up 2 (D-116, PROSECUTOR scoped too): the case record is scoped. Anyone off the team who is not
            // AUDITOR/JUDGE/ADMIN (receiver, custodian, both outsiders) gets 404 for the whole case, so its evidence list
            // is 404 - the receiver and the custodian still reach their item directly and through search.
            boolean seesCase = !Set.of("receiver", "custodian", "outsiderAnalyst", "outsiderProsecutor").contains(who);
            int caseListStatus = mvc.perform(get("/api/cases/" + caseId + "/evidence").header("Authorization", bearer(who)))
                    .andReturn().getResponse().getStatus();
            if (caseListStatus != (seesCase ? 200 : 404)) {
                mismatches.add(who + " case evidence status " + caseListStatus);
            }
            Set<String> caseList = seesCase ? ids(call(get("/api/cases/" + caseId + "/evidence")
                    .header("Authorization", bearer(who))), "evidenceId") : row.getValue();
            Set<String> activity = ids(call(get("/api/activity").param("size", "200").header("Authorization", bearer(who)))
                    .path("items"), "evidenceId");
            long total = call(get("/api/dashboard").header("Authorization", bearer(who))).path("totalEvidence").asLong();
            if (!searched.equals(row.getValue())) {
                mismatches.add(who + " search: " + searched + " (want " + row.getValue() + ")");
            }
            if (!caseList.equals(row.getValue())) {
                mismatches.add(who + " case evidence: " + caseList + " (want " + row.getValue() + ")");
            }
            if (!activity.equals(row.getValue())) {
                mismatches.add(who + " activity: " + activity + " (want " + row.getValue() + ")");
            }
            if (total != row.getValue().size()) {
                mismatches.add(who + " dashboard total: " + total + " (want " + row.getValue().size() + ")");
            }
        }
        assertThat(mismatches).isEmpty();

        // Writes are guarded the same way, BEFORE the ledger: an outsider's status change is the same 404 and changes nothing.
        int before = version(ev1);
        mvc.perform(post("/api/evidence/" + ev1 + "/status").header("Authorization", bearer("outsiderAnalyst"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("expectedVersion", before, "status", "PROCESSING",
                                "reason", "not mine"))))
                .andExpect(status().isNotFound());
        assertThat(version(ev1)).isEqualTo(before);

        // A6: refusals are audited as ACCESS_DENIED against the item, under the refused user.
        assertThat(auditLog.findAll()).filteredOn(r -> r.getAction() == AuditAction.ACCESS_DENIED
                        && people.get("outsiderAnalyst").getId().equals(r.getUserId()) && ev1.equals(r.getResource()))
                .isNotEmpty();

        // A receiver who REJECTS is no longer the pending receiver, but still holds the key G3 wrapped at initiation
        // (F3 Q2, unchanged - KNOWN_GAPS), so they stay in scope through that key. The reject itself answers 200
        // even in the case where it does take the caller out of scope (EvidenceService.afterWrite, unit-tested).
        mvc.perform(post("/api/evidence/" + ev2 + "/transfers/reject").header("Authorization", bearer("receiver"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("expectedVersion", version(ev2), "note", "wrong item"))))
                .andExpect(status().isOk());
        assertThat(code(get("/api/evidence/" + ev2), "receiver")).isEqualTo(200);

        // Removing the analyst from the case takes EV1 out of their scope (their wrapped key is revoked too, F3).
        mvc.perform(delete("/api/cases/" + caseId + "/members/" + people.get("analyst").getId())
                .header("Authorization", bearer("admin"))).andExpect(status().isOk());
        assertThat(code(get("/api/evidence/" + ev1), "analyst")).isEqualTo(404);
    }

    int code(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, String who) throws Exception {
        return mvc.perform(request.header("Authorization", bearer(who))).andReturn().getResponse().getStatus();
    }

    static Set<String> ids(JsonNode array, String field) {
        Set<String> out = new HashSet<>();
        if (array != null) {
            array.forEach(n -> out.add(n.path(field).asString()));
        }
        return out;
    }
}
