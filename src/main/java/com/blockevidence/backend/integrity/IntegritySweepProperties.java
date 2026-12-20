package com.blockevidence.backend.integrity;

import java.time.Duration;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * C5 (security review 2, D-112): {@code blockevidence.integrity-sweep.*}. {@code enabled} switches the scheduled run
 * off (the test classpath does, src/test/resources/config/application.properties); {@code interval} is the gap
 * between the END of one sweep and the start of the next; {@code initialDelay} is how long after startup the first
 * one waits, so a restart does not immediately re-read every file.
 */
@Validated
@ConfigurationProperties("blockevidence.integrity-sweep")
public record IntegritySweepProperties(
        @DefaultValue("true") boolean enabled,
        @NotNull @DefaultValue("6h") Duration interval,
        @NotNull @DefaultValue("10m") Duration initialDelay) {
}
