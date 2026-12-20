package com.blockevidence.backend.integrity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * C5 (D-112): the timer. Present only when {@code blockevidence.integrity-sweep.enabled} is true (the default; the
 * test classpath turns it off), and the ONLY place @EnableScheduling is switched on, so disabling the sweep leaves no
 * scheduler thread running. fixedDelay, not fixedRate: the next sweep starts {@code interval} after the previous one
 * ENDED, so a slow sweep (many large files) can never overlap itself on one instance; the advisory lock covers
 * overlap across instances. Retest follow-up 3 (D-117): the first run is 2 minutes after the scheduler starts (the
 * context is refreshed then, i.e. the app is ready), so /actuator/health stops saying UNKNOWN soon after a deploy
 * instead of after the first 6-hour interval, without slowing startup itself.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "blockevidence.integrity-sweep", name = "enabled", havingValue = "true", matchIfMissing = true)
public class IntegritySweepScheduling {

    private static final Logger log = LoggerFactory.getLogger(IntegritySweepScheduling.class);

    private final IntegritySweepService sweep;

    public IntegritySweepScheduling(IntegritySweepService sweep) {
        this.sweep = sweep;
    }

    @Scheduled(fixedDelayString = "${blockevidence.integrity-sweep.interval:6h}",
            initialDelayString = "${blockevidence.integrity-sweep.initial-delay:2m}")
    public void run() {
        try {
            sweep.runGuarded();
        } catch (RuntimeException e) {
            // Never let an exception escape: Spring would log it, but a failed lock or database call must not look
            // like a crash of the scheduler. The next run tries again after the interval.
            log.error("Integrity sweep failed: {}", e.toString(), e);
        }
    }
}
