package com.vladmihalcea.jboss.hibernate.monitor.lock;

import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorSettings;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;

/**
 * <code>LockMonitor</code> inspects the locks of the monitored transactions, when the
 * {@code hibernate.monitor.locks.inspect} setting is enabled:
 * <ul>
 *     <li>after every statement, it logs the locks the statement acquired (DEBUG), and the sessions that started
 *     waiting for the locks of the transaction (WARN),</li>
 *     <li>before a resource-local transaction commits, it checks the blocked sessions once more, since a session
 *     could have started waiting after the last statement (a JTA transaction has released its connection by then,
 *     and the monitor never acquires one on its own),</li>
 *     <li>at the end of the transaction, it logs a lock report: the locks the transaction held, and every session
 *     it blocked, with the longest wait time observed.</li>
 * </ul>
 * The inspection queries run on the Connection of the transaction, bypassing datasource-proxy, so they're neither
 * logged nor counted as application statements. If an inspection fails, the locks of that transaction are no longer
 * inspected, and the transaction goes on unaffected.
 * <p>
 * With {@code hibernate.monitor.locks.inspected_statements=modifying}, only the statements that report an update
 * count, and the {@code SELECT ... FOR UPDATE} queries, are followed by an inspection.
 *
 * @author Vlad Mihalcea
 */
public class LockMonitor {

    private static final Logger LOGGER = LoggerFactory.getLogger(LockMonitor.class);

    private static final int MAX_STATEMENT_LENGTH = 200;

    private final String uniqueName;

    private final boolean modifyingStatementsOnly;

    private final String databases;

    private volatile boolean inspectorResolved;

    private volatile LockInspector inspector;

    /**
     * @param configuration the monitor configuration
     */
    public LockMonitor(MonitorConfiguration configuration) {
        this.uniqueName = configuration.getUniqueName();
        this.modifyingStatementsOnly = configuration.isInspectModifyingStatementLocksOnly();
        this.databases = configuration.getLockDatabases();
    }

    /**
     * Inspect the locks after a statement was executed.
     *
     * @param context    the transaction that executed the statement
     * @param connection the Connection of the transaction
     * @param statement  the SQL statement, used in the log message
     * @param modifying  whether the statement changed or locked rows on purpose: it reported an update count, or
     *                   it's a {@code SELECT ... FOR UPDATE} query
     */
    public void statementExecuted(TransactionContext context, Connection connection, String statement, boolean modifying) {
        if (modifyingStatementsOnly && !modifying) {
            return;
        }
        LockSnapshot snapshot = inspect(context, connection);
        if (snapshot == null) {
            return;
        }
        TransactionLocks locks = context.getLocks();
        List<HeldLock> acquiredLocks = locks.acquired(snapshot);
        if (!acquiredLocks.isEmpty()) {
            LOGGER.debug("Statement [{}] acquired the locks {}", abbreviate(statement), acquiredLocks);
        }
        logBlockedSessions(context, locks.blocked(snapshot));
    }

    /**
     * Inspect the locks right before the transaction commits.
     *
     * @param context    the transaction about to commit
     * @param connection the Connection of the transaction
     */
    public void beforeCompletion(TransactionContext context, Connection connection) {
        LockSnapshot snapshot = inspect(context, connection);
        if (snapshot == null) {
            return;
        }
        TransactionLocks locks = context.getLocks();
        locks.acquired(snapshot);
        logBlockedSessions(context, locks.blocked(snapshot));
    }

    /**
     * Log the lock report of a completed transaction: the locks it held, and the sessions it blocked.
     *
     * @param context the completed transaction
     */
    public void transactionCompleted(TransactionContext context) {
        TransactionLocks locks = context.getLocks();
        if (locks == null || !locks.isInspected()) {
            return;
        }
        Collection<HeldLock> heldLocks = locks.getHeldLocks();
        Collection<BlockedSession> blockedSessions = locks.getBlockedSessions();
        // e.g., the correlation token Db2 for z/OS prints in its lock timeout and deadlock messages
        String session = locks.getSession() != null ? " with " + locks.getSession() : "";
        if (!blockedSessions.isEmpty()) {
            LOGGER.warn(
                "Transaction [{}]{} held the locks {} and blocked {} {}: {}",
                context.getId(),
                session,
                heldLocks,
                blockedSessions.size(),
                blockedSessions.size() == 1 ? "session" : "sessions",
                blockedSessions
            );
        } else if (!heldLocks.isEmpty()) {
            LOGGER.info("Transaction [{}]{} held the locks {}", context.getId(), session, heldLocks);
        }
    }

    private LockSnapshot inspect(TransactionContext context, Connection connection) {
        TransactionLocks locks = context.getLocks();
        if (locks.isDisabled()) {
            return null;
        }
        try {
            LockInspector lockInspector = inspector(connection);
            // Without a transaction, the locks are released when the statement ends
            if (lockInspector == null || connection.getAutoCommit()) {
                return null;
            }
            return lockInspector.inspect(connection);
        } catch (SQLException | RuntimeException e) {
            locks.disable();
            LOGGER.warn(
                "Could not inspect the locks of transaction [{}], so its locks are no longer inspected: {}",
                context.getId(),
                e.getMessage()
            );
            LOGGER.debug("The lock inspection failure of transaction [{}]", context.getId(), e);
            return null;
        }
    }

    private void logBlockedSessions(TransactionContext context, List<BlockedSession> blockedSessions) {
        for (BlockedSession blockedSession : blockedSessions) {
            LOGGER.warn("Transaction [{}] blocks {}", context.getId(), blockedSession);
        }
    }

    /**
     * Resolve the lock inspector from the first Connection, since all the Connections of a SessionFactory belong
     * to the same database.
     */
    private LockInspector inspector(Connection connection) throws SQLException {
        if (!inspectorResolved) {
            synchronized (this) {
                if (!inspectorResolved) {
                    DatabaseMetaData metaData = connection.getMetaData();
                    String database = metaData.getDatabaseProductName() + " " + metaData.getDatabaseProductVersion();
                    try {
                        inspector = LockInspector.of(connection, databases);
                    } catch (IllegalArgumentException e) {
                        LOGGER.warn("The [{}] monitor can't inspect the locks of the [{}] database: {}", uniqueName, database, e.getMessage());
                    }
                    inspectorResolved = true;
                    if (inspector != null) {
                        LOGGER.info("The [{}] monitor inspects the locks with the {}", uniqueName, inspector.getClass().getSimpleName());
                        if (inspector instanceof Db2zOSLockInspector) {
                            LOGGER.info(
                                "Db2 for z/OS has no SQL interface for the threads waiting for a lock, so the [{}] " +
                                "monitor reports the held locks only, with the correlation token of the thread, which " +
                                "the DSNT376I (timeout) and DSNT375I (deadlock) messages show in their THREAD-INFO",
                                uniqueName
                            );
                        }
                    } else if (LockInspector.isDb2zOS(metaData) && (databases == null || databases.trim().isEmpty())) {
                        LOGGER.warn(
                            "The [{}] monitor can't inspect the locks of the [{}] database, since the [{}] setting " +
                            "doesn't list the databases to inspect",
                            uniqueName,
                            database,
                            MonitorSettings.LOCKS_DATABASES
                        );
                    } else if (!LockInspector.isDb2zOS(metaData)) {
                        LOGGER.warn(
                            "The [{}] monitor can't inspect the locks of the [{}] database, since it supports " +
                            "PostgreSQL 9.6 or newer, Db2 for Linux, UNIX, and Windows, and Db2 for z/OS",
                            uniqueName,
                            database
                        );
                    }
                }
            }
        }
        return inspector;
    }

    private static String abbreviate(String statement) {
        if (statement == null) {
            return "";
        }
        return statement.length() > MAX_STATEMENT_LENGTH ? statement.substring(0, MAX_STATEMENT_LENGTH) + "..." : statement;
    }
}
