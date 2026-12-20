package com.blockevidence.backend.config;

import java.time.Duration;
import java.util.List;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * K4 (live audit 2026-12-20, DECISIONS D-104): the in-app request limiter read by
 * {@code security.RateLimitFilter}. Every value has an application.yml placeholder so the server's .env can
 * change it without a rebuild; {@code enabled=false} is the emergency off switch (ROLLBACK.md).
 *
 * @param authRequestsPerWindow POST /api/auth/login and POST /api/auth/refresh, each its own bucket, per client IP
 * @param apiRequestsPerWindow  every other /api/** request, per authenticated user (per IP if anonymous)
 * @param trustedProxies        IPs or CIDRs whose X-Forwarded-For is believed. The SAME variable as Tomcat's
 *                              RemoteIpValve (BLOCKEVIDENCE_TRUSTED_PROXIES), so the two can never disagree about
 *                              who the proxy is. Empty = never read the header.
 */
@Validated
@ConfigurationProperties("blockevidence.rate-limit")
public record RateLimitProperties(
        @DefaultValue("true") boolean enabled,
        @NotNull @DefaultValue("1m") Duration window,
        @Min(1) @DefaultValue("5") int authRequestsPerWindow,
        @Min(1) @DefaultValue("120") int apiRequestsPerWindow,
        @DefaultValue({}) List<String> trustedProxies) {
}
