package com.blockevidence.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** K4: whose address the limiter keys on. Mirrors the RemoteIpValve rules that ForwardedClientIpIntegrationTest
 *  checks for the audit log, so the two cannot drift apart unnoticed. */
class ClientIpResolverTest {

    static MockHttpServletRequest request(String peer, String xff) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/cases");
        r.setRemoteAddr(peer);
        if (xff != null) {
            r.addHeader("X-Forwarded-For", xff);
        }
        return r;
    }

    @Test
    void noTrustedProxyMeansTheHeaderIsIgnored() {
        var resolver = new ClientIpResolver(List.of());
        assertThat(resolver.resolve(request("198.51.100.1", "203.0.113.7"))).isEqualTo("198.51.100.1");
    }

    @Test
    void fromTheTrustedProxyTheRightMostUntrustedHopIsTheClient() {
        var resolver = new ClientIpResolver(List.of("172.30.0.10/32"));
        assertThat(resolver.resolve(request("172.30.0.10", "203.0.113.7"))).isEqualTo("203.0.113.7");
        // a client-prepended fake entry on the left is never reached
        assertThat(resolver.resolve(request("172.30.0.10", "1.2.3.4, 203.0.113.7"))).isEqualTo("203.0.113.7");
    }

    @Test
    void fromAnyOtherPeerTheHeaderIsIgnored() {
        var resolver = new ClientIpResolver(List.of("172.30.0.10/32"));
        assertThat(resolver.resolve(request("172.30.0.11", "203.0.113.7"))).isEqualTo("172.30.0.11");
    }

    @Test
    void proxyWithoutHeaderOrOnlyProxyHopsFallsBackToThePeer() {
        var resolver = new ClientIpResolver(List.of("172.30.0.0/24"));
        assertThat(resolver.resolve(request("172.30.0.10", null))).isEqualTo("172.30.0.10");
        assertThat(resolver.resolve(request("172.30.0.10", "172.30.0.12"))).isEqualTo("172.30.0.10");
    }

    @Test
    void exactAddressesWorkAsWellAsRanges() {
        var resolver = new ClientIpResolver(List.of(" 127.0.0.1 ", ""));
        assertThat(resolver.resolve(request("127.0.0.1", "203.0.113.7"))).isEqualTo("203.0.113.7");
    }

    @Test
    void aTrustedProxyThatIsNotAnAddressFailsAtStartup() {
        assertThatThrownBy(() -> new ClientIpResolver(List.of("caddy.internal")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("caddy.internal");
    }

    @Test
    void anOverlongHopIsClippedToTheAuditColumnWidth() {
        var resolver = new ClientIpResolver(List.of("172.30.0.10"));
        String hop = "x".repeat(100);
        assertThat(resolver.resolve(request("172.30.0.10", hop))).hasSize(64);
    }
}
