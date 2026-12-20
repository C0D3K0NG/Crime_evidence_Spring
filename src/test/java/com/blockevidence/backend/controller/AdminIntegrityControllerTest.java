package com.blockevidence.backend.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.blockevidence.backend.TestSecrets;
import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.config.ClockConfig;
import com.blockevidence.backend.config.CorsProperties;
import com.blockevidence.backend.config.JwtProperties;
import com.blockevidence.backend.config.RateLimitProperties;
import com.blockevidence.backend.exception.ApiErrorWriter;
import com.blockevidence.backend.exception.GlobalExceptionHandler;
import com.blockevidence.backend.integrity.IntegritySweepService;
import com.blockevidence.backend.security.ApiAccessDeniedHandler;
import com.blockevidence.backend.security.ApiAuthenticationEntryPoint;
import com.blockevidence.backend.security.JwtService;
import com.blockevidence.backend.security.Role;
import com.blockevidence.backend.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Retest follow-up 3 (D-117) at the HTTP layer: the real security chain and rate limiter, with the sweep mocked so
 * "already running" can be stated exactly instead of raced. The API budget is lowered to 3 per window so the K4 limit on
 * this endpoint can be shown without 120 calls.
 */
@EnableConfigurationProperties({ JwtProperties.class, CorsProperties.class, RateLimitProperties.class })
@WebMvcTest(controllers = AdminIntegrityController.class, properties = "blockevidence.rate-limit.api-requests-per-window=3")
@Import({ SecurityConfig.class, JwtService.class, ApiAuthenticationEntryPoint.class, ApiAccessDeniedHandler.class,
        ApiErrorWriter.class, GlobalExceptionHandler.class, ClockConfig.class })
class AdminIntegrityControllerTest {

    @DynamicPropertySource
    static void jwtSecret(DynamicPropertyRegistry registry) {
        registry.add("blockevidence.jwt.secret", () -> TestSecrets.JWT_SECRET);
    }

    @Autowired MockMvc mvc;
    @Autowired JwtService jwtService;
    @MockitoBean IntegritySweepService sweep;
    @MockitoBean AuditService audit;
    @MockitoBean UserDetailsService userDetailsService;

    /** A fresh user per call site, so each test has its own rate-limit bucket. */
    String bearer(Role role, UUID userId) {
        return "Bearer " + jwtService.issueAccessToken(userId, "u@example.org", role).token();
    }

    @Test
    void anAdminStartsASweepAndGets202AtOnceAndTheRequestIsAudited() throws Exception {
        when(sweep.startInBackground()).thenReturn(true);

        mvc.perform(post("/api/admin/integrity/run").header("Authorization", bearer(Role.ADMIN, UUID.randomUUID())))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("STARTED"));

        verify(audit).recordAction(eq(AuditAction.INTEGRITY_SWEEP_REQUESTED), eq("integrity-sweep"), any());
    }

    @Test
    void aSweepAlreadyRunningIs409InTheApiErrorFormatAndNotAudited() throws Exception {
        when(sweep.startInBackground()).thenReturn(false);

        mvc.perform(post("/api/admin/integrity/run").header("Authorization", bearer(Role.ADMIN, UUID.randomUUID())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("SWEEP_RUNNING"));

        verify(audit, never()).recordAction(any(), any(), any());
    }

    @Test
    void everyOtherRoleIs403AndNothingStarts() throws Exception {
        for (Role role : Role.values()) {
            if (role == Role.ADMIN) {
                continue;
            }
            mvc.perform(post("/api/admin/integrity/run").header("Authorization", bearer(role, UUID.randomUUID())))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/admin/integrity/run")).andExpect(status().isUnauthorized());
        verify(sweep, never()).startInBackground();
    }

    @Test
    void theEndpointIsRateLimitedLikeAnyOtherApiCall() throws Exception {
        when(sweep.startInBackground()).thenReturn(false);
        String admin = bearer(Role.ADMIN, UUID.randomUUID());
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/admin/integrity/run").header("Authorization", admin)).andExpect(status().isConflict());
        }
        mvc.perform(post("/api/admin/integrity/run").header("Authorization", admin))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.error").value("RATE_LIMITED"));
    }
}
