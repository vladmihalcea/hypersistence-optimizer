package com.vladmihalcea.jboss.hibernate.monitor.lock;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * <code>Db2zOSLockInspector</code> inspects the locks of a Db2 for z/OS transaction with the
 * {@code SYSIBMADM.BLOCKING_THREADS} table function (Db2 12 function level 100 with its APAR, and Db2 13), which
 * returns the locks and claims the threads hold on the given databases, including the row and page locks.
 * <p>
 * The rows of the transaction are the ones whose LUWID is the one Db2 derives from the DRDA correlation token of the
 * connection ({@link Db2Correlator#luwidPattern}), read from the JCC connection, or from the
 * {@code CURRENT CLIENT_CORR_TOKEN} special register, if the JCC connection can't be reached.
 * <p>
 * Db2 for z/OS has no SQL interface for the threads waiting for a lock (the IFCID 150 records are read through the
 * Instrumentation Facility Interface by the monitoring products), so no blocked session is reported. The snapshot
 * carries the correlation token instead, which Db2 prints in the {@code THREAD-INFO} of the {@code DSNT376I} timeout
 * and {@code DSNT375I} deadlock messages, so these messages can be matched with the transaction.
 * <p>
 * Without a database filter, the function scans the whole IRLM, so the databases must be given. The function reports
 * the authorization errors as rows of type {@code E}, which are turned into an {@link SQLException}.
 * <p>
 * <strong>Not verified on Db2 for z/OS yet</strong>: the column names and codes come from the IBM documentation, and
 * the way the LUWID relates to the correlation token has to be confirmed with {@code Db2zOSLockProbeTest}.
 *
 * @author Vlad Mihalcea
 */
class Db2zOSLockInspector extends LockInspector {

    /**
     * The Db2 for z/OS database names (A-Z, 0-9, #, @, $), with the {@code *} and {@code :} patterns of
     * {@code BLOCKING_THREADS}, comma-separated.
     */
    private static final Pattern DATABASES = Pattern.compile("[A-Z0-9#@$*:]+(,[A-Z0-9#@$*:]+)*");

    private static final String CLIENT_CORRELATION_TOKEN = "SELECT CURRENT CLIENT_CORR_TOKEN FROM SYSIBM.SYSDUMMY1";

    private static final Map<String, String> LOCK_TYPES = new HashMap<>();

    private static final Map<String, String> CLAIM_CLASSES = new HashMap<>();

    private static final Map<String, String> LOCK_STATES = new HashMap<>();

    static {
        LOCK_TYPES.put("00", HeldLock.PAGE);
        LOCK_TYPES.put("01", "database");
        LOCK_TYPES.put("02", "page set");
        LOCK_TYPES.put("03", "partition");
        LOCK_TYPES.put("06", "lock-specific partition");
        LOCK_TYPES.put("07", "open page set");
        LOCK_TYPES.put("09", "page set piece");
        LOCK_TYPES.put("0F", "mass delete of table space");
        LOCK_TYPES.put("10", "table");
        LOCK_TYPES.put("12", "package");
        LOCK_TYPES.put("14", "cursor stability drain");
        LOCK_TYPES.put("15", "repeatable read drain");
        LOCK_TYPES.put("16", "write drain");
        LOCK_TYPES.put("18", HeldLock.ROW);
        LOCK_TYPES.put("30", "LOB");

        CLAIM_CLASSES.put("20", "WR");
        CLAIM_CLASSES.put("40", "RR");
        CLAIM_CLASSES.put("60", "RR,WR");
        CLAIM_CLASSES.put("80", "CS");
        CLAIM_CLASSES.put("A0", "CS,WR");

        LOCK_STATES.put("01", "US");
        LOCK_STATES.put("02", "IS");
        LOCK_STATES.put("03", "IX");
        LOCK_STATES.put("04", "S");
        LOCK_STATES.put("05", "U");
        LOCK_STATES.put("06", "SIX");
        LOCK_STATES.put("07", "NSU");
        LOCK_STATES.put("08", "X");
    }

    private final String heldLocksSql;

    /**
     * @param databases the databases whose locks are inspected, e.g., {@code FORUMDB} or {@code FORUM*,AUDITDB}
     */
    Db2zOSLockInspector(String databases) {
        String databaseList = databases == null ? "" : databases.replace(" ", "").toUpperCase(Locale.ROOT);
        if (!DATABASES.matcher(databaseList).matches() || databaseList.startsWith("*")) {
            throw new IllegalArgumentException(
                "The Db2 for z/OS databases must be a comma-separated list of database names or patterns that " +
                "doesn't start with '*', since that scans the whole IRLM, but it was [" + databases + "]"
            );
        }
        // The database list is validated, so it's safe to inline it as the table function argument
        this.heldLocksSql =
            "SELECT T.TYPE, T.SUBTYPE, T.STATE, T.OBJECT_QUALIFIER, T.OBJECT_NAME, T.INFO, COUNT(*) AS LOCK_COUNT " +
            "FROM TABLE(SYSIBMADM.BLOCKING_THREADS('" + databaseList + "')) T " +
            "WHERE T.TYPE = 'E' OR (T.TYPE IN ('L', 'C') AND T.LUWID LIKE ?) " +
            "GROUP BY T.TYPE, T.SUBTYPE, T.STATE, T.OBJECT_QUALIFIER, T.OBJECT_NAME, T.INFO " +
            "WITH UR";
    }

    @Override
    public LockSnapshot inspect(Connection connection) throws SQLException {
        String correlator = Db2Correlator.of(connection);
        if (correlator == null) {
            correlator = clientCorrelationToken(connection);
        }
        String luwidPattern = Db2Correlator.luwidPattern(correlator);
        if (luwidPattern == null) {
            throw new SQLException("Could not resolve the correlation token of the connection, which was [" + correlator + "]");
        }
        List<HeldLock> heldLocks = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(heldLocksSql)) {
            statement.setString(1, luwidPattern);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String type = trim(resultSet.getString("TYPE"));
                    if ("E".equals(type)) {
                        throw new SQLException("BLOCKING_THREADS reported: " + trim(resultSet.getString("INFO")));
                    }
                    heldLocks.add(heldLock(
                        type,
                        trim(resultSet.getString("SUBTYPE")),
                        trim(resultSet.getString("STATE")),
                        trim(resultSet.getString("OBJECT_QUALIFIER")),
                        trim(resultSet.getString("OBJECT_NAME")),
                        resultSet.getInt("LOCK_COUNT")
                    ));
                }
            }
        }
        return new LockSnapshot(heldLocks, Collections.<BlockedSession>emptyList(), "correlation token " + correlator);
    }

    /**
     * Describe a lock or a claim of the {@code BLOCKING_THREADS} result, e.g., {@code X on 2 rows of FORUMDB.POSTTS},
     * {@code IX on page set FORUMDB.POSTTS}, or {@code CS claim on page set FORUMDB.POSTTS}.
     */
    static HeldLock heldLock(String type, String subtype, String state, String qualifier, String name, int count) {
        String object = qualifier == null || qualifier.isEmpty() ? String.valueOf(name) : qualifier + "." + name;
        if ("C".equals(type)) {
            String claimClass = CLAIM_CLASSES.get(subtype);
            return new HeldLock("page set", object, (claimClass != null ? claimClass : subtype) + " claim", count);
        }
        String lockType = LOCK_TYPES.get(subtype);
        String lockState = LOCK_STATES.get(state);
        return new HeldLock(
            lockType != null ? lockType : "lock type " + subtype,
            object,
            lockState != null ? lockState : "state " + state,
            count
        );
    }

    private static String clientCorrelationToken(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(CLIENT_CORRELATION_TOKEN)) {
            return resultSet.next() ? trim(resultSet.getString(1)) : null;
        }
    }

    private static String trim(String value) {
        return value != null ? value.trim() : null;
    }
}
