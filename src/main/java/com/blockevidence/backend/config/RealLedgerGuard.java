package com.blockevidence.backend.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Deployment guard (docs/DEPLOYMENT_DESIGN.md section 2.4, docs/DEPLOYMENT_READINESS.md D-05/S-05/S-12/N-04).
 * When {@code BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true}, this refuses to let the application start unless it is
 * genuinely configured as the public deployment: real Fabric (never {@code memory-ledger}), every Fabric path
 * present and readable, https-only CORS, a strong seed password and a database password. Every problem found is
 * reported at once, each naming the exact environment variable or path, so one failed boot shows the whole list.
 *
 * <p><b>With the flag off (local dev, memory-ledger, every test) this does nothing at all</b> - startup behaves
 * exactly as it did before this class existed. That is deliberate: the app is designed to run without Fabric
 * ({@link FabricProperties#isConfigured()}), which is right locally and exactly wrong on a public server, where a
 * forgotten {@code memory-ledger} would boot, answer every request and quietly not be a blockchain.
 *
 * <p>Why an {@link ApplicationEnvironmentPreparedEvent} listener rather than a bean: it runs before ANY bean is
 * created - before the datasource connects, before Flyway, before the Fabric gateway - so a misconfigured deploy
 * fails with this one clear list instead of whichever bean happens to break first. Registered in
 * {@code META-INF/spring.factories}. {@link Ordered#LOWEST_PRECEDENCE} so it runs after Spring Boot's own config
 * data listener has loaded application.yml and the active profiles; before that, nothing here would resolve.
 *
 * <p>It reads configuration through a {@link Binder}, the same relaxed binding the real {@code *Properties}
 * records use, so it sees exactly the values the application would. It never logs a secret's value, only names.
 */
public class RealLedgerGuard implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {

    static final String FLAG = "blockevidence.require-real-ledger";
    /** S-05: the shared seed password guards every role, ADMIN and JUDGE included, on a public URL. */
    static final int MIN_SEED_PASSWORD_LENGTH = 16;

    private static final Logger log = LoggerFactory.getLogger(RealLedgerGuard.class);

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        List<String> problems = problems(event.getEnvironment());
        if (problems.isEmpty()) {
            return;
        }
        String message = "BLOCKEVIDENCE_REQUIRE_REAL_LEDGER=true, but this is not a valid real-ledger deployment ("
                + problems.size() + " problem" + (problems.size() == 1 ? "" : "s") + "):\n  - "
                + String.join("\n  - ", problems);
        log.error(message);
        // Thrown from SpringApplication.run: the context never starts, the JVM exits non-zero, and the container's
        // restart policy keeps it visibly failing rather than serving traffic on the wrong ledger.
        throw new IllegalStateException(message);
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    /** Every reason this environment is not a valid real-ledger deployment; empty if it is, or if the flag is off. */
    static List<String> problems(ConfigurableEnvironment env) {
        Binder binder = Binder.get(env);
        if (!binder.bind(FLAG, Boolean.class).orElse(false)) {
            return List.of();
        }
        List<String> problems = new ArrayList<>();

        // D-05: the in-memory reference ledger must never back the public deployment.
        if (env.matchesProfiles("memory-ledger")) {
            problems.add("SPRING_PROFILES_ACTIVE includes 'memory-ledger' (the in-memory reference ledger, not a "
                    + "blockchain); remove it");
        }
        // S-05: users exist only through DevUserSeeder until A4 is built, and it runs only under 'dev'.
        if (!env.matchesProfiles("dev")) {
            problems.add("SPRING_PROFILES_ACTIVE does not include 'dev', so DevUserSeeder will not run and no user "
                    + "can log in (A4 is not built)");
        }

        // D-05: the service identity (reads, health, event sync) and the A2 wallet (every write).
        checkFile(binder, problems, "FABRIC_TLS_CERT_PATH", "blockevidence.fabric.tls-cert-path");
        checkFileOrSingleFileDir(binder, problems, "FABRIC_CERT_PATH", "blockevidence.fabric.cert-path");
        checkFileOrSingleFileDir(binder, problems, "FABRIC_KEY_PATH", "blockevidence.fabric.key-path");
        checkDirectory(binder, problems, "FABRIC_WALLET_DIR", "blockevidence.fabric.wallet-dir");

        // S-12: the default (http://localhost:3000) would silently block the deployed frontend.
        List<String> origins = binder.bind("blockevidence.cors.allowed-origins", Bindable.listOf(String.class))
                .orElse(List.of());
        if (origins.isEmpty()) {
            problems.add("BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS is not set; set it to the frontend's https:// origin");
        }
        for (String origin : origins) {
            String o = origin.strip().toLowerCase(Locale.ROOT);
            if (!o.startsWith("https://") || o.length() <= "https://".length() || o.contains("*")) {
                problems.add("BLOCKEVIDENCE_CORS_ALLOWED_ORIGINS contains '" + origin.strip()
                        + "'; every origin must be an explicit https:// URL");
            }
        }

        // S-05: never print the value, only what is wrong with it.
        String seed = string(binder, "blockevidence.dev-seed.password");
        if (seed.isEmpty()) {
            problems.add("BLOCKEVIDENCE_DEV_SEED_PASSWORD is not set");
        } else if (seed.length() < MIN_SEED_PASSWORD_LENGTH) {
            problems.add("BLOCKEVIDENCE_DEV_SEED_PASSWORD is shorter than " + MIN_SEED_PASSWORD_LENGTH
                    + " characters (it is the shared password of every seeded role, ADMIN included)");
        }

        // N-04: without this, a missing DB_PASSWORD surfaces as a generic placeholder error from the datasource.
        if (string(binder, "spring.datasource.password").isEmpty()) {
            problems.add("DB_PASSWORD (spring.datasource.password) is not set");
        }
        return problems;
    }

    private static void checkFile(Binder binder, List<String> problems, String var, String property) {
        Path path = path(binder, problems, var, property);
        if (path == null) {
            return;
        }
        if (!Files.isRegularFile(path)) {
            problems.add(var + "=" + path + " is not a file");
        } else if (!Files.isReadable(path)) {
            problems.add(var + "=" + path + " is not readable by this process (check owner/group and mode)");
        }
    }

    /** Mirrors FabricLedgerService's own rule: a file, or a directory holding exactly one file (MSP layout). */
    private static void checkFileOrSingleFileDir(Binder binder, List<String> problems, String var, String property) {
        Path path = path(binder, problems, var, property);
        if (path == null) {
            return;
        }
        Path file = path;
        if (Files.isDirectory(path)) {
            List<Path> files;
            try (Stream<Path> children = Files.list(path)) {
                files = children.filter(Files::isRegularFile).toList();
            } catch (IOException e) {
                problems.add(var + "=" + path + " is a directory that cannot be listed (check its mode)");
                return;
            }
            if (files.size() != 1) {
                problems.add(var + "=" + path + " must hold exactly one file, found " + files.size());
                return;
            }
            file = files.get(0);
        }
        if (!Files.isRegularFile(file)) {
            problems.add(var + "=" + path + " is not a file or a directory");
        } else if (!Files.isReadable(file)) {
            problems.add(var + ": " + file + " is not readable by this process (check owner/group and mode)");
        }
    }

    private static void checkDirectory(Binder binder, List<String> problems, String var, String property) {
        Path path = path(binder, problems, var, property);
        if (path == null) {
            return;
        }
        if (!Files.isDirectory(path)) {
            problems.add(var + "=" + path + " is not a directory");
        } else if (!Files.isReadable(path) || !Files.isExecutable(path)) {
            problems.add(var + "=" + path + " is not readable by this process (check owner/group and mode)");
        }
    }

    /** The configured path, or null after recording why there is none. */
    private static Path path(Binder binder, List<String> problems, String var, String property) {
        String value = string(binder, property);
        if (value.isEmpty()) {
            problems.add(var + " (" + property + ") is not set");
            return null;
        }
        Path path;
        try {
            path = Path.of(value);
        } catch (InvalidPathException e) {
            problems.add(var + "=" + value + " is not a valid path");
            return null;
        }
        if (!Files.exists(path)) {
            problems.add(var + "=" + path + " does not exist");
            return null;
        }
        return path;
    }

    /**
     * Blank when unset. Boot's Binder leaves an unresolvable placeholder as literal text (e.g. application.yml's
     * {@code ${DB_PASSWORD}} with no DB_PASSWORD), so that counts as unset too.
     */
    private static String string(Binder binder, String property) {
        String value = binder.bind(property, String.class).orElse("").strip();
        return value.startsWith("${") ? "" : value;
    }
}
