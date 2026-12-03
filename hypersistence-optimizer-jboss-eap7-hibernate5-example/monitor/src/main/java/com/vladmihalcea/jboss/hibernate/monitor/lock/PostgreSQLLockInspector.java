package com.vladmihalcea.jboss.hibernate.monitor.lock;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * <code>PostgreSQLLockInspector</code> inspects the locks of a PostgreSQL transaction.
 * <p>
 * The held locks come from {@code pg_locks}, without the locks every transaction takes on its own virtual
 * transaction id, and without the locks on indexes, sequences, and system catalogs (the inspection itself locks
 * {@code pg_locks}, {@code pg_class}, and {@code pg_stat_activity} until the end of the transaction). PostgreSQL
 * stores the row locks in the rows, not in {@code pg_locks}, so the rows a statement locked are reported by its JDBC
 * update count, and a session waiting for one of them shows up as waiting for the transaction id.
 * <p>
 * The blocked sessions are the ones whose {@code pg_blocking_pids} include the inspected transaction, plus the ones
 * queued behind them (e.g., the second session that wants to update the same row waits for the first one, which holds
 * the tuple lock).
 * <p>
 * A failed statement aborts a PostgreSQL transaction, so the inspection runs in a savepoint, which it rolls back if
 * a query fails, and releases otherwise. All the queries are sent in a single roundtrip.
 *
 * @author Vlad Mihalcea
 */
class PostgreSQLLockInspector extends LockInspector {

    static final String SAVEPOINT = "hibernate_monitor_locks";

    /**
     * The backend status that {@code pg_stat_activity} reads is cached until the end of the transaction, so it's
     * cleared before every inspection.
     */
    private static final String CLEAR_STATISTICS_SNAPSHOT = "SELECT pg_stat_clear_snapshot()";

    private static final String HELD_LOCKS =
        "SELECT " +
        "    CASE l.locktype " +
        "        WHEN 'relation' THEN CASE c.relkind WHEN 'v' THEN 'view' WHEN 'm' THEN 'materialized view' ELSE 'table' END " +
        "        WHEN 'transactionid' THEN 'transaction' " +
        "        WHEN 'tuple' THEN 'row' " +
        "        WHEN 'advisory' THEN 'advisory lock' " +
        "        ELSE l.locktype " +
        "    END AS lock_type, " +
        "    CASE " +
        "        WHEN l.locktype = 'transactionid' THEN CAST(l.transactionid AS text) " +
        "        WHEN l.locktype = 'advisory' THEN l.classid || ':' || l.objid || ':' || l.objsubid " +
        "        WHEN l.locktype = 'tuple' THEN CAST(CAST(l.relation AS regclass) AS text) || ' (' || l.page || ',' || l.tuple || ')' " +
        "        WHEN l.relation IS NOT NULL THEN CAST(CAST(l.relation AS regclass) AS text) " +
        "        ELSE COALESCE(CAST(l.objid AS text), '') " +
        "    END AS lock_object, " +
        "    l.mode AS lock_mode, " +
        "    COUNT(*) AS lock_count " +
        "FROM pg_locks l " +
        "LEFT JOIN pg_class c ON c.oid = l.relation " +
        "WHERE l.pid = pg_backend_pid() " +
        "  AND l.granted " +
        "  AND l.locktype <> 'virtualxid' " +
        "  AND (c.oid IS NULL OR (" +
        "      c.relkind NOT IN ('i', 'I', 'S') AND " +
        "      c.relnamespace NOT IN (SELECT n.oid FROM pg_namespace n WHERE n.nspname IN ('pg_catalog', 'pg_toast', 'information_schema'))" +
        "  )) " +
        "GROUP BY 1, 2, 3 " +
        "ORDER BY 1, 2, 3";

    private static final String WAIT_START = "{wait_start}";

    private static final String BLOCKED_SESSIONS =
        "WITH RECURSIVE " +
        "waiting AS ( " +
        "    SELECT w.pid, pg_blocking_pids(w.pid) AS blockers " +
        "    FROM (SELECT DISTINCT pid FROM pg_locks WHERE NOT granted AND pid IS NOT NULL) w " +
        "), " +
        "blocked (pid, blocker) AS ( " +
        "    SELECT w.pid, pg_backend_pid() FROM waiting w WHERE pg_backend_pid() = ANY (w.blockers) " +
        "    UNION " +
        "    SELECT w.pid, b.pid FROM waiting w JOIN blocked b ON b.pid = ANY (w.blockers) " +
        ") " +
        "SELECT " +
        "    b.pid AS session_id, " +
        "    NULLIF(b.blocker, pg_backend_pid()) AS blocker_id, " +
        "    a.application_name, " +
        "    a.usename AS user_name, " +
        "    CAST(EXTRACT(EPOCH FROM clock_timestamp() - " + WAIT_START + ") * 1000 AS bigint) AS wait_millis, " +
        "    l.mode AS lock_mode, " +
        "    CASE " +
        "        WHEN l.locktype = 'transactionid' AND t.relation IS NOT NULL THEN " +
        "            'row ' || CAST(CAST(t.relation AS regclass) AS text) || ' (' || t.page || ',' || t.tuple || ') of transaction ' || l.transactionid " +
        "        WHEN l.locktype = 'transactionid' THEN 'transaction ' || l.transactionid " +
        "        WHEN l.locktype = 'tuple' THEN 'row ' || CAST(CAST(l.relation AS regclass) AS text) || ' (' || l.page || ',' || l.tuple || ')' " +
        "        WHEN l.locktype = 'relation' THEN 'table ' || CAST(CAST(l.relation AS regclass) AS text) " +
        "        WHEN l.locktype = 'advisory' THEN 'advisory lock ' || l.classid || ':' || l.objid || ':' || l.objsubid " +
        "        ELSE l.locktype " +
        "    END AS lock_object, " +
        "    a.query AS statement " +
        "FROM blocked b " +
        "JOIN pg_stat_activity a ON a.pid = b.pid " +
        "LEFT JOIN pg_locks l ON l.pid = b.pid AND NOT l.granted " +
        "LEFT JOIN pg_locks t ON t.pid = b.pid AND t.granted AND t.locktype = 'tuple' " +
        "ORDER BY blocker_id NULLS FIRST, wait_millis DESC";

    private final String inspectionSql;

    /**
     * @param majorVersion the PostgreSQL major version
     */
    PostgreSQLLockInspector(int majorVersion) {
        // pg_locks.waitstart was added in PostgreSQL 14, so older versions measure the wait from the statement start
        this(HELD_LOCKS, BLOCKED_SESSIONS.replace(WAIT_START, majorVersion >= 14 ? "COALESCE(l.waitstart, a.query_start)" : "a.query_start"));
    }

    /**
     * @param heldLocksSql       the query of the held locks
     * @param blockedSessionsSql the query of the blocked sessions
     */
    PostgreSQLLockInspector(String heldLocksSql, String blockedSessionsSql) {
        this.inspectionSql =
            "SAVEPOINT " + SAVEPOINT + "; " +
            CLEAR_STATISTICS_SNAPSHOT + "; " +
            heldLocksSql + "; " +
            blockedSessionsSql + "; " +
            "RELEASE SAVEPOINT " + SAVEPOINT;
    }

    @Override
    public LockSnapshot inspect(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            try {
                return inspect(statement);
            } catch (SQLException e) {
                rollbackToSavepoint(statement, e);
                throw e;
            }
        }
    }

    private LockSnapshot inspect(Statement statement) throws SQLException {
        List<HeldLock> heldLocks = null;
        List<BlockedSession> blockedSessions = null;
        int resultSetCount = 0;
        boolean resultSetReturned = statement.execute(inspectionSql);
        while (resultSetReturned || statement.getUpdateCount() != -1) {
            if (resultSetReturned) {
                try (ResultSet resultSet = statement.getResultSet()) {
                    resultSetCount++;
                    if (resultSetCount == 2) {
                        heldLocks = heldLocks(resultSet);
                    } else if (resultSetCount == 3) {
                        blockedSessions = blockedSessions(resultSet);
                    }
                }
            }
            resultSetReturned = statement.getMoreResults();
        }
        if (heldLocks == null || blockedSessions == null) {
            throw new SQLException("The lock inspection returned " + resultSetCount + " result sets instead of 3");
        }
        return new LockSnapshot(heldLocks, blockedSessions);
    }

    private static List<HeldLock> heldLocks(ResultSet resultSet) throws SQLException {
        List<HeldLock> heldLocks = new ArrayList<>();
        while (resultSet.next()) {
            heldLocks.add(
                new HeldLock(
                    resultSet.getString("lock_type"),
                    resultSet.getString("lock_object"),
                    resultSet.getString("lock_mode"),
                    resultSet.getInt("lock_count")
                )
            );
        }
        return heldLocks;
    }

    private static List<BlockedSession> blockedSessions(ResultSet resultSet) throws SQLException {
        List<BlockedSession> blockedSessions = new ArrayList<>();
        // A session queued behind another blocked session can also wait for us directly, so it's reported once
        Set<String> sessionIds = new LinkedHashSet<>();
        while (resultSet.next()) {
            String sessionId = "pid " + resultSet.getInt("session_id");
            if (!sessionIds.add(sessionId)) {
                continue;
            }
            int blockerId = resultSet.getInt("blocker_id");
            blockedSessions.add(
                new BlockedSession(
                    sessionId,
                    resultSet.wasNull() ? null : "pid " + blockerId,
                    resultSet.getString("application_name"),
                    resultSet.getString("user_name"),
                    resultSet.getLong("wait_millis"),
                    resultSet.getString("lock_mode"),
                    resultSet.getString("lock_object"),
                    statement(resultSet.getString("statement"))
                )
            );
        }
        return blockedSessions;
    }

    /**
     * Restore the transaction to the state it had before the inspection. If the savepoint could not be created,
     * the transaction was already aborted by a previous statement, so it's not affected either.
     */
    private static void rollbackToSavepoint(Statement statement, SQLException failure) {
        try {
            statement.execute("ROLLBACK TO SAVEPOINT " + SAVEPOINT + "; RELEASE SAVEPOINT " + SAVEPOINT);
        } catch (SQLException e) {
            failure.addSuppressed(e);
        }
    }
}
