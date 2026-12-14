package com.blockevidence.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

import com.blockevidence.backend.TestSecrets;
import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditLog;
import com.blockevidence.backend.audit.AuditLogRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * S-06 / N-08 (docs/DEPLOYMENT_READINESS.md): the A6 audit log records the REAL client IP behind the reverse
 * proxy, and only the proxy can say what that is. Each nested class boots the real application on a real port
 * (real Tomcat, so the real RemoteIpValve - MockMvc would bypass it) with a different trust configuration, sends a
 * real unauthenticated request carrying X-Forwarded-For, and reads the AUTH_FAILED row that request produced.
 *
 * <p>The test client always connects from 127.0.0.1, so "the proxy" is simulated by trusting (or not) 127.0.0.1.
 * Settings go through the same environment variable names docker-compose.prod.yml uses, so application.yml's own
 * placeholders are what is under test, not hand-set server.* properties.
 */
class ForwardedClientIpIntegrationTest {

    /** One container for every nested context (each is a separate Spring context, so a per-class @Container
     *  would start one per class). Stopped by Testcontainers' reaper when the JVM exits. */
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    static final String CLIENT = "203.0.113.7"; // TEST-NET-3, documentation-only address

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("blockevidence.jwt.secret", () -> TestSecrets.JWT_SECRET);
        registry.add("blockevidence.encryption.master-key", () -> TestSecrets.ENCRYPTION_MASTER_KEY);
    }

    abstract static class Base {
        @LocalServerPort int port;
        @Autowired AuditLogRepository auditLog;
        final HttpClient http = HttpClient.newHttpClient();

        /** Sends an unauthenticated request (-> 401 -> AUTH_FAILED audit row) and returns the IP that row holds. */
        String auditedIpFor(Map<String, String> headers) throws Exception {
            String path = "/api/cases/" + UUID.randomUUID(); // unique, so the row is unambiguous
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
            headers.forEach(request::header);
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(401);
            AuditLog row = auditLog.findAll().stream()
                    .filter(r -> path.equals(r.getResource()) && r.getAction() == AuditAction.AUTH_FAILED)
                    .findFirst().orElseThrow();
            return row.getIpAddress();
        }

        String apiDocsServerUrl(Map<String, String> headers) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs")).GET();
            headers.forEach(request::header);
            String body = http.send(request.build(), HttpResponse.BodyHandlers.ofString()).body();
            int at = body.indexOf("\"url\":\"");
            return body.substring(at + 7, body.indexOf('"', at + 7));
        }
    }

    /** The deployment: the request comes from the trusted proxy, so its X-Forwarded-For is believed. */
    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "SERVER_FORWARD_HEADERS_STRATEGY=native", "BLOCKEVIDENCE_TRUSTED_PROXIES=127.0.0.1/32"})
    @ActiveProfiles("memory-ledger")
    class FromTheTrustedProxy extends Base {

        @Test
        void auditRecordsTheForwardedClientIp() throws Exception {
            assertThat(auditedIpFor(Map.of("X-Forwarded-For", CLIENT))).isEqualTo(CLIENT);
        }

        /** A client that prepends its own fake entry: the proxy appends the real one, which is what is chosen. */
        @Test
        void aClientPrependedFakeEntryIsIgnored() throws Exception {
            assertThat(auditedIpFor(Map.of("X-Forwarded-For", "6.6.6.6, " + CLIENT))).isEqualTo(CLIENT);
        }

        @Test
        void forwardedHttpsMakesSwaggerAdvertiseAnHttpsServer() throws Exception {
            assertThat(apiDocsServerUrl(Map.of("X-Forwarded-Proto", "https"))).startsWith("https://");
        }
    }

    /** Someone reaching the backend directly (not via the proxy): the same headers must change nothing. */
    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "SERVER_FORWARD_HEADERS_STRATEGY=native", "BLOCKEVIDENCE_TRUSTED_PROXIES=172.30.0.10/32"})
    @ActiveProfiles("memory-ledger")
    class FromAnUntrustedPeer extends Base {

        @Test
        void spoofedForwardedForIsIgnored() throws Exception {
            assertThat(auditedIpFor(Map.of("X-Forwarded-For", CLIENT))).isEqualTo("127.0.0.1");
        }

        @Test
        void spoofedForwardedProtoIsIgnored() throws Exception {
            assertThat(apiDocsServerUrl(Map.of("X-Forwarded-Proto", "https"))).startsWith("http://");
        }
    }

    /** Native strategy but no trusted proxy configured: fails safe (nothing trusted), never Boot's private-range default. */
    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "SERVER_FORWARD_HEADERS_STRATEGY=native"})
    @ActiveProfiles("memory-ledger")
    class NativeWithNoTrustedProxy extends Base {

        @Test
        void forwardedForIsIgnored() throws Exception {
            assertThat(auditedIpFor(Map.of("X-Forwarded-For", CLIENT))).isEqualTo("127.0.0.1");
        }
    }

    /** Local dev and every existing test: defaults only. Must be exactly the pre-change behaviour. */
    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @ActiveProfiles("memory-ledger")
    class Defaults extends Base {

        @Test
        void forwardedForIsIgnoredAndTheSocketAddressIsRecorded() throws Exception {
            assertThat(auditedIpFor(Map.of("X-Forwarded-For", CLIENT))).isEqualTo("127.0.0.1");
        }

        @Test
        void requestWithoutAnyHeaderStillRecordsTheSocketAddress() throws Exception {
            assertThat(auditedIpFor(Map.of())).isEqualTo("127.0.0.1");
        }
    }
}
