package com.vladmihalcea.jboss.hibernate.monitor.lock;

/**
 * <code>BlockedSession</code> describes a database session that waits for a lock of the inspected transaction, either
 * directly, or behind another session that waits for it (e.g., on PostgreSQL, the second session that wants to update
 * the same row waits for the first one, which waits for the transaction holding the row lock).
 *
 * @author Vlad Mihalcea
 */
public final class BlockedSession {

    private final String sessionId;
    private final String blockerSessionId;
    private final String application;
    private final String user;
    private final long waitMillis;
    private final String lockMode;
    private final String lockObject;
    private final String statement;

    /**
     * @param sessionId        the blocked session (e.g., {@code pid 4242}, or {@code application handle 58})
     * @param blockerSessionId the session the blocked one waits behind, or {@code null} if it waits for the
     *                         inspected transaction directly
     * @param application      the application name of the blocked session
     * @param user             the database user of the blocked session
     * @param waitMillis       how long the session has been waiting
     * @param lockMode         the requested lock mode
     * @param lockObject       the object the session waits for
     * @param statement        the statement of the blocked session
     */
    public BlockedSession(String sessionId,
                          String blockerSessionId,
                          String application,
                          String user,
                          long waitMillis,
                          String lockMode,
                          String lockObject,
                          String statement) {
        this.sessionId = sessionId;
        this.blockerSessionId = blockerSessionId;
        this.application = application;
        this.user = user;
        this.waitMillis = waitMillis;
        this.lockMode = lockMode;
        this.lockObject = lockObject;
        this.statement = statement;
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getBlockerSessionId() {
        return blockerSessionId;
    }

    public String getApplication() {
        return application;
    }

    public String getUser() {
        return user;
    }

    public long getWaitMillis() {
        return waitMillis;
    }

    public String getLockMode() {
        return lockMode;
    }

    public String getLockObject() {
        return lockObject;
    }

    public String getStatement() {
        return statement;
    }

    /**
     * The identity of the lock wait, without the wait time, which grows on every inspection.
     */
    String key() {
        return sessionId + '\u0000' + lockMode + '\u0000' + lockObject;
    }

    /**
     * Describe the lock wait, e.g.: {@code pid 4242 (application=forum, user=postgres) has been waiting for 1520 ms
     * for ShareLock on row post (0,1) of transaction 1234: update post set title=$1 where id=$2}.
     */
    @Override
    public String toString() {
        StringBuilder description = new StringBuilder(sessionId)
            .append(" (application=").append(application)
            .append(", user=").append(user)
            .append(") has been waiting for ").append(waitMillis).append(" ms");
        if (blockerSessionId != null) {
            description.append(", behind ").append(blockerSessionId).append(',');
        }
        description.append(" for ").append(lockMode).append(" on ").append(lockObject);
        if (statement != null && !statement.isEmpty()) {
            description.append(": ").append(statement);
        }
        return description.toString();
    }
}
