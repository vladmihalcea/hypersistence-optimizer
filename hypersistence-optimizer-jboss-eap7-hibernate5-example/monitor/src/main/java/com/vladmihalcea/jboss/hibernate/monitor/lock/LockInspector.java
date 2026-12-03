package com.vladmihalcea.jboss.hibernate.monitor.lock;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

/**
 * <code>LockInspector</code> finds the locks that the transaction running on a JDBC Connection holds, and the
 * sessions waiting for them, by querying the lock tables of the database on that very Connection, so the inspection
 * sees the transaction from the inside, and the monitor doesn't need a connection of its own.
 * <p>
 * The supported databases are:
 * <ul>
 *     <li>PostgreSQL 9.6 or newer ({@code pg_locks}, {@code pg_blocking_pids}, {@code pg_stat_activity}),</li>
 *     <li>Db2 for Linux, UNIX, and Windows ({@code MON_GET_LOCKS}, {@code SYSIBMADM.MON_LOCKWAITS}),</li>
 *     <li>Db2 for z/OS ({@code SYSIBMADM.BLOCKING_THREADS}, held locks only, not verified yet), if the databases to
 *     inspect are configured.</li>
 * </ul>
 *
 * @author Vlad Mihalcea
 */
public abstract class LockInspector {

    /**
     * The longest statement text reported for a blocked session.
     */
    static final int MAX_STATEMENT_LENGTH = 1000;

    /**
     * Resolve the lock inspector of the database the Connection belongs to.
     *
     * @param connection JDBC Connection
     * @return the lock inspector, or {@code null} if the database is not supported
     * @throws SQLException if the database metadata could not be read
     */
    public static LockInspector of(Connection connection) throws SQLException {
        return of(connection, null);
    }

    /**
     * Resolve the lock inspector of the database the Connection belongs to.
     *
     * @param connection JDBC Connection
     * @param databases  the databases to inspect, which Db2 for z/OS requires, or {@code null}
     * @return the lock inspector, or {@code null} if the database is not supported, or if it's Db2 for z/OS, but
     * the databases are not given
     * @throws SQLException if the database metadata could not be read
     */
    public static LockInspector of(Connection connection, String databases) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        if (isDb2zOS(metaData)) {
            return databases != null && !databases.trim().isEmpty() ? new Db2zOSLockInspector(databases) : null;
        }
        String productName = String.valueOf(metaData.getDatabaseProductName());
        if ("PostgreSQL".equalsIgnoreCase(productName)) {
            int majorVersion = metaData.getDatabaseMajorVersion();
            int minorVersion = metaData.getDatabaseMinorVersion();
            // pg_blocking_pids was added in PostgreSQL 9.6
            if (majorVersion > 9 || (majorVersion == 9 && minorVersion >= 6)) {
                return new PostgreSQLLockInspector(majorVersion);
            }
            return null;
        }
        // Db2 for Linux, UNIX, and Windows reports DB2/LINUXX8664, DB2/NT64, DB2/AIX64, while Db2 for z/OS reports DB2
        if (productName.startsWith("DB2/")) {
            return new Db2LockInspector();
        }
        return null;
    }

    /**
     * Db2 for z/OS reports the {@code DB2} product name, and a {@code DSN} product version, e.g., {@code DSN12015}.
     *
     * @param metaData database metadata
     * @return whether the database is Db2 for z/OS
     * @throws SQLException if the database metadata could not be read
     */
    public static boolean isDb2zOS(DatabaseMetaData metaData) throws SQLException {
        return "DB2".equalsIgnoreCase(String.valueOf(metaData.getDatabaseProductName()).trim())
               && String.valueOf(metaData.getDatabaseProductVersion()).trim().toUpperCase().startsWith("DSN");
    }

    /**
     * Find the locks of the transaction running on the given Connection, and the sessions waiting for them.
     * <p>
     * The inspection must never change the outcome of the transaction: if it fails, the transaction must be in the
     * same state as before the inspection.
     *
     * @param connection the Connection of the inspected transaction
     * @return the lock snapshot
     * @throws SQLException if the inspection failed
     */
    public abstract LockSnapshot inspect(Connection connection) throws SQLException;

    /**
     * Put the statement of a blocked session on a single line, and shorten it if it's too long.
     *
     * @param statement statement text
     * @return the statement text to log
     */
    static String statement(String statement) {
        if (statement == null) {
            return null;
        }
        String singleLine = statement.trim().replaceAll("\\s+", " ");
        return singleLine.length() > MAX_STATEMENT_LENGTH
            ? singleLine.substring(0, MAX_STATEMENT_LENGTH) + "..."
            : singleLine;
    }
}
