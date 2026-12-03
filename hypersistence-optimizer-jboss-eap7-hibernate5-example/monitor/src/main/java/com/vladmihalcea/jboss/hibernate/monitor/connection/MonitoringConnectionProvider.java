package com.vladmihalcea.jboss.hibernate.monitor.connection;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;
import net.ttddyy.dsproxy.listener.logging.SLF4JLogLevel;
import net.ttddyy.dsproxy.listener.logging.SLF4JQueryLoggingListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hibernate.HibernateException;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.jdbc.connections.spi.ConnectionProvider;
import org.hibernate.engine.jndi.spi.JndiService;
import org.hibernate.service.UnknownUnwrapTypeException;
import org.hibernate.service.spi.Configurable;
import org.hibernate.service.spi.ServiceRegistryAwareService;
import org.hibernate.service.spi.ServiceRegistryImplementor;
import org.hibernate.service.spi.Stoppable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * <code>MonitoringConnectionProvider</code> is a custom Hibernate {@link ConnectionProvider} that gets its JDBC
 * Connections from a {@link DataSource}, like the JBoss {@code java:jboss/datasources/...} pool, and decorates
 * the DataSource with datasource-proxy, so that:
 * <ul>
 *     <li>every SQL statement is logged (with its bind parameters and its JDBC update count) on the
 *     {@value #SQL_LOGGER} logger, and the log line carries the {@code txId} MDC entry of the current Hibernate
 *     transaction,</li>
 *     <li>every statement execution is timed and counted for the current transaction,</li>
 *     <li>the locks of the current transaction are inspected after every statement, if
 *     {@code hibernate.monitor.locks.inspect} is enabled,</li>
 *     <li>the JDBC transaction boundaries ({@code setAutoCommit}, {@code commit}, {@code rollback}) are logged,</li>
 *     <li>the connection acquisition and lease times are recorded, like FlexyPool does.</li>
 * </ul>
 * The DataSource is resolved from the {@code hibernate.connection.datasource} setting, which can be either a
 * JNDI name or a {@link DataSource} instance:
 * <pre>
 * hibernate.connection.provider_class=com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider
 * hibernate.connection.datasource=java:jboss/datasources/ForumDS
 * </pre>
 *
 * @author Vlad Mihalcea
 */
public class MonitoringConnectionProvider
    implements ConnectionProvider, Configurable, Stoppable, ServiceRegistryAwareService {

    public static final String SQL_LOGGER = "com.vladmihalcea.jboss.hibernate.monitor.SQL";

    private static final Logger LOGGER = LoggerFactory.getLogger(MonitoringConnectionProvider.class);

    private final Map<Connection, Long> leaseStartNanos = Collections.synchronizedMap(new IdentityHashMap<>());

    private HibernateMonitor monitor;

    private JndiService jndiService;

    private DataSource targetDataSource;

    private DataSource dataSource;

    private String dataSourceName;

    private volatile boolean available;

    @Override
    public void injectServices(ServiceRegistryImplementor serviceRegistry) {
        this.monitor = serviceRegistry.requireService(HibernateMonitor.class);
        this.jndiService = serviceRegistry.getService(JndiService.class);
    }

    @Override
    public void configure(@SuppressWarnings("rawtypes") Map settings) {
        Object dataSourceSetting = settings.get(AvailableSettings.DATASOURCE);
        if (dataSourceSetting instanceof DataSource) {
            targetDataSource = (DataSource) dataSourceSetting;
            dataSourceName = targetDataSource.getClass().getName();
        } else if (dataSourceSetting instanceof String) {
            String jndiName = (String) dataSourceSetting;
            if (jndiService == null) {
                throw new HibernateException("Unable to locate the JndiService to look up the [" + jndiName + "] DataSource");
            }
            targetDataSource = (DataSource) jndiService.locate(jndiName);
            dataSourceName = jndiName;
        } else {
            throw new HibernateException(
                "The DataSource must be provided by the [" + AvailableSettings.DATASOURCE + "] setting, " +
                "either as a JNDI name or as a DataSource instance"
            );
        }
        if (targetDataSource == null) {
            throw new HibernateException("The [" + dataSourceName + "] DataSource could not be resolved");
        }

        MonitorConfiguration configuration = monitor.getConfiguration();
        ProxyDataSourceBuilder proxyDataSourceBuilder = ProxyDataSourceBuilder
            .create(configuration.getUniqueName(), targetDataSource);
        // The listeners run in the order they are added, so the locks of a statement are logged after the statement
        if (configuration.isLogSql()) {
            SLF4JQueryLoggingListener sqlLoggingListener = new SLF4JQueryLoggingListener();
            sqlLoggingListener.setLogLevel(SLF4JLogLevel.DEBUG);
            sqlLoggingListener.setLogger(SQL_LOGGER);
            sqlLoggingListener.setQueryLogEntryCreator(new MonitoringQueryLogEntryCreator());
            proxyDataSourceBuilder.listener(sqlLoggingListener);
        }
        dataSource = proxyDataSourceBuilder
            .listener(new MonitoringQueryListener(monitor))
            .methodListener(new JdbcTransactionMethodListener())
            .build();
        available = true;

        // A JPA container (e.g., the JBoss JPA subsystem) passes the DataSource instance, not its JNDI name
        LOGGER.info(
            "Hibernate monitor [{}] gets its JDBC Connections from the [{}] DataSource, decorated by datasource-proxy",
            configuration.getUniqueName(),
            dataSourceName
        );
    }

    @Override
    public void stop() {
        available = false;
        if (!leaseStartNanos.isEmpty()) {
            LOGGER.warn("{} JDBC Connections were not released when the ConnectionProvider was stopped", leaseStartNanos.size());
        }
    }

    @Override
    public Connection getConnection() throws SQLException {
        if (!available) {
            throw new HibernateException("The MonitoringConnectionProvider is stopped");
        }
        long startNanos = System.nanoTime();
        Connection connection = dataSource.getConnection();
        long acquiredNanos = System.nanoTime();
        monitor.connectionAcquired(acquiredNanos - startNanos);
        leaseStartNanos.put(connection, acquiredNanos);
        return connection;
    }

    @Override
    public void closeConnection(Connection connection) throws SQLException {
        Long startNanos = leaseStartNanos.remove(connection);
        try {
            connection.close();
        } finally {
            if (startNanos != null) {
                monitor.connectionReleased(System.nanoTime() - startNanos);
            }
        }
    }

    @Override
    public boolean supportsAggressiveRelease() {
        return true;
    }

    @Override
    public boolean isUnwrappableAs(@SuppressWarnings("rawtypes") Class unwrapType) {
        return unwrapType.isAssignableFrom(MonitoringConnectionProvider.class)
               || unwrapType.isAssignableFrom(DataSource.class);
    }

    @Override
    public <T> T unwrap(Class<T> unwrapType) {
        if (unwrapType.isAssignableFrom(MonitoringConnectionProvider.class)) {
            return unwrapType.cast(this);
        }
        if (unwrapType.isAssignableFrom(DataSource.class)) {
            return unwrapType.cast(targetDataSource);
        }
        throw new UnknownUnwrapTypeException(unwrapType);
    }
}
