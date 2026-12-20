package com.blockevidence.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.config.RateLimitProperties;
import com.blockevidence.backend.exception.ApiErrorWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * K4: the limiter as the security chain runs it, with a controllable clock. Small limits (3 auth / 4 api per minute)
 * keep each test short. The defaults (5 / 120) come from application.yml; that they are wired into the real
 * security chain is checked in SecurityAndErrorFormatTest (sixthLoginFromOneIpIs429...).
 */
class RateLimitFilterTest {

    /** A clock the test moves by hand. */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-20T10:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    final MutableClock clock = new MutableClock();
    final JsonMapper json = JsonMapper.builder().build();
    final AuditService audit = mock(AuditService.class);
    RateLimitFilter filter = filter(List.of());

    RateLimitFilter filter(List<String> trustedProxies) {
        return new RateLimitFilter(new RateLimitProperties(true, Duration.ofMinutes(1), 3, 4, trustedProxies), clock,
                new ApiErrorWriter(json), audit);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    MockHttpServletResponse send(String method, String path, String ip) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    MockHttpServletResponse sendAs(UUID userId, String path, String ip) throws Exception {
        var user = new AuthenticatedUser(userId, "u@example.com", Role.COLLECTOR);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(user, null, List.of()));
        try {
            return send("GET", path, ip);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void underTheLimitEveryRequestPasses() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(send("POST", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(200);
        }
        verify(audit, never()).recordDenied(eq(AuditAction.RATE_LIMITED), anyString(), anyString(), anyString());
    }

    @Test
    void overTheLimitIs429InApiErrorFormatWithRetryAfter() throws Exception {
        for (int i = 0; i < 3; i++) {
            send("POST", "/api/auth/login", "198.51.100.1");
        }
        clock.advance(Duration.ofSeconds(20));
        MockHttpServletResponse refused = send("POST", "/api/auth/login", "198.51.100.1");

        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(refused.getHeader("Retry-After")).isEqualTo("40");
        JsonNode body = json.readTree(refused.getContentAsString());
        assertThat(body.get("status").asInt()).isEqualTo(429);
        assertThat(body.get("error").asString()).isEqualTo("RATE_LIMITED");
        assertThat(body.get("path").asString()).isEqualTo("/api/auth/login");
        assertThat(body.get("message").asString()).isNotBlank();
        assertThat(body.get("fieldErrors").isArray()).isTrue();
        assertThat(body.get("timestamp").isNull()).isFalse();
    }

    @Test
    void oneAuditRowPerWindowNotPerRefusedRequest() throws Exception {
        for (int i = 0; i < 10; i++) {
            send("POST", "/api/auth/login", "198.51.100.1");
        }
        verify(audit, times(1)).recordDenied(eq(AuditAction.RATE_LIMITED), eq("/api/auth/login"), anyString(),
                eq("198.51.100.1"));
        clock.advance(Duration.ofMinutes(1));
        for (int i = 0; i < 4; i++) {
            send("POST", "/api/auth/login", "198.51.100.1");
        }
        verify(audit, times(2)).recordDenied(eq(AuditAction.RATE_LIMITED), eq("/api/auth/login"), anyString(),
                eq("198.51.100.1"));
    }

    @Test
    void theWindowResets() throws Exception {
        for (int i = 0; i < 3; i++) {
            send("POST", "/api/auth/login", "198.51.100.1");
        }
        assertThat(send("POST", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(429);
        clock.advance(Duration.ofSeconds(59));
        assertThat(send("POST", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(429);
        clock.advance(Duration.ofSeconds(1));
        assertThat(send("POST", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(200);
    }

    @Test
    void differentIpsHaveSeparateBuckets() throws Exception {
        for (int i = 0; i < 3; i++) {
            send("POST", "/api/auth/login", "198.51.100.1");
        }
        assertThat(send("POST", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(429);
        assertThat(send("POST", "/api/auth/login", "198.51.100.2").getStatus()).isEqualTo(200);
    }

    @Test
    void loginAndRefreshHaveSeparateBuckets() throws Exception {
        for (int i = 0; i < 3; i++) {
            send("POST", "/api/auth/login", "198.51.100.1");
        }
        assertThat(send("POST", "/api/auth/refresh", "198.51.100.1").getStatus()).isEqualTo(200);
    }

    @Test
    void differentUsersHaveSeparateBucketsEvenFromOneIp() throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            assertThat(sendAs(alice, "/api/evidence/search", "198.51.100.1").getStatus()).isEqualTo(200);
        }
        assertThat(sendAs(alice, "/api/evidence/search", "198.51.100.1").getStatus()).isEqualTo(429);
        assertThat(sendAs(bob, "/api/evidence/search", "198.51.100.1").getStatus()).isEqualTo(200);
        // the same user from another IP is still the same (exhausted) bucket
        assertThat(sendAs(alice, "/api/evidence/search", "198.51.100.9").getStatus()).isEqualTo(429);
    }

    @Test
    void anonymousApiRequestsFallBackToTheIp() throws Exception {
        for (int i = 0; i < 4; i++) {
            send("GET", "/api/cases", "198.51.100.1");
        }
        assertThat(send("GET", "/api/cases", "198.51.100.1").getStatus()).isEqualTo(429);
        assertThat(send("GET", "/api/cases", "198.51.100.2").getStatus()).isEqualTo(200);
        // and an authenticated user is not caught in that anonymous IP bucket
        assertThat(sendAs(UUID.randomUUID(), "/api/cases", "198.51.100.1").getStatus()).isEqualTo(200);
    }

    @Test
    void loginTrafficDoesNotSpendTheGeneralBudget() throws Exception {
        for (int i = 0; i < 3; i++) {
            send("POST", "/api/auth/login", "198.51.100.1");
        }
        for (int i = 0; i < 4; i++) {
            assertThat(send("GET", "/api/cases", "198.51.100.1").getStatus()).isEqualTo(200);
        }
    }

    @Test
    void healthPreflightAndNonApiPathsAreNotLimited() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(send("GET", "/actuator/health", "198.51.100.1").getStatus()).isEqualTo(200);
            assertThat(send("OPTIONS", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(200);
        }
        assertThat(send("POST", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(200);
    }

    @Test
    void disabledMeansNothingIsLimited() throws Exception {
        filter = new RateLimitFilter(new RateLimitProperties(false, Duration.ofMinutes(1), 1, 1, List.of()), clock,
                new ApiErrorWriter(json), audit);
        for (int i = 0; i < 10; i++) {
            assertThat(send("POST", "/api/auth/login", "198.51.100.1").getStatus()).isEqualTo(200);
        }
    }

    @Test
    void forwardedForIsBelievedOnlyFromTheTrustedProxy() throws Exception {
        filter = filter(List.of("172.30.0.10/32"));
        // Through the proxy: two different real clients behind one proxy address get separate buckets.
        for (int i = 0; i < 3; i++) {
            assertThat(sendForwarded("172.30.0.10", "203.0.113.5").getStatus()).isEqualTo(200);
        }
        assertThat(sendForwarded("172.30.0.10", "203.0.113.5").getStatus()).isEqualTo(429);
        assertThat(sendForwarded("172.30.0.10", "203.0.113.6").getStatus()).isEqualTo(200);
        // Directly from a non-proxy peer: the header is ignored, so rotating it does not escape the bucket.
        for (int i = 0; i < 3; i++) {
            sendForwarded("198.51.100.1", "203.0.113." + (100 + i));
        }
        assertThat(sendForwarded("198.51.100.1", "203.0.113.200").getStatus()).isEqualTo(429);
    }

    MockHttpServletResponse sendForwarded(String peer, String forwardedFor) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For", forwardedFor);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
