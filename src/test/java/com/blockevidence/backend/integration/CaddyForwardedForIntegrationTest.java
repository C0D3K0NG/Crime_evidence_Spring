package com.blockevidence.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.MountableFile;

/**
 * Security review 2, item 9 (D-113): the PROXY half of "a client cannot forge its audited IP". The backend half - the
 * header is believed only from the trusted proxy's address - is ForwardedClientIpIntegrationTest (FromTheTrustedProxy
 * / FromAnUntrustedPeer / Defaults, a real Tomcat). This class proves the other half with the REAL deploy/Caddyfile in
 * the REAL Caddy image docker-compose.prod.yml pins (the tag is read from that file, so the two cannot drift): Caddy
 * REPLACES a client-sent X-Forwarded-For / X-Forwarded-Proto with the TCP peer it actually saw, rather than appending
 * to it. Without this, the backend's "right-most untrusted hop" would still be the true client, but a future
 * Caddyfile change (e.g. a global trusted_proxies for a CDN) could silently start passing client values through - this
 * test is the tripwire for that.
 *
 * <p>The upstream is a second Caddy container under the network alias {@code backend} (the name the Caddyfile proxies
 * to) that answers with the headers it received. Same image, so the test needs no image besides the one production uses.
 */
class CaddyForwardedForIntegrationTest {

    static final Pattern IMAGE = Pattern.compile("(?m)^\\s*image:\\s*(caddy:\\S+)\\s*$");
    static final Pattern ECHO = Pattern.compile("xff=\\[([^\\]]*)\\] xfp=\\[([^\\]]*)\\]");

    static Network network;
    static GenericContainer<?> echo;
    static GenericContainer<?> proxy;

    @BeforeAll
    static void start() throws IOException {
        Matcher m = IMAGE.matcher(Files.readString(Path.of("docker-compose.prod.yml")));
        assertThat(m.find()).as("docker-compose.prod.yml pins a caddy image").isTrue();
        String image = m.group(1);

        network = Network.newNetwork();
        echo = new GenericContainer<>(image).withNetwork(network).withNetworkAliases("backend")
                .withCopyToContainer(Transferable.of(":8080 {\n\trespond \"xff=[{http.request.header.X-Forwarded-For}] "
                        + "xfp=[{http.request.header.X-Forwarded-Proto}]\"\n}\n"), "/etc/caddy/Caddyfile")
                .withExposedPorts(8080).waitingFor(Wait.forHttp("/").forPort(8080));
        echo.start();
        // ":80" as the site address: plain HTTP on any host name, so the test needs no certificate. Everything else -
        // the reverse_proxy block, the headers, the global options - is the production file, byte for byte.
        proxy = new GenericContainer<>(image).withNetwork(network)
                .withEnv("BLOCKEVIDENCE_PUBLIC_HOST", ":80").withEnv("BLOCKEVIDENCE_LEGACY_HOSTS", "")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("deploy/Caddyfile")), "/etc/caddy/Caddyfile")
                .withExposedPorts(80).waitingFor(Wait.forHttp("/").forPort(80));
        proxy.start();
    }

    @AfterAll
    static void stop() {
        if (proxy != null) {
            proxy.stop();
        }
        if (echo != null) {
            echo.stop();
        }
        if (network != null) {
            network.close();
        }
    }

    /** What the upstream received: [X-Forwarded-For, X-Forwarded-Proto]. */
    String[] forwarded(String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://" + proxy.getHost() + ":" + proxy.getMappedPort(80) + "/"));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        String body = HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString()).body();
        Matcher m = ECHO.matcher(body);
        assertThat(m.find()).as("echo answer: " + body).isTrue();
        return new String[] { m.group(1), m.group(2) };
    }

    @Test
    void withNoClientHeaderTheUpstreamSeesOneAddressTheTcpPeer() throws Exception {
        String[] seen = forwarded();
        assertThat(seen[0]).matches("[0-9a-fA-F:.]+").doesNotContain(",");
    }

    @Test
    void aSpoofedForwardedForIsReplacedNotAppended() throws Exception {
        String peer = forwarded()[0];

        String[] seen = forwarded("X-Forwarded-For", "6.6.6.6");

        assertThat(seen[0]).isEqualTo(peer).doesNotContain("6.6.6.6");
    }

    @Test
    void aSpoofedChainAndProtoAreReplacedToo() throws Exception {
        String peer = forwarded()[0];

        String[] seen = forwarded("X-Forwarded-For", "6.6.6.6, 7.7.7.7", "X-Forwarded-Proto", "https");

        assertThat(seen[0]).isEqualTo(peer).doesNotContain("6.6.6.6").doesNotContain("7.7.7.7");
        assertThat(seen[1]).as("the real scheme of this connection, not the client's claim").isEqualTo("http");
    }
}
