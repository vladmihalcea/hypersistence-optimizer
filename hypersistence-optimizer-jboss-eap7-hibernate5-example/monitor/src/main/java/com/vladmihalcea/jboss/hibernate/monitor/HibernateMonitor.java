package com.vladmihalcea.jboss.hibernate.monitor;

import com.vladmihalcea.jboss.hibernate.monitor.lock.LockMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.metric.Histogram;
import com.vladmihalcea.jboss.hibernate.monitor.metric.Metrics;
import com.vladmihalcea.jboss.hibernate.monitor.metric.Timer;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import org.hibernate.service.Service;
import org.hibernate.service.spi.Configurable;
import org.hibernate.service.spi.Startable;
import org.hibernate.service.spi.Stoppable;
import org.hibernate.stat.Statistics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * <code>HibernateMonitor</code> is a Hibernate {@link Service} that owns the Dropwizard metrics of a
 * {@code SessionFactory}. It's registered automatically in the {@code StandardServiceRegistry} by the
 * {@link HibernateMonitorServiceContributor}, so every monitoring component (the
 * {@link com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider}, the
 * {@link com.vladmihalcea.jboss.hibernate.monitor.transaction.MonitoringTransactionCoordinatorBuilder} and the
 * {@link com.vladmihalcea.jboss.hibernate.monitor.statistics.TransactionStatistics}) shares the same instance.
 * <p>
 * Hibernate starts the metric reporters when the service is initialized and stops them when the service registry
 * is destroyed, which happens when the {@code SessionFactory} is closed.
 * <p>
 * The metric names mirror the FlexyPool ones.
 *
 * @author Vlad Mihalcea
 */
public class HibernateMonitor implements Service, Configurable, Startable, Stoppable {

    private static final Logger LOGGER = LoggerFactory.getLogger(HibernateMonitor.class);

    public static final String TRANSACTION_MILLIS = "transactionMillis";
    public static final String CONNECTION_ACQUISITION_MILLIS = "connectionAcquisitionMillis";
    public static final String CONNECTION_LEASE_MILLIS = "connectionLeaseMillis";
    public static final String STATEMENT_EXECUTION_MILLIS = "statementExecutionMillis";
    public static final String QUERY_EXECUTION_MILLIS = "queryExecutionMillis";
    public static final String FLUSH_MILLIS = "flushMillis";
    public static final String CONCURRENT_CONNECTIONS_HISTOGRAM = "concurrentConnectionsHistogram";
    public static final String CONCURRENT_TRANSACTIONS_HISTOGRAM = "concurrentTransactionsHistogram";
    public static final String STATEMENTS_PER_TRANSACTION_HISTOGRAM = "statementsPerTransactionHistogram";
    public static final String MANAGED_ENTITIES_PER_TRANSACTION_HISTOGRAM = "managedEntitiesPerTransactionHistogram";

    public static final String STATISTICS_PREFIX = "hibernate.";

    private MonitorConfiguration configuration;

    private Metrics metrics;

    private Timer transactionTimer;
    private Timer connectionAcquisitionTimer;
    private Timer connectionLeaseTimer;
    private Timer statementExecutionTimer;
    private Timer queryExecutionTimer;
    private Timer flushTimer;
    private Histogram concurrentConnectionCountHistogram;
    private Histogram concurrentTransactionCountHistogram;
    private Histogram statementCountHistogram;
    private Histogram managedEntityCountHistogram;

    private final AtomicLong concurrentConnectionCount = new AtomicLong();
    private final AtomicLong concurrentTransactionCount = new AtomicLong();

    private LockMonitor lockMonitor;

    @Override
    public void configure(@SuppressWarnings("rawtypes") Map settings) {
        this.configuration = MonitorConfiguration.from(settings);
        this.lockMonitor = configuration.isInspectLocks() ? new LockMonitor(configuration) : null;
        this.metrics = configuration.getMetricsFactory().newInstance(configuration);
        this.transactionTimer = metrics.timer(TRANSACTION_MILLIS);
        this.connectionAcquisitionTimer = metrics.timer(CONNECTION_ACQUISITION_MILLIS);
        this.connectionLeaseTimer = metrics.timer(CONNECTION_LEASE_MILLIS);
        this.statementExecutionTimer = metrics.timer(STATEMENT_EXECUTION_MILLIS);
        this.queryExecutionTimer = metrics.timer(QUERY_EXECUTION_MILLIS);
        this.flushTimer = metrics.timer(FLUSH_MILLIS);
        this.concurrentConnectionCountHistogram = metrics.histogram(CONCURRENT_CONNECTIONS_HISTOGRAM);
        this.concurrentTransactionCountHistogram = metrics.histogram(CONCURRENT_TRANSACTIONS_HISTOGRAM);
        this.statementCountHistogram = metrics.histogram(STATEMENTS_PER_TRANSACTION_HISTOGRAM);
        this.managedEntityCountHistogram = metrics.histogram(MANAGED_ENTITIES_PER_TRANSACTION_HISTOGRAM);
    }

    @Override
    public void start() {
        metrics.start();
        LOGGER.info("Hibernate monitor [{}] started with {}", configuration.getUniqueName(), configuration);
    }

    @Override
    public void stop() {
        metrics.stop();
        LOGGER.info("Hibernate monitor [{}] stopped", configuration.getUniqueName());
    }

    public MonitorConfiguration getConfiguration() {
        return configuration;
    }

    public Metrics getMetrics() {
        return metrics;
    }

    /**
     * @return the lock monitor, or {@code null} if the locks are not inspected
     */
    public LockMonitor getLockMonitor() {
        return lockMonitor;
    }

    /**
     * A JDBC Connection was acquired from the DataSource.
     *
     * @param acquisitionNanos how long it took to acquire the connection
     */
    public void connectionAcquired(long acquisitionNanos) {
        connectionAcquisitionTimer.update(acquisitionNanos, TimeUnit.NANOSECONDS);
        concurrentConnectionCountHistogram.update(concurrentConnectionCount.incrementAndGet());
    }

    /**
     * A JDBC Connection was released to the DataSource.
     *
     * @param leaseNanos how long the connection was held
     */
    public void connectionReleased(long leaseNanos) {
        concurrentConnectionCountHistogram.update(concurrentConnectionCount.decrementAndGet());
        connectionLeaseTimer.update(leaseNanos, TimeUnit.NANOSECONDS);
        long leaseMillis = TimeUnit.NANOSECONDS.toMillis(leaseNanos);
        long thresholdMillis = configuration.getConnectionLeaseTimeThresholdMillis();
        if (leaseMillis > thresholdMillis) {
            LOGGER.warn(
                "Connection leased for {} ms, while the threshold is set to {} ms in the [{}] monitor",
                leaseMillis,
                thresholdMillis,
                configuration.getUniqueName()
            );
        }
    }

    /**
     * A JDBC statement (or batch) was executed.
     *
     * @param elapsedMillis execution time
     */
    public void statementExecuted(long elapsedMillis) {
        statementExecutionTimer.update(elapsedMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * An entity query (JPQL/HQL, Criteria, native) was executed.
     *
     * @param elapsedMillis execution time
     */
    public void queryExecuted(long elapsedMillis) {
        queryExecutionTimer.update(elapsedMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * The persistence context was flushed.
     *
     * @param flushNanos flush time
     */
    public void flushed(long flushNanos) {
        flushTimer.update(flushNanos, TimeUnit.NANOSECONDS);
    }

    /**
     * A Hibernate transaction has started.
     */
    public void transactionStarted() {
        concurrentTransactionCountHistogram.update(concurrentTransactionCount.incrementAndGet());
    }

    /**
     * A Hibernate transaction has completed (committed, rolled back, or abandoned on Session close).
     *
     * @param transactionContext the completed transaction
     */
    public void transactionCompleted(TransactionContext transactionContext) {
        concurrentTransactionCountHistogram.update(concurrentTransactionCount.decrementAndGet());
        transactionTimer.update(transactionContext.getDurationNanos(), TimeUnit.NANOSECONDS);
        statementCountHistogram.update(transactionContext.getStatementCount());
        managedEntityCountHistogram.update(transactionContext.getManagedEntityCount());
    }

    /**
     * Expose the SessionFactory-level Hibernate {@link Statistics} as gauges.
     *
     * @param statistics Hibernate statistics
     */
    public void registerStatisticsGauges(Statistics statistics) {
        gauge("sessionOpenCount", statistics::getSessionOpenCount);
        gauge("sessionCloseCount", statistics::getSessionCloseCount);
        gauge("transactionCount", statistics::getTransactionCount);
        gauge("successfulTransactionCount", statistics::getSuccessfulTransactionCount);
        gauge("connectCount", statistics::getConnectCount);
        gauge("prepareStatementCount", statistics::getPrepareStatementCount);
        gauge("closeStatementCount", statistics::getCloseStatementCount);
        gauge("flushCount", statistics::getFlushCount);
        gauge("entityLoadCount", statistics::getEntityLoadCount);
        gauge("entityFetchCount", statistics::getEntityFetchCount);
        gauge("entityInsertCount", statistics::getEntityInsertCount);
        gauge("entityUpdateCount", statistics::getEntityUpdateCount);
        gauge("entityDeleteCount", statistics::getEntityDeleteCount);
        gauge("collectionLoadCount", statistics::getCollectionLoadCount);
        gauge("collectionFetchCount", statistics::getCollectionFetchCount);
        gauge("queryExecutionCount", statistics::getQueryExecutionCount);
        gauge("queryExecutionMaxTime", statistics::getQueryExecutionMaxTime);
        gauge("optimisticFailureCount", statistics::getOptimisticFailureCount);
        gauge("secondLevelCacheHitCount", statistics::getSecondLevelCacheHitCount);
        gauge("secondLevelCacheMissCount", statistics::getSecondLevelCacheMissCount);
    }

    private void gauge(String name, java.util.function.LongSupplier valueSupplier) {
        metrics.gauge(STATISTICS_PREFIX + name, valueSupplier);
    }
}
