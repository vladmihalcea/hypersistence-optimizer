package com.vladmihalcea.jboss.hibernate.forum.command;

import org.hibernate.Session;

import java.util.function.Supplier;

/**
 * <code>TransactionScope</code> is the transaction a command runs in, as seen by the command: whether there is a
 * transaction at all, whether it's read-only, and its Session, which is created lazily.
 *
 * @author Vlad Mihalcea
 */
public final class TransactionScope {

    private static final TransactionScope NONE = new TransactionScope(false, false, null);

    private final boolean transactional;

    private final boolean readOnly;

    private final Supplier<Session> sessionSupplier;

    private Session session;

    private TransactionScope(boolean transactional, boolean readOnly, Supplier<Session> sessionSupplier) {
        this.transactional = transactional;
        this.readOnly = readOnly;
        this.sessionSupplier = sessionSupplier;
    }

    /**
     * @return a scope without transaction
     */
    public static TransactionScope none() {
        return NONE;
    }

    /**
     * @param sessionSupplier supplies the Session of the transaction
     * @param readOnly        whether the transaction is read-only
     * @return a transactional scope
     */
    public static TransactionScope of(Supplier<Session> sessionSupplier, boolean readOnly) {
        return new TransactionScope(true, readOnly, sessionSupplier);
    }

    public boolean isTransactional() {
        return transactional;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    Session session() {
        if (session == null) {
            session = sessionSupplier.get();
        }
        return session;
    }
}
