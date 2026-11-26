package com.vladmihalcea.jboss.hibernate.monitor.transaction;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorSettings;
import org.hibernate.HibernateException;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.engine.transaction.jta.platform.spi.JtaPlatform;
import org.hibernate.resource.jdbc.spi.PhysicalConnectionHandlingMode;
import org.hibernate.resource.transaction.backend.jdbc.internal.JdbcResourceLocalTransactionCoordinatorBuilderImpl;
import org.hibernate.resource.transaction.backend.jta.internal.JtaTransactionCoordinatorBuilderImpl;
import org.hibernate.resource.transaction.spi.DdlTransactionIsolator;
import org.hibernate.resource.transaction.spi.TransactionCoordinator;
import org.hibernate.resource.transaction.spi.TransactionCoordinatorBuilder;
import org.hibernate.resource.transaction.spi.TransactionCoordinatorOwner;
import org.hibernate.service.spi.Configurable;
import org.hibernate.service.spi.ServiceRegistryAwareService;
import org.hibernate.service.spi.ServiceRegistryImplementor;
import org.hibernate.tool.schema.internal.exec.JdbcContext;

import java.util.Map;

/**
 * <code>MonitoringTransactionCoordinatorBuilder</code> decorates the Hibernate transaction coordinator and attaches a
 * {@link SessionMonitor} to every Session it's built for.
 * <p>
 * Hibernate builds the transaction coordinator in the Session constructor, passing the Session itself as the
 * {@link Options} argument, so this is the earliest point where the monitor gets a reference to the Session
 * without any application code change. Enable it with:
 * <pre>
 * hibernate.transaction.coordinator_class=com.vladmihalcea.jboss.hibernate.monitor.transaction.MonitoringTransactionCoordinatorBuilder
 * </pre>
 * The {@value MonitorSettings#TRANSACTION_COORDINATOR} setting selects the coordinator:
 * <ul>
 *     <li>{@code jdbc} (default): resource-local transactions, started by the application through the Hibernate
 *     Transaction API, which the monitor observes via {@code TransactionObserver.afterBegin()},</li>
 *     <li>{@code jta}: container-managed JTA transactions (e.g., EJB CMT), which the Session joins. Hibernate doesn't
 *     notify the observers when that happens, so the coordinator is a {@link MonitoringJtaTransactionCoordinator}
 *     that reports the join to the monitor.</li>
 * </ul>
 *
 * @author Vlad Mihalcea
 */
public class MonitoringTransactionCoordinatorBuilder
    implements TransactionCoordinatorBuilder, ServiceRegistryAwareService, Configurable {

    private HibernateMonitor monitor;

    private ServiceRegistryImplementor serviceRegistry;

    private TransactionCoordinatorBuilder delegate = JdbcResourceLocalTransactionCoordinatorBuilderImpl.INSTANCE;

    private JtaPlatform jtaPlatform;

    @Override
    public void injectServices(ServiceRegistryImplementor serviceRegistry) {
        this.serviceRegistry = serviceRegistry;
        this.monitor = serviceRegistry.requireService(HibernateMonitor.class);
    }

    @Override
    public void configure(@SuppressWarnings("rawtypes") Map settings) {
        Object coordinator = settings.get(MonitorSettings.TRANSACTION_COORDINATOR);
        String coordinatorName = coordinator == null ? "jdbc" : coordinator.toString().trim();
        if ("jta".equalsIgnoreCase(coordinatorName)) {
            delegate = new JtaTransactionCoordinatorBuilderImpl();
            jtaPlatform = serviceRegistry.requireService(JtaPlatform.class);
        } else if (!"jdbc".equalsIgnoreCase(coordinatorName)) {
            throw new HibernateException(
                "The [" + MonitorSettings.TRANSACTION_COORDINATOR + "] setting must be jdbc or jta, but it was [" + coordinator + "]"
            );
        }
    }

    @Override
    public TransactionCoordinator buildTransactionCoordinator(TransactionCoordinatorOwner owner, Options options) {
        if (!(options instanceof SharedSessionContractImplementor)) {
            return delegate.buildTransactionCoordinator(owner, options);
        }
        SharedSessionContractImplementor session = (SharedSessionContractImplementor) options;
        // A new Session is opened on this thread, so the previously closed Session can no longer report events
        TransactionContext.sessionOpened();
        if (isJta()) {
            MonitoringJtaTransactionCoordinator transactionCoordinator = new MonitoringJtaTransactionCoordinator(
                this,
                owner,
                options.shouldAutoJoinTransaction(),
                jtaPlatform
            );
            SessionMonitor sessionMonitor = new SessionMonitor(monitor, session, transactionCoordinator, jtaPlatform);
            transactionCoordinator.addObserver(sessionMonitor);
            transactionCoordinator.setJoinListener(sessionMonitor);
            session.getEventListenerManager().addListener(sessionMonitor);
            return transactionCoordinator;
        }
        TransactionCoordinator transactionCoordinator = delegate.buildTransactionCoordinator(owner, options);
        SessionMonitor sessionMonitor = new SessionMonitor(monitor, session, transactionCoordinator, null);
        transactionCoordinator.addObserver(sessionMonitor);
        session.getEventListenerManager().addListener(sessionMonitor);
        return transactionCoordinator;
    }

    @Override
    public boolean isJta() {
        return delegate.isJta();
    }

    @Override
    public PhysicalConnectionHandlingMode getDefaultConnectionHandlingMode() {
        return delegate.getDefaultConnectionHandlingMode();
    }

    @Override
    public DdlTransactionIsolator buildDdlTransactionIsolator(JdbcContext jdbcContext) {
        return delegate.buildDdlTransactionIsolator(jdbcContext);
    }
}
