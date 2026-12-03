package com.vladmihalcea.jboss.hibernate.monitor;

import com.vladmihalcea.jboss.hibernate.monitor.metric.MetricsFactory;
import com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.DropwizardMetrics;
import org.hibernate.HibernateException;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * <code>MonitorConfiguration</code> holds the {@link MonitorSettings} values resolved from the Hibernate settings.
 *
 * @author Vlad Mihalcea
 */
public final class MonitorConfiguration {

    public static final String DEFAULT_UNIQUE_NAME = "hibernate-monitor";

    public static final long DEFAULT_METRIC_LOG_REPORTER_MILLIS = TimeUnit.MINUTES.toMillis(5);

    public static final int DEFAULT_PERSISTENCE_CONTEXT_MAX_ENTRIES = 100;

    public static final int DEFAULT_TRANSACTION_ORIGIN_FRAMES = 2;

    private final String uniqueName;
    private final MetricsFactory metricsFactory;
    private final long metricLogReporterMillis;
    private final boolean jmxEnabled;
    private final long transactionTimeThresholdMillis;
    private final int transactionOriginFrames;
    private final List<String> transactionOriginExcludedPackages;
    private final long connectionLeaseTimeThresholdMillis;
    private final boolean logSql;
    private final boolean logPersistenceContext;
    private final int persistenceContextMaxEntries;
    private final boolean resolveDatabaseTransactionId;
    private final boolean inspectLocks;
    private final boolean inspectModifyingStatementLocksOnly;
    private final String lockDatabases;

    private MonitorConfiguration(Map<?, ?> settings) {
        this.uniqueName = string(settings, MonitorSettings.UNIQUE_NAME, DEFAULT_UNIQUE_NAME);
        this.metricsFactory = metricsFactory(settings.get(MonitorSettings.METRICS_FACTORY));
        this.metricLogReporterMillis = number(settings, MonitorSettings.METRICS_LOG_REPORTER_MILLIS, DEFAULT_METRIC_LOG_REPORTER_MILLIS);
        this.jmxEnabled = bool(settings, MonitorSettings.METRICS_JMX_ENABLED, true);
        this.transactionTimeThresholdMillis = number(settings, MonitorSettings.TRANSACTION_TIME_THRESHOLD_MILLIS, Long.MAX_VALUE);
        this.transactionOriginFrames = (int) Math.max(1, number(settings, MonitorSettings.TRANSACTION_ORIGIN_FRAMES, DEFAULT_TRANSACTION_ORIGIN_FRAMES));
        this.transactionOriginExcludedPackages = list(settings, MonitorSettings.TRANSACTION_ORIGIN_EXCLUDED_PACKAGES);
        this.connectionLeaseTimeThresholdMillis = number(settings, MonitorSettings.CONNECTION_LEASE_TIME_THRESHOLD_MILLIS, Long.MAX_VALUE);
        this.logSql = bool(settings, MonitorSettings.SQL_LOG, true);
        this.logPersistenceContext = bool(settings, MonitorSettings.PERSISTENCE_CONTEXT_LOG, true);
        this.persistenceContextMaxEntries = (int) number(settings, MonitorSettings.PERSISTENCE_CONTEXT_MAX_ENTRIES, DEFAULT_PERSISTENCE_CONTEXT_MAX_ENTRIES);
        this.resolveDatabaseTransactionId = bool(settings, MonitorSettings.DB_TRANSACTION_ID_RESOLVE, false);
        this.inspectLocks = bool(settings, MonitorSettings.LOCKS_INSPECT, false);
        String inspectedStatements = string(settings, MonitorSettings.LOCKS_INSPECTED_STATEMENTS, "all");
        if (!"all".equalsIgnoreCase(inspectedStatements) && !"modifying".equalsIgnoreCase(inspectedStatements)) {
            throw new HibernateException(
                "The [" + MonitorSettings.LOCKS_INSPECTED_STATEMENTS + "] setting must be [all] or [modifying], " +
                "but it was [" + inspectedStatements + "]"
            );
        }
        this.inspectModifyingStatementLocksOnly = "modifying".equalsIgnoreCase(inspectedStatements);
        this.lockDatabases = string(settings, MonitorSettings.LOCKS_DATABASES, null);
    }

    /**
     * Resolve the monitor configuration from the Hibernate settings.
     *
     * @param settings Hibernate settings
     * @return monitor configuration
     */
    public static MonitorConfiguration from(Map<?, ?> settings) {
        return new MonitorConfiguration(settings);
    }

    public String getUniqueName() {
        return uniqueName;
    }

    public MetricsFactory getMetricsFactory() {
        return metricsFactory;
    }

    public long getMetricLogReporterMillis() {
        return metricLogReporterMillis;
    }

    public boolean isJmxEnabled() {
        return jmxEnabled;
    }

    public long getTransactionTimeThresholdMillis() {
        return transactionTimeThresholdMillis;
    }

    public int getTransactionOriginFrames() {
        return transactionOriginFrames;
    }

    public List<String> getTransactionOriginExcludedPackages() {
        return transactionOriginExcludedPackages;
    }

    public long getConnectionLeaseTimeThresholdMillis() {
        return connectionLeaseTimeThresholdMillis;
    }

    public boolean isLogSql() {
        return logSql;
    }

    public boolean isLogPersistenceContext() {
        return logPersistenceContext;
    }

    public int getPersistenceContextMaxEntries() {
        return persistenceContextMaxEntries;
    }

    public boolean isResolveDatabaseTransactionId() {
        return resolveDatabaseTransactionId;
    }

    public boolean isInspectLocks() {
        return inspectLocks;
    }

    public boolean isInspectModifyingStatementLocksOnly() {
        return inspectModifyingStatementLocksOnly;
    }

    public String getLockDatabases() {
        return lockDatabases;
    }

    @Override
    public String toString() {
        return "MonitorConfiguration{" +
               "uniqueName='" + uniqueName + '\'' +
               ", metricsFactory=" + metricsFactory.getClass().getName() +
               ", metricLogReporterMillis=" + metricLogReporterMillis +
               ", jmxEnabled=" + jmxEnabled +
               ", transactionTimeThresholdMillis=" + threshold(transactionTimeThresholdMillis) +
               ", transactionOriginFrames=" + transactionOriginFrames +
               ", transactionOriginExcludedPackages=" + transactionOriginExcludedPackages +
               ", connectionLeaseTimeThresholdMillis=" + threshold(connectionLeaseTimeThresholdMillis) +
               ", logSql=" + logSql +
               ", logPersistenceContext=" + logPersistenceContext +
               ", persistenceContextMaxEntries=" + persistenceContextMaxEntries +
               ", resolveDatabaseTransactionId=" + resolveDatabaseTransactionId +
               ", inspectLocks=" + inspectLocks +
               ", inspectedStatements=" + (inspectModifyingStatementLocksOnly ? "modifying" : "all") +
               ", lockDatabases=" + lockDatabases +
               '}';
    }

    private static String threshold(long millis) {
        return millis == Long.MAX_VALUE ? "none" : String.valueOf(millis);
    }

    private static String string(Map<?, ?> settings, String name, String defaultValue) {
        Object value = settings.get(name);
        return isBlank(value) ? defaultValue : value.toString().trim();
    }

    private static List<String> list(Map<?, ?> settings, String name) {
        Object value = settings.get(name);
        if (value == null) {
            return Collections.emptyList();
        }
        return Arrays.stream(value.toString().split(","))
            .map(String::trim)
            .filter(element -> !element.isEmpty())
            .collect(Collectors.toList());
    }

    private static long number(Map<?, ?> settings, String name, long defaultValue) {
        Object value = settings.get(name);
        if (isBlank(value)) {
            return defaultValue;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException e) {
            throw new HibernateException("The [" + name + "] setting must be a number, but it was [" + value + "]", e);
        }
    }

    private static boolean bool(Map<?, ?> settings, String name, boolean defaultValue) {
        Object value = settings.get(name);
        if (isBlank(value)) {
            return defaultValue;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return Boolean.parseBoolean(value.toString().trim());
    }

    private static MetricsFactory metricsFactory(Object value) {
        if (value == null) {
            return DropwizardMetrics.FACTORY;
        }
        if (value instanceof MetricsFactory) {
            return (MetricsFactory) value;
        }
        try {
            Class<?> factoryClass = value instanceof Class<?>
                ? (Class<?>) value
                : Class.forName(value.toString().trim(), true, Thread.currentThread().getContextClassLoader());
            return (MetricsFactory) factoryClass.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | ClassCastException e) {
            throw new HibernateException("Could not instantiate the [" + value + "] MetricsFactory", e);
        }
    }

    private static boolean isBlank(Object value) {
        return value == null || value.toString().trim().isEmpty();
    }
}
