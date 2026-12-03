package com.vladmihalcea.jboss.hibernate.monitor;

/**
 * <code>MonitorSettings</code> lists the configuration properties of the Hibernate monitor.
 * <p>
 * They are read from the Hibernate settings ({@code hibernate.properties}, {@code hibernate.cfg.xml}, or the
 * programmatic {@code StandardServiceRegistryBuilder} settings), so the monitor can be enabled without changing
 * the application code. To activate the monitor, besides adding the jar to the classpath, set:
 * <pre>
 * hibernate.connection.provider_class=com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider
 * hibernate.transaction.coordinator_class=com.vladmihalcea.jboss.hibernate.monitor.transaction.MonitoringTransactionCoordinatorBuilder
 * hibernate.stats.factory=com.vladmihalcea.jboss.hibernate.monitor.statistics.TransactionStatisticsFactory
 * hibernate.generate_statistics=true
 * </pre>
 *
 * @author Vlad Mihalcea
 */
public interface MonitorSettings {

    String PREFIX = "hibernate.monitor.";

    /**
     * The unique name of the monitored SessionFactory, used as the JMX domain suffix (like the FlexyPool unique name).
     * Default: {@code hibernate-monitor}
     */
    String UNIQUE_NAME = PREFIX + "unique_name";

    /**
     * The {@link com.vladmihalcea.jboss.hibernate.monitor.metric.MetricsFactory} instance, class, or class name.
     * Default: {@link com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.DropwizardMetrics#FACTORY}
     */
    String METRICS_FACTORY = PREFIX + "metrics.factory";

    /**
     * How often (in milliseconds) the Dropwizard Slf4jReporter logs the metrics. {@code 0} disables it.
     * Default: 5 minutes (the FlexyPool default).
     */
    String METRICS_LOG_REPORTER_MILLIS = PREFIX + "metrics.log_reporter_millis";

    /**
     * Whether the Dropwizard JmxReporter exposes the metrics as MBeans.
     * Default: {@code true}
     */
    String METRICS_JMX_ENABLED = PREFIX + "metrics.jmx_enabled";

    /**
     * The transaction coordinator the {@code MonitoringTransactionCoordinatorBuilder} decorates:
     * {@code jdbc} (resource-local transactions) or {@code jta} (container-managed JTA transactions, which also
     * requires {@code hibernate.transaction.jta.platform}).
     * Default: {@code jdbc}
     */
    String TRANSACTION_COORDINATOR = PREFIX + "transaction.coordinator";

    /**
     * Transactions running longer than this threshold (in milliseconds) are logged with WARN.
     * Default: no threshold.
     */
    String TRANSACTION_TIME_THRESHOLD_MILLIS = PREFIX + "transaction.time_threshold_millis";

    /**
     * How many application stack frames are logged as the origin of a transaction, so that the business method
     * is visible even if the transaction is started by a helper (e.g., a DAO or a transaction template).
     * Default: {@code 2}
     */
    String TRANSACTION_ORIGIN_FRAMES = PREFIX + "transaction.origin_frames";

    /**
     * Comma-separated class name prefixes of the application infrastructure (e.g., a command framework or a generic
     * DAO) that the transaction origin skips, in addition to the Hibernate, Hypersistence Optimizer, JDK, and JBoss
     * frames, so that the origin shows the business code that started the transaction.
     * Default: none
     */
    String TRANSACTION_ORIGIN_EXCLUDED_PACKAGES = PREFIX + "transaction.origin_excluded_packages";

    /**
     * JDBC Connections held longer than this threshold (in milliseconds) are logged with WARN.
     * Default: no threshold.
     */
    String CONNECTION_LEASE_TIME_THRESHOLD_MILLIS = PREFIX + "connection.lease_time_threshold_millis";

    /**
     * Whether the SQL statements are logged by datasource-proxy (DEBUG level,
     * {@code com.vladmihalcea.jboss.hibernate.monitor.SQL} logger).
     * Default: {@code true}
     */
    String SQL_LOG = PREFIX + "sql.log";

    /**
     * Whether the content of the Hibernate Session (persistence context) is logged at the end of every transaction.
     * Default: {@code true}
     */
    String PERSISTENCE_CONTEXT_LOG = PREFIX + "persistence_context.log";

    /**
     * The maximum number of entities and collections printed for a persistence context.
     * Default: {@code 100}
     */
    String PERSISTENCE_CONTEXT_MAX_ENTRIES = PREFIX + "persistence_context.max_entries";

    /**
     * Whether the database transaction id is resolved and added to the {@code dbTxId} MDC entry.
     * It costs an extra query after every statement until the database assigns the id, so it's off by default.
     * Default: {@code false}
     */
    String DB_TRANSACTION_ID_RESOLVE = PREFIX + "db_transaction_id.resolve";

    /**
     * Whether the locks of the current transaction, and the sessions waiting for them, are inspected after every
     * statement and before a resource-local commit, and reported at the end of the transaction
     * ({@code com.vladmihalcea.jboss.hibernate.monitor.lock.LockMonitor} logger). It costs an extra roundtrip after
     * every statement, on the connection of the transaction, so it's off by default. It supports PostgreSQL 9.6 or
     * newer, Db2 for Linux, UNIX, and Windows, and, with {@link #LOCKS_DATABASES}, Db2 for z/OS.
     * Default: {@code false}
     */
    String LOCKS_INSPECT = PREFIX + "locks.inspect";

    /**
     * Which statements are followed by a lock inspection: {@code all}, or {@code modifying} (the statements that
     * report an update count, like INSERT, UPDATE, and DELETE, and the {@code SELECT ... FOR UPDATE} queries).
     * The locks are inspected before a resource-local commit in both cases.
     * Default: {@code all}
     */
    String LOCKS_INSPECTED_STATEMENTS = PREFIX + "locks.inspected_statements";

    /**
     * The comma-separated databases whose locks are inspected on Db2 for z/OS (the argument of the
     * {@code SYSIBMADM.BLOCKING_THREADS} table function, which accepts patterns like {@code FORUM*}), which Db2 for
     * z/OS requires, since scanning all the databases scans the whole IRLM.
     * Default: none
     */
    String LOCKS_DATABASES = PREFIX + "locks.databases";
}
