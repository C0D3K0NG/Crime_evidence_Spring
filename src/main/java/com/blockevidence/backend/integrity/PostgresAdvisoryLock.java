package com.blockevidence.backend.integrity;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Component;

/**
 * C5 (D-112): a Postgres SESSION advisory lock. Session-level, so it must be taken and released on the SAME
 * connection: this class holds one pooled connection for the whole sweep (the sweep's own queries run on other pooled
 * connections; only the lock lives on this one). {@code pg_try_advisory_lock} never waits - a second instance that
 * finds the lock held skips its run instead of queueing behind the first. If the JVM dies mid-sweep, Postgres frees the
 * lock when the connection drops, so a crash cannot leave the sweep locked out forever.
 */
@Component
public class PostgresAdvisoryLock implements SweepLock {

    private static final Logger log = LoggerFactory.getLogger(PostgresAdvisoryLock.class);

    /** Arbitrary but fixed: "BESW" (BlockEvidence SWeep). Every instance must use the same key. */
    static final long LOCK_KEY = 0x42455357L;

    private final DataSource dataSource;

    public PostgresAdvisoryLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public <T> T runExclusively(Supplier<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            if (!query(connection, "select pg_try_advisory_lock(?)")) {
                log.info("Integrity sweep skipped: another instance holds the sweep lock");
                return null;
            }
            try {
                return work.get();
            } finally {
                // Explicit: closing a POOLED connection does not end the session, so the lock would outlive the sweep.
                query(connection, "select pg_advisory_unlock(?)");
            }
        } catch (SQLException e) {
            throw new DataAccessResourceFailureException("Could not take or release the integrity sweep lock", e);
        }
    }

    private static boolean query(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, LOCK_KEY);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }
}
