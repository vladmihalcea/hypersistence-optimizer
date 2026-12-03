package com.vladmihalcea.jboss.hibernate.monitor.lock;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.vladmihalcea.jboss.hibernate.monitor.AbstractMonitorTest;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorSettings;
import com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Post;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.SessionMonitor;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the JDBC update counts and the lock inspection ({@code hibernate.monitor.locks.inspect}) on PostgreSQL,
 * and on Db2 with {@code -Dmonitor.database=db2}.
 *
 * @author Vlad Mihalcea
 */
public class LockMonitorTest extends AbstractMonitorTest {

    @Override
    protected void additionalSettings(Map<String, Object> settings) {
        settings.put(MonitorSettings.LOCKS_INSPECT, true);
    }

    @Test
    public void testUpdateCountIsLogged() {
        doInJPA(entityManager -> {
            for (int i = 1; i <= 3; i++) {
                entityManager.persist(new Post().setTitle("Post " + i));
            }
        });
        assertTrue(
            sqlLines().stream().anyMatch(line -> line.contains("UpdateCount:[") && line.contains("insert into post ")),
            "The batch update counts are missing"
        );
        logs.clear();

        int updateCount = doInJPA(entityManager -> {
            return entityManager.createQuery("update Post set title = :title")
                .setParameter("title", "High-Performance Java Persistence")
                .executeUpdate();
        });
        assertEquals(3, updateCount);

        assertTrue(
            sqlLines().stream().anyMatch(line -> line.contains("UpdateCount:3,") && line.contains("update post set title=")),
            String.join("\n", sqlLines())
        );
        String summary = summary();
        assertTrue(summary.contains("updatedRows=3"), summary);
    }

    @Test
    public void testLocksAcquiredByStatements() {
        Long postId = createPost("High-Performance Java Persistence");
        logs.clear();

        doInJPA(entityManager -> {
            entityManager.find(Post.class, postId).setTitle("High-Performance Java Persistence, 2nd edition");
        });

        List<String> acquiredLocks = lockLines(Level.DEBUG, "acquired the locks");
        String updateLocks = acquiredLocks.stream()
            .filter(line -> line.startsWith("Statement [update post set title="))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No locks acquired by the UPDATE: " + acquiredLocks));
        String report = lockLines(Level.INFO, "held the locks").stream()
            .findFirst()
            .orElseThrow(() -> new AssertionError("No lock report"));

        switch (database) {
            case POSTGRESQL:
                // The row lock is stored in the row, so PostgreSQL shows the table lock and the transaction id
                assertTrue(updateLocks.contains("RowExclusiveLock on table post"), updateLocks);
                assertTrue(updateLocks.contains("ExclusiveLock on transaction "), updateLocks);
                assertTrue(report.contains("AccessShareLock on table post"), report);
                assertTrue(report.contains("RowExclusiveLock on table post"), report);
                break;
            case DB2:
                assertTrue(updateLocks.contains("X on 1 row of DB2INST1.POST"), updateLocks);
                assertTrue(report.contains("IX on table DB2INST1.POST"), report);
                assertTrue(report.contains("X on 1 row of DB2INST1.POST"), report);
                break;
        }
        // The inspection queries bypass datasource-proxy
        assertTrue(sqlLines().stream().noneMatch(line -> line.contains("pg_locks") || line.contains("MON_GET_LOCKS")));
    }

    @Test
    public void testBlockedSessionsAreReported() throws Exception {
        Long postId = createPost("High-Performance Java Persistence");
        logs.clear();

        ExecutorService executorService = Executors.newSingleThreadExecutor();
        AtomicReference<Future<Integer>> blockedUpdate = new AtomicReference<>();
        try {
            doInJPA(entityManager -> {
                entityManager.find(Post.class, postId).setTitle("High-Performance Java Persistence, 2nd edition");
                entityManager.flush();

                blockedUpdate.set(executorService.submit(() -> doInJPA(otherEntityManager -> {
                    return otherEntityManager.createQuery("update Post set title = :title where id = :id")
                        .setParameter("title", "Blocked update")
                        .setParameter("id", postId)
                        .executeUpdate();
                })));
                awaitLockWait();

                // The inspection after this statement finds the blocked session, and the one before commit too
                entityManager.createQuery("select count(p) from Post p").getSingleResult();
            });
            assertEquals(1, blockedUpdate.get().get(10, TimeUnit.SECONDS));
        } finally {
            executorService.shutdownNow();
        }

        List<String> blockedSessions = lockLines(Level.WARN, " blocks ");
        assertEquals(1, blockedSessions.size(), String.join("\n", blockedSessions));
        String blockedSession = blockedSessions.get(0);
        String report = lockLines(Level.WARN, "and blocked 1 session").stream()
            .findFirst()
            .orElseThrow(() -> new AssertionError("No lock report with the blocked session"));
        switch (database) {
            case POSTGRESQL:
                assertTrue(blockedSession.contains(" blocks pid "), blockedSession);
                assertTrue(blockedSession.contains("for ShareLock on row post ("), blockedSession);
                assertTrue(blockedSession.contains("update post set title=$1 where id=$2"), blockedSession);
                break;
            case DB2:
                assertTrue(blockedSession.contains(" blocks application handle "), blockedSession);
                assertTrue(blockedSession.contains(" on row DB2INST1.POST, held in X"), blockedSession);
                assertTrue(blockedSession.contains("update post set title=? where id=?"), blockedSession);
                break;
        }
        assertTrue(report.contains("update post set title="), report);
        String summary = logs.events(SessionMonitor.class.getName()).stream()
            .map(ILoggingEvent::getFormattedMessage)
            .filter(message -> message.contains("blockedSessions="))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No summary with the blocked sessions"));
        assertTrue(summary.contains("blockedSessions=1"), summary);
    }

    @Test
    public void testFailedInspectionDoesNotAbortThePostgreSQLTransaction() throws SQLException {
        assumeTrue(database == Database.POSTGRESQL, "Only a PostgreSQL transaction is aborted by a failed statement");

        try (Connection connection = database.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                "insert into post (id, title, version) values (?, ?, 0)")) {
                statement.setLong(1, 1000);
                statement.setString(2, "High-Performance Java Persistence");
                assertEquals(1, statement.executeUpdate());
            }

            PostgreSQLLockInspector failingInspector = new PostgreSQLLockInspector("SELECT 1 / 0", "SELECT 1");
            assertThrows(SQLException.class, () -> failingInspector.inspect(connection));

            // The transaction is not aborted, so the next inspection and statements succeed
            LockSnapshot snapshot = new PostgreSQLLockInspector(18).inspect(connection);
            assertTrue(snapshot.getHeldLocks().stream().anyMatch(lock -> "post".equals(lock.getObject())));
            try (PreparedStatement statement = connection.prepareStatement(
                "insert into post (id, title, version) values (?, ?, 0)")) {
                statement.setLong(1, 1001);
                statement.setString(2, "High-Performance Java Persistence, 2nd edition");
                assertEquals(1, statement.executeUpdate());
            }
            connection.commit();
        }

        try (Connection connection = database.dataSource().getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("select count(*) from post where id in (1000, 1001)")) {
            assertTrue(resultSet.next());
            assertEquals(2, resultSet.getInt(1));
        }
    }

    private Long createPost(String title) {
        return doInJPA(entityManager -> {
            Post post = new Post().setTitle(title);
            entityManager.persist(post);
            return post.getId();
        });
    }

    /**
     * Wait, on a connection of its own, until a session waits for a lock.
     */
    private void awaitLockWait() {
        String lockWaitQuery = database == Database.POSTGRESQL
            ? "select count(*) from pg_locks where not granted"
            : "select count(*) from SYSIBMADM.MON_LOCKWAITS";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try (Connection connection = database.dataSource().getConnection();
             Statement statement = connection.createStatement()) {
            while (System.nanoTime() < deadline) {
                try (ResultSet resultSet = statement.executeQuery(lockWaitQuery)) {
                    if (resultSet.next() && resultSet.getInt(1) > 0) {
                        return;
                    }
                }
                Thread.sleep(50);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        throw new AssertionError("No session started waiting for a lock");
    }

    private List<String> sqlLines() {
        return logs.events(MonitoringConnectionProvider.SQL_LOGGER).stream()
            .map(ILoggingEvent::getFormattedMessage)
            .collect(Collectors.toList());
    }

    private List<String> lockLines(Level level, String fragment) {
        return logs.events(LockMonitor.class, fragment).stream()
            .filter(event -> event.getLevel() == level)
            .map(ILoggingEvent::getFormattedMessage)
            .collect(Collectors.toList());
    }

    private String summary() {
        return logs.events(SessionMonitor.class.getName()).stream()
            .map(ILoggingEvent::getFormattedMessage)
            .filter(message -> message.contains(" committed after "))
            .reduce((first, second) -> second)
            .orElseThrow(() -> new AssertionError("No transaction summary"));
    }
}
