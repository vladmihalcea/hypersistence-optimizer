package com.vladmihalcea.jboss.hibernate.forum.command;

import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;
import org.hibernate.FlushMode;
import org.hibernate.Session;

import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;

/**
 * <code>JtaCommandExecutor</code> lets the EJB container demarcate the JTA transaction of a command: each method
 * declares the transaction attribute matching a {@link Propagation}. It must be called through its EJB view (e.g., an
 * {@code @EJB} reference), since a call from the same bean instance bypasses the container interceptors.
 * <p>
 * The commands get the Hibernate Session of the transaction-scoped EntityManager of the {@code forum-xa} persistence
 * unit, which the container binds to the current JTA transaction. A read-only JTA transaction is read-only at the
 * Session level ({@code FlushMode.MANUAL}, read-only entities), since the container enlists the XA connection.
 *
 * @author Vlad Mihalcea
 * @see JtaTransactionStrategy
 */
@Stateless
public class JtaCommandExecutor {

    @PersistenceContext(unitName = PersistenceUnits.XA)
    private EntityManager entityManager;

    @TransactionAttribute(TransactionAttributeType.REQUIRED)
    public void required(CommandContext context, boolean readOnly, Runnable work) {
        context.withScope(scope(readOnly), work);
    }

    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public void requiresNew(CommandContext context, boolean readOnly, Runnable work) {
        context.withScope(scope(readOnly), work);
    }

    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public void notSupported(CommandContext context, Runnable work) {
        context.withScope(TransactionScope.none(), work);
    }

    /**
     * The Session is resolved lazily, inside the JTA transaction, so the transaction-scoped EntityManager returns the
     * persistence context of the transaction the command runs in.
     */
    private TransactionScope scope(boolean readOnly) {
        return TransactionScope.of(() -> {
            Session session = entityManager.unwrap(Session.class);
            if (readOnly) {
                session.setDefaultReadOnly(true);
                session.setHibernateFlushMode(FlushMode.MANUAL);
            }
            return session;
        }, readOnly);
    }
}
