package com.vladmihalcea.jboss.hibernate.forum.persistence;

import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * <code>ResourceLocalTransactions</code> runs Hibernate resource-local (JDBC) transactions, which Hibernate 5.3 has
 * no {@code SessionFactory.inTransaction} or {@code withOptions().readOnly(true)} methods for.
 * <p>
 * A read-only transaction is read-only at two levels:
 * <ul>
 *     <li>the Session: the entities are loaded read-only (no loaded state copy, no dirty checking), and the flush
 *     mode is {@link FlushMode#MANUAL},</li>
 *     <li>the database: the JDBC Connection is set read-only right after the transaction begins, before any
 *     statement runs, so PostgreSQL runs a {@code READ ONLY} transaction.</li>
 * </ul>
 * The read-only flag is not reset by the application: Hibernate 5.3 releases the Connection before it calls the
 * transaction synchronizations, so resetting it there would borrow another Connection. The JBoss pool (IronJacamar)
 * restores the read-only flag of a pooled Connection when it hands it out again.
 *
 * @author Vlad Mihalcea
 */
public final class ResourceLocalTransactions {

    private ResourceLocalTransactions() {
    }

    public static <T> T fromTransaction(SessionFactory sessionFactory, Function<Session, T> function) {
        return execute(sessionFactory, false, function);
    }

    public static void inTransaction(SessionFactory sessionFactory, Consumer<Session> consumer) {
        execute(sessionFactory, false, session -> {
            consumer.accept(session);
            return null;
        });
    }

    public static <T> T fromReadOnlyTransaction(SessionFactory sessionFactory, Function<Session, T> function) {
        return execute(sessionFactory, true, function);
    }

    private static <T> T execute(SessionFactory sessionFactory, boolean readOnly, Function<Session, T> function) {
        Session session = openSession(sessionFactory, readOnly);
        try {
            Transaction transaction = beginTransaction(session, readOnly);
            try {
                T result = function.apply(session);
                transaction.commit();
                return result;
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

    /**
     * Open a Session, read-only and with the {@link FlushMode#MANUAL} flush mode if requested.
     *
     * @param sessionFactory the resource-local SessionFactory
     * @param readOnly       whether the Session is read-only
     * @return Session
     */
    public static Session openSession(SessionFactory sessionFactory, boolean readOnly) {
        Session session = sessionFactory.openSession();
        if (readOnly) {
            session.setDefaultReadOnly(true);
            session.setHibernateFlushMode(FlushMode.MANUAL);
        }
        return session;
    }

    /**
     * Begin a transaction, read-only at the database level too if requested.
     *
     * @param session  Session
     * @param readOnly whether the database transaction is read-only
     * @return the Hibernate transaction
     */
    public static Transaction beginTransaction(Session session, boolean readOnly) {
        Transaction transaction = session.beginTransaction();
        if (readOnly) {
            session.doWork(connection -> connection.setReadOnly(true));
        }
        return transaction;
    }
}
