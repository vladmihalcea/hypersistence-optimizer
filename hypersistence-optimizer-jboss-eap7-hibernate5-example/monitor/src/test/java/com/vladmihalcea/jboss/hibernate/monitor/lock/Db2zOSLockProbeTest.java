package com.vladmihalcea.jboss.hibernate.monitor.lock;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Probes a Db2 for z/OS server, e.g., through an SSH tunnel, to verify what the {@link Db2zOSLockInspector} relies on,
 * and writes what it finds to {@code target/db2zos-probe-<time>.txt}. It's skipped unless {@code db2zos.url} is set:
 * <pre>
 * mvn -pl monitor test -Dtest=Db2zOSLockProbeTest -Dsurefire.failIfNoSpecifiedTests=false
 *     -Ddb2zos.url=jdbc:db2://localhost:4460/LOCATION -Ddb2zos.user=USER -Ddb2zos.password=PASSWORD
 *     -Ddb2zos.database=DBNAME
 *     [-Ddb2zos.table=SCHEMA.TABLE -Ddb2zos.keyColumn=ID -Ddb2zos.keyValue=1 -Ddb2zos.column=COL]
 *     [-Ddb2zos.createTable=true] [-Ddb2zos.commands=true] [-Ddb2zos.waitForTimeout=true]
 *     [-Ddb2zos.lockTimeout=20] [-Ddb2zos.jcc.sslConnection=true ...]
 * </pre>
 * <ol>
 *     <li>It reports the server, the driver, the client special registers, and the JCC correlation token.</li>
 *     <li>It calls {@code BLOCKING_THREADS} on the database, to check the privileges and how long it takes.</li>
 *     <li>With a table ({@code db2zos.table}, or {@code db2zos.createTable}, which creates {@code HO_LOCK_PROBE} in the
 *     database and drops it at the end), transaction A updates one row without changing it
 *     ({@code SET column = column}), and the probe lists the {@code BLOCKING_THREADS} rows of A, to check that their
 *     LUWID contains the unique id of the correlation token, and runs the {@link Db2zOSLockInspector}.</li>
 *     <li>Transaction B updates the same row and waits for A, with {@code CURRENT LOCK TIMEOUT} set to
 *     {@code db2zos.lockTimeout} seconds. With {@code db2zos.commands}, the probe shows the
 *     {@code -DISPLAY THREAD} of A and the {@code -DISPLAY DATABASE ... LOCKS} of the table space while B waits,
 *     through {@code SYSPROC.ADMIN_COMMAND_DB2}. With {@code db2zos.waitForTimeout}, A waits until B times out, so
 *     the DBA can find the {@code DSNT376I} message, and check its THREAD-INFO against the correlation token of A.</li>
 *     <li>Both transactions roll back, so no data is changed.</li>
 * </ol>
 * The {@code BLOCKING_THREADS} rows of the other threads are only counted, not printed, and
 * {@code -DISPLAY DATABASE ... LOCKS} is limited to the table space of the probed table. Prefer
 * {@code db2zos.createTable}, or a table without triggers, since the update fires the UPDATE triggers, even if it's
 * rolled back.
 *
 * @author Vlad Mihalcea
 */
public class Db2zOSLockProbeTest {

    private static final String PROBE_TABLE = "HO_LOCK_PROBE";

    private final List<String> report = new ArrayList<>();

    @Test
    public void probe() throws Exception {
        String url = System.getProperty("db2zos.url");
        assumeTrue(url != null && !url.trim().isEmpty(), "Set -Ddb2zos.url to probe a Db2 for z/OS server");
        String database = required("db2zos.database").toUpperCase();
        boolean createTable = Boolean.getBoolean("db2zos.createTable");
        boolean commands = Boolean.getBoolean("db2zos.commands");

        String table = createTable ? null : System.getProperty("db2zos.table");
        String keyColumn = System.getProperty("db2zos.keyColumn", "ID");
        String keyValue = System.getProperty("db2zos.keyValue", "1");
        String column = System.getProperty("db2zos.column", createTable ? "V" : keyColumn);
        boolean tableCreated = false;

        try (Connection admin = connect()) {
            section("Server and driver");
            DatabaseMetaData metaData = admin.getMetaData();
            line("Database: %s %s", metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion());
            line("Driver: %s %s", metaData.getDriverName(), metaData.getDriverVersion());
            line("Detected as Db2 for z/OS: %s", LockInspector.isDb2zOS(metaData));
            for (String register : new String[]{
                "CURRENT SERVER", "CURRENT SQLID", "CURRENT SCHEMA", "CURRENT APPLICATION COMPATIBILITY",
                "CURRENT CLIENT_CORR_TOKEN", "CURRENT CLIENT_APPLNAME", "CURRENT CLIENT_ACCTNG",
                "CURRENT CLIENT_WRKSTNNAME", "CURRENT CLIENT_USERID", "CURRENT LOCK TIMEOUT",
                "GETVARIABLE('SYSIBM.VERSION')"}) {
                line("%s = %s", register, scalar(admin, "SELECT " + register + " FROM SYSIBM.SYSDUMMY1"));
            }
            line("JCC correlation token (getDB2Correlator): %s", Db2Correlator.of(admin));

            section("BLOCKING_THREADS('" + database + "') before the probe locks anything");
            long startNanos = System.nanoTime();
            try (Statement statement = admin.createStatement();
                 ResultSet resultSet = statement.executeQuery(
                     "SELECT TYPE, COUNT(*) FROM TABLE(SYSIBMADM.BLOCKING_THREADS('" + database + "')) T " +
                     "GROUP BY TYPE WITH UR")) {
                while (resultSet.next()) {
                    line("TYPE %s: %d rows", resultSet.getString(1), resultSet.getInt(2));
                }
                line("Elapsed: %d ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
            } catch (SQLException e) {
                failure("BLOCKING_THREADS", e);
            }
            printRows(admin,
                "SELECT TYPE, INFO FROM TABLE(SYSIBMADM.BLOCKING_THREADS('" + database + "')) T " +
                "WHERE TYPE IN ('E', 'I', 'D') WITH UR");

            if (createTable) {
                section("Creating " + PROBE_TABLE + " in database " + database);
                try (Statement statement = admin.createStatement()) {
                    statement.executeUpdate(
                        "CREATE TABLE " + PROBE_TABLE + " (ID INTEGER NOT NULL PRIMARY KEY, V INTEGER) IN DATABASE " + database
                    );
                    tableCreated = true;
                    statement.executeUpdate("INSERT INTO " + PROBE_TABLE + " (ID, V) VALUES (1, 0)");
                    table = String.valueOf(scalar(admin, "SELECT CURRENT SCHEMA FROM SYSIBM.SYSDUMMY1")).trim() + "." + PROBE_TABLE;
                    keyColumn = "ID";
                    keyValue = "1";
                    line("Created %s", table);
                } catch (SQLException e) {
                    failure("CREATE TABLE", e);
                }
            }

            if (table != null) {
                contention(admin, database, table, keyColumn, keyValue, column, commands);
            } else {
                section("Lock contention");
                line("Skipped: set -Ddb2zos.table (with keyColumn, keyValue, column) or -Ddb2zos.createTable=true");
            }

            if (tableCreated) {
                try (Statement statement = admin.createStatement()) {
                    statement.executeUpdate("DROP TABLE " + PROBE_TABLE);
                    line("Dropped %s", table);
                } catch (SQLException e) {
                    failure("DROP TABLE", e);
                }
            }
        } catch (SQLException e) {
            failure("Connection", e);
            if (e.getErrorCode() == -4230) {
                line("Hint: -4230 means the JCC type 4 license isn't activated on the server, so the client's " +
                     "db2jcc_license_cisuz.jar is needed on the classpath");
            }
        } finally {
            writeReport();
        }
    }

    private void contention(Connection admin,
                            String database,
                            String table,
                            String keyColumn,
                            String keyValue,
                            String column,
                            boolean commands) throws Exception {
        String update = "UPDATE " + table + " SET " + column + " = " + column + " WHERE " + keyColumn + " = ?";
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Connection holder = connect(); Connection waiter = connect()) {
            section("Transaction A locks one row of " + table);
            holder.setAutoCommit(false);
            String correlator = Db2Correlator.of(holder);
            String uniqueId = Db2Correlator.uniqueId(correlator);
            line("A correlation token: %s (unique id %s, expected LUWID %s)", correlator, uniqueId, Db2Correlator.luwidPattern(correlator));
            line("A CURRENT CLIENT_CORR_TOKEN: %s", scalar(holder, "SELECT CURRENT CLIENT_CORR_TOKEN FROM SYSIBM.SYSDUMMY1"));
            try (PreparedStatement statement = holder.prepareStatement(update)) {
                statement.setString(1, keyValue);
                line("%s -> update count %d", update, statement.executeUpdate());
            }

            section("BLOCKING_THREADS rows of A (LUWID LIKE '%" + uniqueId + "%')");
            printRows(admin,
                "SELECT * FROM TABLE(SYSIBMADM.BLOCKING_THREADS('" + database + "')) T " +
                "WHERE T.LUWID LIKE '%" + uniqueId + "%' WITH UR");
            String user = String.valueOf(scalar(holder, "SELECT USER FROM SYSIBM.SYSDUMMY1")).trim();
            section("LUWIDs of the threads of user " + user + ", to compare with the correlation token if nothing matched");
            Set<String> luwids = new LinkedHashSet<>();
            try (Statement statement = admin.createStatement();
                 ResultSet resultSet = statement.executeQuery(
                     "SELECT DISTINCT LUWID, CORRID, CONNID FROM TABLE(SYSIBMADM.BLOCKING_THREADS('" + database + "')) T " +
                     "WHERE T.USERID = '" + user.replace("'", "''") + "' WITH UR")) {
                while (resultSet.next()) {
                    luwids.add(resultSet.getString(1));
                    line("LUWID=%s CORRID=%s CONNID=%s", resultSet.getString(1), resultSet.getString(2), resultSet.getString(3));
                }
            } catch (SQLException e) {
                failure("BLOCKING_THREADS by user", e);
            }

            section("Db2zOSLockInspector on A");
            try {
                long startNanos = System.nanoTime();
                LockSnapshot snapshot = new Db2zOSLockInspector(database).inspect(holder);
                line("Held locks: %s", snapshot.getHeldLocks());
                line("Session: %s", snapshot.getSession());
                line("Elapsed: %d ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
            } catch (SQLException e) {
                failure("Db2zOSLockInspector", e);
            }

            if (commands) {
                String luwid = luwids.stream()
                    .filter(value -> value != null && uniqueId != null && value.contains(uniqueId))
                    .map(value -> value.contains("=") ? value.substring(0, value.indexOf('=')) : value)
                    .findFirst()
                    .orElse(null);
                if (luwid != null) {
                    command(admin, "-DISPLAY THREAD(*) LUWID(" + luwid.trim() + ") DETAIL");
                } else {
                    line("No LUWID of A was found, so -DISPLAY THREAD is skipped");
                }
            }

            section("Transaction B updates the same row");
            waiter.setAutoCommit(false);
            int lockTimeout = Integer.getInteger("db2zos.lockTimeout", 20);
            try (Statement statement = waiter.createStatement()) {
                statement.execute("SET CURRENT LOCK TIMEOUT = " + lockTimeout);
                line("B CURRENT LOCK TIMEOUT = %d seconds", lockTimeout);
            } catch (SQLException e) {
                failure("SET CURRENT LOCK TIMEOUT (B waits for the IRLMRWT timeout instead)", e);
            }
            line("B correlation token: %s", Db2Correlator.of(waiter));
            long waitStartNanos = System.nanoTime();
            Future<String> blockedUpdate = executor.submit(() -> {
                try (PreparedStatement statement = waiter.prepareStatement(update)) {
                    statement.setString(1, keyValue);
                    return "update count " + statement.executeUpdate();
                } catch (SQLException e) {
                    return "SQLCODE " + e.getErrorCode() + ", SQLSTATE " + e.getSQLState() + ": " + e.getMessage();
                }
            });
            Thread.sleep(3000);
            line("B is %s after 3 s", blockedUpdate.isDone() ? "done" : "still waiting");

            if (commands) {
                String tableSpace = scalar(admin,
                    "SELECT TSNAME FROM SYSIBM.SYSTABLES WHERE CREATOR = '" + schema(table) + "' AND NAME = '" + name(table) + "' WITH UR");
                command(admin, "-DISPLAY DATABASE(" + database + ") SPACENAM(" + String.valueOf(tableSpace).trim() + ") LOCKS");
            }

            if (Boolean.getBoolean("db2zos.waitForTimeout")) {
                line("Waiting for B to time out, at %s; the DSNT376I message should name A as the holder, with the " +
                     "correlation token %s in its THREAD-INFO", LocalDateTime.now(), correlator);
                line("B: %s", blockedUpdate.get(10, TimeUnit.MINUTES));
                holder.rollback();
            } else {
                holder.rollback();
                line("A rolled back");
                line("B: %s", blockedUpdate.get(10, TimeUnit.MINUTES));
            }
            line("B waited %d ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - waitStartNanos));
            waiter.rollback();
            line("B rolled back");
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Run a Db2 command through the ADMIN_COMMAND_DB2 stored procedure, on the autocommit admin connection.
     */
    private void command(Connection connection, String command) {
        section(command);
        try (CallableStatement call = connection.prepareCall("CALL SYSPROC.ADMIN_COMMAND_DB2(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            call.setString(1, command);
            call.setInt(2, command.length());
            call.setNull(3, Types.VARCHAR);
            call.setNull(4, Types.VARCHAR);
            for (int index = 5; index <= 11; index++) {
                call.registerOutParameter(index, Types.INTEGER);
            }
            call.registerOutParameter(12, Types.VARCHAR);
            boolean resultSetReturned = call.execute();
            if (resultSetReturned) {
                try (ResultSet resultSet = call.getResultSet()) {
                    while (resultSet.next()) {
                        line("%s", rtrim(resultSet.getString("TEXT")));
                    }
                }
            }
            line("commands-executed=%s, IFI-return-code=%s, IFI-reason-code=%s, excess-bytes=%s, return-code=%s, message=%s",
                call.getInt(5), call.getInt(6), Integer.toHexString(call.getInt(7)), call.getInt(8), call.getInt(11), call.getString(12));
        } catch (SQLException e) {
            failure("ADMIN_COMMAND_DB2", e);
        }
    }

    private void printRows(Connection connection, String sql) {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            ResultSetMetaData metaData = resultSet.getMetaData();
            int rows = 0;
            while (resultSet.next()) {
                StringBuilder row = new StringBuilder();
                for (int index = 1; index <= metaData.getColumnCount(); index++) {
                    Object value = resultSet.getObject(index);
                    if (value != null && !String.valueOf(value).trim().isEmpty()) {
                        row.append(metaData.getColumnName(index)).append('=').append(String.valueOf(value).trim()).append(' ');
                    }
                }
                line("%s", row);
                rows++;
            }
            line("(%d rows)", rows);
        } catch (SQLException e) {
            failure(sql, e);
        }
    }

    private Connection connect() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", required("db2zos.user"));
        properties.setProperty("password", required("db2zos.password"));
        // A tunnel reaches one address only, so the driver must not follow the data sharing member list
        properties.setProperty("enableSysplexWLB", "false");
        properties.setProperty("retrieveMessagesFromServerOnGetMessage", "true");
        for (Map.Entry<Object, Object> entry : System.getProperties().entrySet()) {
            String name = entry.getKey().toString();
            if (name.startsWith("db2zos.jcc.")) {
                properties.setProperty(name.substring("db2zos.jcc.".length()), entry.getValue().toString());
            }
        }
        return DriverManager.getConnection(System.getProperty("db2zos.url"), properties);
    }

    private String scalar(Connection connection, String sql) {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            return resultSet.next() ? String.valueOf(resultSet.getObject(1)) : null;
        } catch (SQLException e) {
            return "ERROR SQLCODE " + e.getErrorCode() + ", SQLSTATE " + e.getSQLState() + ": " + e.getMessage();
        }
    }

    private static String schema(String table) {
        return table.substring(0, table.indexOf('.')).trim().toUpperCase();
    }

    private static String name(String table) {
        return table.substring(table.indexOf('.') + 1).trim().toUpperCase();
    }

    private static String required(String property) {
        String value = System.getProperty(property);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Set the -D" + property + " system property");
        }
        return value.trim();
    }

    private static String rtrim(String value) {
        return value == null ? "" : value.replaceAll("\\s+$", "");
    }

    private void section(String title) {
        line("");
        line("== %s", title);
    }

    private void failure(String operation, SQLException e) {
        line("%s failed: SQLCODE %d, SQLSTATE %s: %s", operation, e.getErrorCode(), e.getSQLState(), e.getMessage());
    }

    private void line(String format, Object... arguments) {
        String line = String.format(format, arguments);
        report.add(line);
        System.out.println(line);
    }

    private void writeReport() throws IOException {
        Path file = Paths.get("target", "db2zos-probe-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt");
        Files.createDirectories(file.getParent());
        Files.write(file, report, StandardCharsets.UTF_8);
        System.out.println("The probe report is in " + file.toAbsolutePath());
    }
}
