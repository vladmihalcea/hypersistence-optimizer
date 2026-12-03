package com.vladmihalcea.jboss.hibernate.monitor.lock;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests how the lock inspections of a transaction are combined, without a database.
 *
 * @author Vlad Mihalcea
 */
public class TransactionLocksTest {

    @Test
    public void testAcquiredLocksAreTheDifferenceFromThePreviousInspection() {
        TransactionLocks locks = new TransactionLocks();
        assertFalse(locks.isInspected());

        List<HeldLock> acquired = locks.acquired(snapshot(
            new HeldLock("table", "APP.POST", "IX", 1),
            new HeldLock(HeldLock.ROW, "APP.POST", "X", 1)
        ));
        assertEquals("[IX on table APP.POST, X on 1 row of APP.POST]", acquired.toString());

        acquired = locks.acquired(snapshot(
            new HeldLock("table", "APP.POST", "IX", 1),
            new HeldLock(HeldLock.ROW, "APP.POST", "X", 3),
            new HeldLock("table", "APP.POST_COMMENT", "IS", 1)
        ));
        assertEquals("[X on 2 rows of APP.POST, IS on table APP.POST_COMMENT]", acquired.toString());

        assertTrue(locks.acquired(snapshot(new HeldLock("table", "APP.POST", "IX", 1))).isEmpty());
        assertTrue(locks.isInspected());
        assertEquals("[IX on table APP.POST]", locks.getHeldLocks().toString());
    }

    @Test
    public void testBlockedSessionIsReportedOnceWithTheLongestWait() {
        TransactionLocks locks = new TransactionLocks();

        BlockedSession firstSeen = blockedSession(120);
        assertEquals(Collections.singletonList(firstSeen), locks.blocked(snapshot(firstSeen)));
        assertTrue(locks.blocked(snapshot(blockedSession(480))).isEmpty());

        assertEquals(1, locks.getBlockedSessions().size());
        BlockedSession reported = locks.getBlockedSessions().iterator().next();
        assertEquals(480, reported.getWaitMillis());
        assertEquals(
            "pid 4242 (application=forum, user=postgres) has been waiting for 480 ms, behind pid 4241, " +
            "for ShareLock on row post (0,1) of transaction 1234: update post set title=$1 where id=$2",
            reported.toString()
        );
    }

    @Test
    public void testUnsupportedDatabase() throws SQLException {
        try (Connection connection = DriverManager.getConnection("jdbc:hsqldb:mem:locks", "sa", "")) {
            assertNull(LockInspector.of(connection));
        }
    }

    @Test
    public void testBlockedSessionStatementIsOnOneLine() {
        assertEquals("update post set title=? where id=?", LockInspector.statement("update post\n   set title=?\n where id=?  "));
        assertNull(LockInspector.statement(null));
    }

    private static LockSnapshot snapshot(HeldLock... heldLocks) {
        return new LockSnapshot(Arrays.asList(heldLocks), Collections.<BlockedSession>emptyList());
    }

    private static LockSnapshot snapshot(BlockedSession... blockedSessions) {
        return new LockSnapshot(Collections.<HeldLock>emptyList(), Arrays.asList(blockedSessions));
    }

    private static BlockedSession blockedSession(long waitMillis) {
        return new BlockedSession(
            "pid 4242",
            "pid 4241",
            "forum",
            "postgres",
            waitMillis,
            "ShareLock",
            "row post (0,1) of transaction 1234",
            "update post set title=$1 where id=$2"
        );
    }
}
