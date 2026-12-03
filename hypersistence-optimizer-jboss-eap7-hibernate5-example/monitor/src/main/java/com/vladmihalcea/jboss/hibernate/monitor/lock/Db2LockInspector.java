package com.vladmihalcea.jboss.hibernate.monitor.lock;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * <code>Db2LockInspector</code> inspects the locks of a Db2 for Linux, UNIX, and Windows transaction.
 * <p>
 * The held locks come from the {@code MON_GET_LOCKS} table function, filtered by the application handle of the
 * Connection ({@code MON_GET_APPLICATION_HANDLE}), without the package ({@code PLAN}) and variation locks every
 * transaction holds, and without the locks on the system catalog. Unlike PostgreSQL, Db2 keeps the row locks in its
 * lock list, so they are reported, counted per table and mode.
 * <p>
 * The blocked sessions come from the {@code SYSIBMADM.MON_LOCKWAITS} view, and their wait time from the lock wait
 * start time of the {@code MON_GET_APPL_LOCKWAIT} table function, since the view has a precision of one second.
 * <p>
 * Both queries run with the {@code UR} isolation level, so they don't lock the catalog rows they read. A failed
 * statement doesn't roll back a Db2 transaction, so the inspection needs no savepoint.
 *
 * @author Vlad Mihalcea
 */
class Db2LockInspector extends LockInspector {

    private static final String HELD_LOCKS =
        "SELECT LOCK_TYPE, LOCK_OBJECT, LOCK_MODE, COUNT(*) AS LOCK_COUNT " +
        "FROM ( " +
        "    SELECT " +
        "        LOWER(l.LOCK_OBJECT_TYPE) AS LOCK_TYPE, " +
        "        CASE " +
        "            WHEN t.TABNAME IS NOT NULL THEN RTRIM(t.TABSCHEMA) || '.' || t.TABNAME " +
        "            WHEN l.TAB_FILE_ID IS NOT NULL THEN 'object ' || VARCHAR(l.TAB_FILE_ID) || ' of tablespace ' || VARCHAR(l.TBSP_ID) " +
        "            WHEN l.TBSP_ID IS NOT NULL THEN VARCHAR(l.TBSP_ID) " +
        "            ELSE l.LOCK_NAME " +
        "        END AS LOCK_OBJECT, " +
        "        l.LOCK_MODE " +
        "    FROM TABLE(MON_GET_LOCKS(CLOB('<application_handle>' || VARCHAR(MON_GET_APPLICATION_HANDLE()) || '</application_handle>'), -2)) l " +
        "    LEFT JOIN SYSCAT.TABLES t ON t.TBSPACEID = l.TBSP_ID AND t.TABLEID = l.TAB_FILE_ID " +
        "    WHERE l.LOCK_OBJECT_TYPE NOT IN ('PLAN', 'VARIATION') " +
        "      AND (t.TABSCHEMA IS NULL OR t.TABSCHEMA <> 'SYSIBM') " +
        ") locks " +
        "GROUP BY LOCK_TYPE, LOCK_OBJECT, LOCK_MODE " +
        "ORDER BY LOCK_TYPE, LOCK_OBJECT, LOCK_MODE " +
        "WITH UR";

    private static final String BLOCKED_SESSIONS =
        "SELECT " +
        "    l.REQ_APPLICATION_HANDLE AS SESSION_ID, " +
        "    l.REQ_APPLICATION_NAME AS APPLICATION_NAME, " +
        "    l.REQ_USERID AS USER_NAME, " +
        "    COALESCE(" +
        "        (" +
        "            SELECT MAX(TIMESTAMPDIFF(1, CURRENT TIMESTAMP - w.LOCK_WAIT_START_TIME)) / 1000 " +
        "            FROM TABLE(MON_GET_APPL_LOCKWAIT(l.REQ_APPLICATION_HANDLE, -2)) w " +
        "            WHERE w.HLD_APPLICATION_HANDLE = l.HLD_APPLICATION_HANDLE" +
        "        ), " +
        "        CAST(l.LOCK_WAIT_ELAPSED_TIME AS BIGINT) * 1000" +
        "    ) AS WAIT_MILLIS, " +
        "    l.LOCK_MODE_REQUESTED, " +
        "    LOWER(l.LOCK_OBJECT_TYPE) || COALESCE(' ' || RTRIM(l.TABSCHEMA) || '.' || l.TABNAME, '') || ', held in ' || l.LOCK_MODE AS LOCK_OBJECT, " +
        "    CAST(l.REQ_STMT_TEXT AS VARCHAR(" + MAX_STATEMENT_LENGTH + ")) AS STATEMENT " +
        "FROM SYSIBMADM.MON_LOCKWAITS l " +
        "WHERE l.HLD_APPLICATION_HANDLE = MON_GET_APPLICATION_HANDLE() " +
        "ORDER BY WAIT_MILLIS DESC " +
        "WITH UR";

    @Override
    public LockSnapshot inspect(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            List<HeldLock> heldLocks = new ArrayList<>();
            try (ResultSet resultSet = statement.executeQuery(HELD_LOCKS)) {
                while (resultSet.next()) {
                    heldLocks.add(
                        new HeldLock(
                            resultSet.getString("LOCK_TYPE"),
                            resultSet.getString("LOCK_OBJECT"),
                            resultSet.getString("LOCK_MODE"),
                            resultSet.getInt("LOCK_COUNT")
                        )
                    );
                }
            }
            List<BlockedSession> blockedSessions = new ArrayList<>();
            try (ResultSet resultSet = statement.executeQuery(BLOCKED_SESSIONS)) {
                while (resultSet.next()) {
                    blockedSessions.add(
                        new BlockedSession(
                            "application handle " + resultSet.getLong("SESSION_ID"),
                            null,
                            resultSet.getString("APPLICATION_NAME"),
                            resultSet.getString("USER_NAME"),
                            resultSet.getLong("WAIT_MILLIS"),
                            resultSet.getString("LOCK_MODE_REQUESTED"),
                            resultSet.getString("LOCK_OBJECT"),
                            statement(resultSet.getString("STATEMENT"))
                        )
                    );
                }
            }
            return new LockSnapshot(heldLocks, blockedSessions);
        }
    }
}
