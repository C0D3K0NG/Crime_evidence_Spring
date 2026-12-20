package com.blockevidence.backend.integrity;

import java.util.function.Supplier;

/**
 * C5: "at most one sweep at a time, across every backend instance". {@link #runExclusively} runs {@code work} only if
 * the lock was free, and returns null without running it otherwise. An interface so the sweep is unit-testable
 * without a database; production uses {@link PostgresAdvisoryLock}.
 */
public interface SweepLock {

    <T> T runExclusively(Supplier<T> work);
}
