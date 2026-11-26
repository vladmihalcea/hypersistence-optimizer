package com.vladmihalcea.jboss.hibernate.forum.command;

/**
 * The transaction a {@link Command} runs in.
 * <p>
 * A read-only transaction uses a read-only Session ({@code FlushMode.MANUAL}, read-only entities), and, for the
 * resource-local transactions, a read-only JDBC Connection, which PostgreSQL runs in a read-only transaction. The
 * read-only flag only applies when the command starts the transaction, not when it joins an existing one.
 *
 * @author Vlad Mihalcea
 */
public final class TransactionDefinition {

    public static final TransactionDefinition READ_ONLY = new TransactionDefinition(Propagation.REQUIRED, true);

    public static final TransactionDefinition READ_WRITE = new TransactionDefinition(Propagation.REQUIRED, false);

    public static final TransactionDefinition REQUIRES_NEW = new TransactionDefinition(Propagation.REQUIRES_NEW, false);

    public static final TransactionDefinition NONE = new TransactionDefinition(Propagation.NOT_SUPPORTED, false);

    private final Propagation propagation;

    private final boolean readOnly;

    /**
     * @param propagation how the command relates to the current transaction
     * @param readOnly    whether the transaction is read-only
     */
    public TransactionDefinition(Propagation propagation, boolean readOnly) {
        this.propagation = propagation;
        this.readOnly = readOnly;
    }

    public Propagation propagation() {
        return propagation;
    }

    public boolean readOnly() {
        return readOnly;
    }

    @Override
    public String toString() {
        if (propagation == Propagation.NOT_SUPPORTED) {
            return "NOT_SUPPORTED";
        }
        return propagation + (readOnly ? " read-only" : " read-write");
    }
}
