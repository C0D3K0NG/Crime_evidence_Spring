package com.blockevidence.backend.security;

import java.io.IOException;
import java.time.Clock;

import com.blockevidence.backend.audit.AuditAction;
import com.blockevidence.backend.audit.AuditService;
import com.blockevidence.backend.config.RateLimitProperties;
import com.blockevidence.backend.exception.ApiErrorWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * K4 (live audit 2026-12-20, DECISIONS D-104/D-105): refuses requests over budget with 429 + Retry-After in the
 * K1 ApiError format, and writes one RATE_LIMITED audit row (A6) per key per window.
 *
 * <p>Position: SecurityConfig adds it directly AFTER {@link JwtAuthenticationFilter}, so a valid bearer token has
 * already put an {@link AuthenticatedUser} in the SecurityContext and the general budget can be per user. It runs
 * BEFORE authorization, so it also limits requests that would end in 401/403. The login endpoint is limited per IP
 * because the caller has no identity yet; that is the brute-force case the audit found (15 failed logins accepted).
 *
 * <p>Not limited: anything outside /api/** (health checks from the deploy scripts, Swagger when enabled) and CORS
 * preflights (OPTIONS), which the browser sends on its own and would otherwise halve every user's budget.
 *
 * <p>Built by SecurityConfig with {@code new}, not a @Component, for the same reason as JwtAuthenticationFilter: a
 * Filter bean would be registered a second time as a plain servlet filter outside the security chain.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    static final String LOGIN = "/api/auth/login";
    static final String REFRESH = "/api/auth/refresh";

    private final RateLimitProperties properties;
    private final FixedWindowRateLimiter limiter;
    private final ClientIpResolver ipResolver;
    private final ApiErrorWriter errorWriter;
    private final AuditService audit;

    public RateLimitFilter(RateLimitProperties properties, Clock clock, ApiErrorWriter errorWriter, AuditService audit) {
        this.properties = properties;
        this.limiter = new FixedWindowRateLimiter(clock, properties.window());
        this.ipResolver = new ClientIpResolver(properties.trustedProxies());
        this.errorWriter = errorWriter;
        this.audit = audit;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !properties.enabled() || "OPTIONS".equalsIgnoreCase(request.getMethod())
                || !path(request).startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = path(request);
        String ip = ipResolver.resolve(request);
        String key;
        int limit;
        if ("POST".equalsIgnoreCase(request.getMethod()) && (LOGIN.equals(path) || REFRESH.equals(path))) {
            // Separate buckets for login and refresh (D-105): a user whose refresh happens to fall in the same
            // minute as a re-login is not locked out, and each endpoint is still capped at the configured rate.
            key = path + "|ip:" + ip;
            limit = properties.authRequestsPerWindow();
        } else {
            AuthenticatedUser user = currentUser();
            key = user != null ? "api|user:" + user.userId() : "api|ip:" + ip;
            limit = properties.apiRequestsPerWindow();
        }

        FixedWindowRateLimiter.Decision decision = limiter.tryAcquire(key, limit);
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }
        if (decision.firstRejection()) {
            recordAudit(path, key, limit, ip);
        }
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(decision.retryAfterSeconds()));
        errorWriter.write(response, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                "Too many requests. Try again in " + decision.retryAfterSeconds() + " seconds.", path);
    }

    /** An audit failure (e.g. the database is down) must not turn a 429 into a 500, and must not let the request
     *  through either; it is logged and the 429 is still sent. */
    private void recordAudit(String path, String key, int limit, String ip) {
        try {
            // The bucket key names the scope (user id or IP), never a token or password.
            audit.recordDenied(AuditAction.RATE_LIMITED, path, "limit " + limit + "/" + properties.window()
                    + " exceeded for " + key, ip);
        } catch (RuntimeException e) {
            log.warn("Could not write the RATE_LIMITED audit row for {}: {}", path, e.toString());
        }
    }

    private static AuthenticatedUser currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof AuthenticatedUser u ? u : null;
    }

    private static String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        return context != null && !context.isEmpty() && uri.startsWith(context) ? uri.substring(context.length()) : uri;
    }
}
