package com.blockevidence.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import com.blockevidence.backend.BlockEvidenceApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.bootstrap.DefaultBootstrapContext;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.mock.env.MockEnvironment;

/**
 * D-05 / S-05 / S-12 / N-04 (docs/DEPLOYMENT_READINESS.md): one test per way a public deployment can be wrong,
 * plus the guarantee that matters most for everyone else - with the flag off, nothing is checked at all.
 */
class RealLedgerGuardTest {

    static final String STRONG_SEED = "a-strong-seed-password-0123456789"; // test-only, not a real credential

    @TempDir
    Path tmp;

    MockEnvironment env;

    /** A fully valid deployment: every test below breaks exactly one thing in it. */
    @BeforeEach
    void validDeployment() throws IOException {
        Path tls = Files.writeString(tmp.resolve("ca.crt"), "tls");
        Path signcerts = Files.createDirectories(tmp.resolve("msp/signcerts"));
        Files.writeString(signcerts.resolve("cert.pem"), "cert");
        Path keystore = Files.createDirectories(tmp.resolve("msp/keystore"));
        Files.writeString(keystore.resolve("abc_sk"), "key");
        Path wallet = Files.createDirectories(tmp.resolve("wallet"));

        env = new MockEnvironment();
        env.setActiveProfiles("dev");
        env.setProperty(RealLedgerGuard.FLAG, "true");
        env.setProperty("blockevidence.fabric.tls-cert-path", tls.toString());
        env.setProperty("blockevidence.fabric.cert-path", signcerts.toString());
        env.setProperty("blockevidence.fabric.key-path", keystore.toString());
        env.setProperty("blockevidence.fabric.wallet-dir", wallet.toString());
        env.setProperty("blockevidence.cors.allowed-origins", "https://blockevidence.example");
        env.setProperty("blockevidence.dev-seed.password", STRONG_SEED);
        env.setProperty("spring.datasource.password", "db-password-for-test");
    }

    List<String> problems() {
        return RealLedgerGuard.problems(env);
    }

    @Test
    void aFullyConfiguredDeploymentPasses() {
        assertThat(problems()).isEmpty();
    }

    // ------------------------------------------------------------------ flag off: today's behaviour, unchanged

    @Test
    void flagOffChecksNothingEvenWhenEverythingIsWrong() {
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("dev", "memory-ledger");
        local.setProperty(RealLedgerGuard.FLAG, "false");
        assertThat(RealLedgerGuard.problems(local)).isEmpty();
    }

    @Test
    void flagAbsentChecksNothing() {
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("memory-ledger");
        assertThat(RealLedgerGuard.problems(local)).isEmpty();
    }

    @Test
    void flagOffDoesNotThrowFromTheListener() {
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("memory-ledger");
        assertThatCode(() -> new RealLedgerGuard().onApplicationEvent(event(local))).doesNotThrowAnyException();
    }

    // ------------------------------------------------------------------ ledger and profiles

    @Test
    void memoryLedgerProfileIsRefused() {
        env.setActiveProfiles("dev", "memory-ledger");
        assertThat(problems()).singleElement().asString()
                .contains("SPRING_PROFILES_ACTIVE").contains("memory-ledger");
    }

    @Test
    void missingDevProfileIsRefusedBecauseNobodyCouldLogIn() {
        env.setActiveProfiles();
        assertThat(problems()).singleElement().asString()
                .contains("SPRING_PROFILES_ACTIVE").contains("'dev'");
    }

    // ------------------------------------------------------------------ Fabric paths

    @ParameterizedTest
    @CsvSource({
            "blockevidence.fabric.tls-cert-path, FABRIC_TLS_CERT_PATH",
            "blockevidence.fabric.cert-path, FABRIC_CERT_PATH",
            "blockevidence.fabric.key-path, FABRIC_KEY_PATH",
            "blockevidence.fabric.wallet-dir, FABRIC_WALLET_DIR"})
    void eachUnsetFabricPathIsNamed(String property, String variable) {
        env.setProperty(property, "");
        assertThat(problems()).singleElement().asString().contains(variable).contains("is not set");
    }

    @ParameterizedTest
    @CsvSource({
            "blockevidence.fabric.tls-cert-path, FABRIC_TLS_CERT_PATH",
            "blockevidence.fabric.cert-path, FABRIC_CERT_PATH",
            "blockevidence.fabric.key-path, FABRIC_KEY_PATH",
            "blockevidence.fabric.wallet-dir, FABRIC_WALLET_DIR"})
    void eachMissingFabricPathIsNamedWithThePath(String property, String variable) {
        String missing = tmp.resolve("nope").toString();
        env.setProperty(property, missing);
        assertThat(problems()).singleElement().asString()
                .contains(variable).contains(missing).contains("does not exist");
    }

    @Test
    void tlsCertThatIsADirectoryIsRefused() {
        env.setProperty("blockevidence.fabric.tls-cert-path", tmp.toString());
        assertThat(problems()).singleElement().asString().contains("FABRIC_TLS_CERT_PATH").contains("not a file");
    }

    @Test
    void keystoreDirectoryWithNoFileIsRefused() throws IOException {
        Path empty = Files.createDirectories(tmp.resolve("empty-keystore"));
        env.setProperty("blockevidence.fabric.key-path", empty.toString());
        assertThat(problems()).singleElement().asString()
                .contains("FABRIC_KEY_PATH").contains("exactly one file, found 0");
    }

    @Test
    void signcertsDirectoryWithTwoFilesIsRefused() throws IOException {
        Files.writeString(tmp.resolve("msp/signcerts/second.pem"), "cert");
        assertThat(problems()).singleElement().asString()
                .contains("FABRIC_CERT_PATH").contains("exactly one file, found 2");
    }

    @Test
    void certPathMayAlsoBeAPlainFile() {
        env.setProperty("blockevidence.fabric.cert-path", tmp.resolve("msp/signcerts/cert.pem").toString());
        assertThat(problems()).isEmpty();
    }

    @Test
    void walletThatIsAFileIsRefused() {
        env.setProperty("blockevidence.fabric.wallet-dir", tmp.resolve("ca.crt").toString());
        assertThat(problems()).singleElement().asString().contains("FABRIC_WALLET_DIR").contains("not a directory");
    }

    /** POSIX only (the VM and WSL): Windows has no 0000 mode to create an unreadable file with. */
    @Test
    void unreadableKeyIsRefused() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path key = tmp.resolve("msp/keystore/abc_sk");
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("---------"));
        assumeTrue(!Files.isReadable(key), "running as root, which can read anything");
        assertThat(problems()).singleElement().asString().contains("FABRIC_KEY_PATH").contains("not readable");
    }

    // ------------------------------------------------------------------ CORS

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3000", "http://blockevidence.example", "https://*.vercel.app", "https://"})
    void nonHttpsOrWildcardOriginIsRefused(String origin) {
        env.setProperty("blockevidence.cors.allowed-origins", origin);
        assertThat(problems()).singleElement().asString()
                .contains("BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS").contains(origin);
    }

    @Test
    void everyBadOriginInAListIsReported() {
        env.setProperty("blockevidence.cors.allowed-origins", "https://ok.example,http://bad.example,http://localhost:3000");
        assertThat(problems()).hasSize(2);
    }

    @Test
    void emptyOriginListIsRefused() {
        env.setProperty("blockevidence.cors.allowed-origins", "");
        assertThat(problems()).singleElement().asString().contains("BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS").contains("not set");
    }

    // ------------------------------------------------------------------ seed password and DB password

    @Test
    void missingSeedPasswordIsRefused() {
        env.setProperty("blockevidence.dev-seed.password", "");
        assertThat(problems()).singleElement().asString().contains("BLOCKEVIDENCE_DEV_SEED_PASSWORD").contains("not set");
    }

    @Test
    void fifteenCharacterSeedPasswordIsRefusedAndNeverEchoed() {
        String weak = "fifteen-chars!!";
        env.setProperty("blockevidence.dev-seed.password", weak);
        assertThat(problems()).singleElement().asString()
                .contains("BLOCKEVIDENCE_DEV_SEED_PASSWORD").contains("16").doesNotContain(weak);
    }

    @Test
    void sixteenCharacterSeedPasswordIsAccepted() {
        env.setProperty("blockevidence.dev-seed.password", "x".repeat(16));
        assertThat(problems()).isEmpty();
    }

    @Test
    void missingDbPasswordIsRefused() {
        env.setProperty("spring.datasource.password", "");
        assertThat(problems()).singleElement().asString().contains("DB_PASSWORD");
    }

    /** What application.yml actually holds when DB_PASSWORD is not in the environment at all. */
    @Test
    void unresolvedDbPasswordPlaceholderCountsAsMissing() {
        env.setProperty("spring.datasource.password", "${DB_PASSWORD}");
        assertThat(problems()).singleElement().asString().contains("DB_PASSWORD");
    }

    // ------------------------------------------------------------------ the listener itself

    @Test
    void listenerThrowsOneMessageNamingEveryProblem() {
        env.setActiveProfiles("dev", "memory-ledger");
        env.setProperty("blockevidence.fabric.wallet-dir", "");
        env.setProperty("blockevidence.dev-seed.password", "weakpw1");
        assertThatThrownBy(() -> new RealLedgerGuard().onApplicationEvent(event(env)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("3 problems")
                .hasMessageContaining("memory-ledger")
                .hasMessageContaining("FABRIC_WALLET_DIR")
                .hasMessageContaining("BLOCKEVIDENCE_DEV_SEED_PASSWORD")
                .message().doesNotContain("weakpw1");
    }

    /**
     * The real wiring: META-INF/spring.factories registers the guard, and it stops startup BEFORE any bean exists -
     * no database, Fabric or IPFS is reachable here, yet the failure is the guard's list, not a connection error.
     */
    @Test
    void realApplicationStartupIsStoppedBeforeAnyBeanIsCreated() {
        SpringApplication app = new SpringApplicationBuilder(BlockEvidenceApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("memory-ledger")
                .build();
        // A command-line arg, like the real BLOCKEVIDENCE_REQUIRE_REAL_LEDGER env var, outranks application.yml's
        // ${...:false}; SpringApplicationBuilder.properties() would NOT (default properties rank below it).
        assertThatThrownBy(() -> app.run("--" + RealLedgerGuard.FLAG + "=true"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true")
                .hasMessageContaining("memory-ledger")
                .hasMessageContaining("FABRIC_TLS_CERT_PATH");
    }

    private static ApplicationEnvironmentPreparedEvent event(MockEnvironment environment) {
        return new ApplicationEnvironmentPreparedEvent(new DefaultBootstrapContext(), new SpringApplication(),
                new String[0], environment);
    }
}
