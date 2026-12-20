package com.blockevidence.backend.security;

import java.util.List;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

/**
 * K4: the client address the rate limiter keys anonymous requests on. Called by {@link RateLimitFilter} only.
 *
 * <p>Two deployments, one rule. In production Tomcat's RemoteIpValve is ON (application.yml
 * forward-headers-strategy=native) and has already replaced remoteAddr with the real client before any filter
 * runs. That client is not a trusted proxy, so this class returns remoteAddr unchanged and never reads the header
 * a second time. With the valve OFF but a trusted proxy configured, this class does the same right-to-left walk
 * the valve would do. Either way X-Forwarded-For is believed ONLY when the TCP peer is a configured proxy. A client
 * talking to the backend directly cannot choose its own bucket by sending the header.
 */
public final class ClientIpResolver {

    /** audit_log.ip_address is VARCHAR(64); a longer value would fail the audit insert. */
    private static final int MAX_LENGTH = 64;
    /** IPv4/IPv6 literal characters only. IpAddressMatcher resolves non-literals via DNS, which a header must never
     *  trigger, so anything else is not passed to it. */
    private static final Pattern IP_LITERAL = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private final List<IpAddressMatcher> trusted;

    /** @throws IllegalArgumentException at startup if an entry is not an IP/CIDR. Fail fast: a typo here would
     *  otherwise silently put every user into the proxy's one bucket. */
    public ClientIpResolver(List<String> trustedProxies) {
        this.trusted = trustedProxies.stream().map(String::trim).filter(s -> !s.isEmpty())
                .map(ClientIpResolver::matcher).toList();
    }

    public String resolve(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (!isTrusted(peer)) {
            return clip(peer);
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) {
            return clip(peer);
        }
        String[] hops = forwarded.split(",");
        // Right to left: the right-most entry was written by our own proxy; a client can only PREPEND fake entries
        // on the left, and the walk stops at the first one that is not a proxy of ours, so it never gets that far.
        for (int i = hops.length - 1; i >= 0; i--) {
            String hop = hops[i].trim();
            if (!hop.isEmpty() && !isTrusted(hop)) {
                return clip(hop);
            }
        }
        return clip(peer); // every hop was one of our proxies
    }

    private boolean isTrusted(String address) {
        if (address == null || trusted.isEmpty() || !IP_LITERAL.matcher(address).matches()) {
            return false;
        }
        for (IpAddressMatcher m : trusted) {
            try {
                if (m.matches(address)) {
                    return true;
                }
            } catch (IllegalArgumentException e) {
                return false; // not a parseable literal after all
            }
        }
        return false;
    }

    private static IpAddressMatcher matcher(String entry) {
        String address = entry.contains("/") ? entry.substring(0, entry.indexOf('/')) : entry;
        if (!IP_LITERAL.matcher(address).matches()) {
            throw new IllegalArgumentException("Trusted proxy '" + entry + "' is not an IP address or CIDR range");
        }
        return new IpAddressMatcher(entry);
    }

    private static String clip(String value) {
        return value == null || value.length() <= MAX_LENGTH ? value : value.substring(0, MAX_LENGTH);
    }
}
