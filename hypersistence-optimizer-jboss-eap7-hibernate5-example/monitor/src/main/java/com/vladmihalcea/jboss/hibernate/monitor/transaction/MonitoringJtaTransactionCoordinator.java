package com.vladmihalcea.jboss.hibernate.monitor.transaction;

import org.hibernate.engine.transaction.jta.platform.spi.JtaPlatform;
import org.hibernate.resource.transaction.backend.jta.internal.JtaTransactionCoordinatorImpl;
import org.hibernate.resource.transaction.spi.TransactionCoordinatorBuilder;
import org.hibernate.resource.transaction.spi.TransactionCoordinatorOwner;

/**
 * <code>MonitoringJtaTransactionCoordinator</code> reports when a Session joins a JTA transaction.
 * <p>
 * Hibernate never calls {@code TransactionObserver.afterBegin()} for JTA transactions, since it doesn't start them:
 * the container does (e.g., the EJB {@code REQUIRED} transaction attribute), and the Session only joins them when
 * it's used, through {@link #pulse()}, or explicitly, through {@link #explicitJoin()}.
 * <p>
 * It extends the Hibernate implementation instead of decorating it, because Hibernate checks for
 * {@link JtaTransactionCoordinatorImpl} to process the completions delayed to the Session thread (e.g., after a
 * transaction timeout handled by the transaction reaper thread).
 *
 * @author Vlad Mihalcea
 */
public class MonitoringJtaTransactionCoordinator extends JtaTransactionCoordinatorImpl {

    /**
     * Notified every time the Session is found joined to a JTA transaction, so it must be idempotent.
     */
    public interface JoinListener {
        void joined();
    }

    private volatile JoinListener joinListener;

    /**
     * Uses the same settings as the Hibernate {@code JtaTransactionCoordinatorBuilderImpl}, whose (package-private)
     * constructor resolves the user transaction preference and the thread tracking flags from the SessionFactory
     * options.
     */
    public MonitoringJtaTransactionCoordinator(TransactionCoordinatorBuilder transactionCoordinatorBuilder,
                                               TransactionCoordinatorOwner owner,
                                               boolean autoJoinTransactions,
                                               JtaPlatform jtaPlatform) {
        super(
            transactionCoordinatorBuilder,
            owner,
            autoJoinTransactions,
            jtaPlatform,
            owner.getJdbcSessionOwner().getJdbcSessionContext().getSessionFactory().getSessionFactoryOptions()
                .isPreferUserTransaction(),
            owner.getJdbcSessionOwner().getJdbcSessionContext().getSessionFactory().getSessionFactoryOptions()
                .isJtaTrackByThread()
        );
    }

    /**
     * The listener is set after the Session is constructed, since the super constructor already pulses, and the
     * Session object is not fully initialized at that point. The first pulse after that reports the join.
     *
     * @param joinListener join listener
     */
    void setJoinListener(JoinListener joinListener) {
        this.joinListener = joinListener;
    }

    @Override
    public void pulse() {
        super.pulse();
        notifyIfJoined();
    }

    @Override
    public void explicitJoin() {
        super.explicitJoin();
        notifyIfJoined();
    }

    private void notifyIfJoined() {
        JoinListener listener = joinListener;
        if (listener != null && isJoined()) {
            listener.joined();
        }
    }
}
