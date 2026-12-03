package com.vladmihalcea.jboss.hibernate.monitor.lock;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * <code>TransactionLocks</code> accumulates the lock inspections of a transaction, so that:
 * <ul>
 *     <li>the locks a statement acquired are the difference between the inspection that follows it and the
 *     previous one,</li>
 *     <li>a blocked session is reported once, when it's first seen, and again in the lock report at the end of the
 *     transaction, with the longest wait time observed.</li>
 * </ul>
 * A transaction runs on a single thread, so this class is not thread-safe on purpose.
 *
 * @author Vlad Mihalcea
 */
public final class TransactionLocks {

    private Map<String, HeldLock> heldLocks = Collections.emptyMap();

    private final Map<String, BlockedSession> blockedSessions = new LinkedHashMap<>();

    private int inspectionCount;

    private boolean disabled;

    private String session;

    /**
     * Record a new inspection of the transaction locks.
     *
     * @param snapshot the inspected locks
     * @return the locks acquired since the previous inspection, including the new locks of a mode that the
     * transaction already held (e.g., one more row lock of a table)
     */
    List<HeldLock> acquired(LockSnapshot snapshot) {
        inspectionCount++;
        if (snapshot.getSession() != null) {
            session = snapshot.getSession();
        }
        Map<String, HeldLock> currentLocks = new LinkedHashMap<>();
        List<HeldLock> acquiredLocks = new ArrayList<>();
        for (HeldLock lock : snapshot.getHeldLocks()) {
            currentLocks.put(lock.key(), lock);
            HeldLock previousLock = heldLocks.get(lock.key());
            int previousCount = previousLock != null ? previousLock.getCount() : 0;
            if (lock.getCount() > previousCount) {
                acquiredLocks.add(lock.withCount(lock.getCount() - previousCount));
            }
        }
        heldLocks = currentLocks;
        return acquiredLocks;
    }

    /**
     * Record the sessions waiting for the transaction locks.
     *
     * @param snapshot the inspected locks
     * @return the sessions that were not blocked at the previous inspection
     */
    List<BlockedSession> blocked(LockSnapshot snapshot) {
        List<BlockedSession> newlyBlockedSessions = new ArrayList<>();
        for (BlockedSession session : snapshot.getBlockedSessions()) {
            BlockedSession previousSession = blockedSessions.put(session.key(), session);
            if (previousSession == null) {
                newlyBlockedSessions.add(session);
            } else if (previousSession.getWaitMillis() > session.getWaitMillis()) {
                // The session got the lock and is waiting again, so we keep the longest wait
                blockedSessions.put(session.key(), previousSession);
            }
        }
        return newlyBlockedSessions;
    }

    /**
     * Stop inspecting the locks of this transaction, e.g., after an inspection failed.
     */
    void disable() {
        disabled = true;
    }

    boolean isDisabled() {
        return disabled;
    }

    /**
     * @return whether the locks were inspected at least once
     */
    public boolean isInspected() {
        return inspectionCount > 0;
    }

    /**
     * @return the database session of the transaction, if the inspector reports it, or {@code null}
     */
    public String getSession() {
        return session;
    }

    /**
     * @return the locks the transaction held at the last inspection
     */
    public Collection<HeldLock> getHeldLocks() {
        return Collections.unmodifiableCollection(heldLocks.values());
    }

    /**
     * @return every session that waited for the transaction locks
     */
    public Collection<BlockedSession> getBlockedSessions() {
        return Collections.unmodifiableCollection(blockedSessions.values());
    }
}
