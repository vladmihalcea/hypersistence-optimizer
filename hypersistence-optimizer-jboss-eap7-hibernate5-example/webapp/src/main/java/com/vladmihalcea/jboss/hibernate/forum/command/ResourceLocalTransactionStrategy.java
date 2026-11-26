package com.vladmihalcea.jboss.hibernate.forum.command;

import com.vladmihalcea.jboss.hibernate.forum.persistence.ResourceLocalTransactions;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;

/**
 * <code>ResourceLocalTransactionStrategy</code> runs the commands in Hibernate JDBC (resource-local) transactions:
 * <ul>
 *     <li>{@code REQUIRED}: join the transaction, and the Session, of the enclosing command, or start a new one,</li>
 *     <li>{@code REQUIRES_NEW}: open a new Session with its own transaction and JDBC connection, while the outer
 *     transaction stays open, so the nested transaction commits or rolls back independently,</li>
 *     <li>{@code NOT_SUPPORTED}: run without a Session, so no JDBC connection is held while the command runs.</li>
 * </ul>
 * A read-only transaction uses a read-only Session and a read-only JDBC Connection (see
 * {@link ResourceLocalTransactions}), so PostgreSQL runs a read-only database transaction.
 *
 * @author Vlad Mihalcea
 */
public class ResourceLocalTransactionStrategy implements TransactionStrategy {

    private final SessionFactory sessionFactory;

    public ResourceLocalTransactionStrategy(SessionFactory sessionFactory) {
        this.sessionFactory = sessionFactory;
    }

    @Override
    public String name() {
        return "resource-local";
    }

    @Override
    public void execute(TransactionDefinition definition, CommandContext context, Runnable work) {
        switch (definition.propagation()) {
            case REQUIRED:
                if (context.inTransaction()) {
                    work.run();
                } else {
                    runInNewTransaction(definition, context, work);
                }
                break;
            case REQUIRES_NEW:
                runInNewTransaction(definition, context, work);
                break;
            case NOT_SUPPORTED:
                context.withScope(TransactionScope.none(), work);
                break;
            default:
                throw new IllegalArgumentException("Unsupported propagation: " + definition.propagation());
        }
    }

    private void runInNewTransaction(TransactionDefinition definition, CommandContext context, Runnable work) {
        Session session = ResourceLocalTransactions.openSession(sessionFactory, definition.readOnly());
        try {
            Transaction transaction = ResourceLocalTransactions.beginTransaction(session, definition.readOnly());
            try {
                context.withScope(TransactionScope.of(() -> session, definition.readOnly()), work);
                transaction.commit();
            } catch (RuntimeException e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
        } finally {
            session.close();
        }
    }
}
