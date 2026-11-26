package com.vladmihalcea.jboss.hibernate.monitor.optimizer;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.metric.Metrics;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import io.hypersistence.optimizer.core.event.Event;
import io.hypersistence.optimizer.core.event.EventHandler;
import io.hypersistence.optimizer.core.event.LogEventHandler;
import org.slf4j.MDC;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * <code>TransactionEventHandler</code> links the Hypersistence Optimizer events to the Hibernate transactions
 * observed by the monitor. It decorates the Optimizer {@link LogEventHandler}, so:
 * <ul>
 *     <li>the events triggered while a transaction is running (e.g., pagination without ORDER BY, secondary
 *     queries fetching entities lazily) are added to the transaction summary, and the Optimizer log line carries
 *     the {@code txId} MDC entry, as it's written by the thread running the transaction,</li>
 *     <li>the events the Optimizer reports after the Session is closed (e.g., the N+1 query issue, redundant
 *     flushes, Session timeouts) are logged with the {@code txId} of the last transaction of that Session,</li>
 *     <li>the events are counted by priority as Dropwizard gauges ({@code hypersistenceOptimizer.MAJOR}, ...).</li>
 * </ul>
 * It replaces the default Optimizer handler, since it delegates to it:
 * <pre>
 * new HypersistenceOptimizer(
 *     new HibernateConfig(sessionFactory)
 *         .setEventHandler(new TransactionEventHandler(monitor))
 * );
 * </pre>
 *
 * @author Vlad Mihalcea
 */
public class TransactionEventHandler implements EventHandler {

    public static final String METRIC_PREFIX = "hypersistenceOptimizer.";

    private final HibernateMonitor monitor;

    private final EventHandler delegate;

    private final AtomicLong eventCount = new AtomicLong();

    private final Map<Event.Priority, AtomicLong> eventCountByPriority = new EnumMap<>(Event.Priority.class);

    public TransactionEventHandler(HibernateMonitor monitor) {
        this(monitor, LogEventHandler.INSTANCE);
    }

    public TransactionEventHandler(HibernateMonitor monitor, EventHandler delegate) {
        this.monitor = monitor;
        this.delegate = delegate;
        Metrics metrics = monitor.getMetrics();
        metrics.gauge(METRIC_PREFIX + "eventCount", eventCount::get);
        for (Event.Priority priority : Event.Priority.values()) {
            AtomicLong priorityCount = new AtomicLong();
            eventCountByPriority.put(priority, priorityCount);
            metrics.gauge(METRIC_PREFIX + priority.name(), priorityCount::get);
        }
    }

    @Override
    public void handle(Event event) {
        eventCount.incrementAndGet();
        AtomicLong priorityCount = eventCountByPriority.get(event.getPriority());
        if (priorityCount != null) {
            priorityCount.incrementAndGet();
        }

        TransactionContext context = TransactionContext.current();
        if (context != null) {
            context.optimizerEvent(event.getClass().getSimpleName());
            delegate.handle(event);
            return;
        }

        TransactionContext closedSessionContext = TransactionContext.closedSession(monitor);
        if (closedSessionContext == null) {
            delegate.handle(event);
            return;
        }
        String previousTransactionId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
        String previousDatabaseTransactionId = MDC.get(TransactionContext.MDC_DATABASE_TRANSACTION_ID);
        try {
            MDC.put(TransactionContext.MDC_TRANSACTION_ID, closedSessionContext.getId());
            if (closedSessionContext.hasDatabaseTransactionId()) {
                MDC.put(TransactionContext.MDC_DATABASE_TRANSACTION_ID, closedSessionContext.getDatabaseTransactionId());
            }
            delegate.handle(event);
        } finally {
            restore(TransactionContext.MDC_TRANSACTION_ID, previousTransactionId);
            restore(TransactionContext.MDC_DATABASE_TRANSACTION_ID, previousDatabaseTransactionId);
        }
    }

    private static void restore(String key, String value) {
        if (value != null) {
            MDC.put(key, value);
        } else {
            MDC.remove(key);
        }
    }
}
