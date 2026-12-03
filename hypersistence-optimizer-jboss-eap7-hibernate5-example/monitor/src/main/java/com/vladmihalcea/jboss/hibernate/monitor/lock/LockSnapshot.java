package com.vladmihalcea.jboss.hibernate.monitor.lock;

import java.util.Collections;
import java.util.List;

/**
 * <code>LockSnapshot</code> holds what a {@link LockInspector} found at a given moment: the locks the transaction
 * holds, and the sessions waiting for them.
 *
 * @author Vlad Mihalcea
 */
public final class LockSnapshot {

    private final List<HeldLock> heldLocks;
    private final List<BlockedSession> blockedSessions;
    private final String session;

    public LockSnapshot(List<HeldLock> heldLocks, List<BlockedSession> blockedSessions) {
        this(heldLocks, blockedSessions, null);
    }

    /**
     * @param heldLocks       the locks the transaction holds
     * @param blockedSessions the sessions waiting for them
     * @param session         the database session of the transaction, if the database tools refer to it in a way
     *                        that's worth logging (e.g., the correlation token that Db2 for z/OS shows in its lock
     *                        timeout and deadlock messages), or {@code null}
     */
    public LockSnapshot(List<HeldLock> heldLocks, List<BlockedSession> blockedSessions, String session) {
        this.heldLocks = Collections.unmodifiableList(heldLocks);
        this.blockedSessions = Collections.unmodifiableList(blockedSessions);
        this.session = session;
    }

    public List<HeldLock> getHeldLocks() {
        return heldLocks;
    }

    public List<BlockedSession> getBlockedSessions() {
        return blockedSessions;
    }

    public String getSession() {
        return session;
    }
}
