package com.vladmihalcea.jboss.hibernate.monitor.transaction;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;
import com.vladmihalcea.jboss.hibernate.monitor.lock.LockMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.session.PersistenceContextPrinter;
import net.ttddyy.dsproxy.proxy.ProxyJdbcObject;
import org.hibernate.FlushMode;
import org.hibernate.BaseSessionEventListener;
import org.hibernate.SessionEventListener;
import org.hibernate.engine.spi.PersistenceContext;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.engine.transaction.jta.platform.spi.JtaPlatform;
import org.hibernate.engine.transaction.spi.TransactionObserver;
import org.hibernate.resource.jdbc.spi.LogicalConnectionImplementor;
import org.hibernate.resource.transaction.spi.TransactionCoordinator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.transaction.Status;
import javax.transaction.Synchronization;
import javax.transaction.Transaction;
import javax.transaction.TransactionManager;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * <code>SessionMonitor</code> is attached to every Hibernate Session by the
 * {@link MonitoringTransactionCoordinatorBuilder}, so it knows its Session from the moment it's created.
 * <p>
 * As a {@link TransactionObserver}, it's notified when the Hibernate transaction:
 * <ul>
 *     <li>begins (resource-local), or when the Session joins a container-managed JTA transaction (via the
 *     {@link MonitoringJtaTransactionCoordinator.JoinListener}): it starts a {@link TransactionContext}, which sets the
 *     {@code txId} MDC entry, and logs the application method that started the transaction,</li>
 *     <li>is about to commit (right after the commit-time flush),</li>
 *     <li>has completed: it logs the transaction summary and restores the MDC.</li>
 * </ul>
 * The content of the persistence context is printed from a {@link Synchronization}, because Hibernate calls it
 * after the commit or rollback, but before it clears the persistence context of a rolled back transaction.
 * <p>
 * As a {@link SessionEventListener}, it measures the flushes, resolves the database transaction id after the
 * statements are executed (if enabled), and detects Sessions closed while their transaction is still running.
 * <p>
 * If the locks are inspected, it inspects them once more before a resource-local commit, and logs the lock report
 * of the {@link LockMonitor} right before the transaction summary.
 *
 * @author Vlad Mihalcea
 */
public class SessionMonitor extends BaseSessionEventListener
    implements TransactionObserver, MonitoringJtaTransactionCoordinator.JoinListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(SessionMonitor.class);

    private static final String MONITOR_PACKAGE = SessionMonitor.class.getPackage().getName() + ".";

    /**
     * Narayana renders its transactions as {@code TransactionImple < ac, BasicAction: 0:ffff7f000001:...:24 status: ...>}
     */
    private static final Pattern NARAYANA_TRANSACTION_ID = Pattern.compile("BasicAction: ([^\\s>]+)");

    private final transient HibernateMonitor monitor;
    private final transient MonitorConfiguration configuration;
    private final transient SharedSessionContractImplementor session;
    private final transient TransactionCoordinator transactionCoordinator;
    private final transient JtaPlatform jtaPlatform;

    private transient TransactionContext context;
    private transient TransactionContext lastContext;
    private transient long flushStartNanos;
    private transient boolean databaseTransactionIdQueryResolved;
    private transient String databaseTransactionIdQuery;
    private transient boolean sessionClosed;

    /**
     * @param monitor                the SessionFactory monitor
     * @param session                the monitored Session
     * @param transactionCoordinator the Session transaction coordinator
     * @param jtaPlatform            the JTA platform, or {@code null} for resource-local transactions
     */
    public SessionMonitor(HibernateMonitor monitor,
                          SharedSessionContractImplementor session,
                          TransactionCoordinator transactionCoordinator,
                          JtaPlatform jtaPlatform) {
        this.monitor = monitor;
        this.configuration = monitor.getConfiguration();
        this.session = session;
        this.transactionCoordinator = transactionCoordinator;
        this.jtaPlatform = jtaPlatform;
    }

    /* TransactionObserver */

    /**
     * A resource-local transaction was started through the Hibernate Transaction API.
     */
    @Override
    public void afterBegin() {
        if (context != null) {
            LOGGER.warn("Transaction [{}] was not completed when a new transaction started", context.getId());
            context.end();
        }
        beginContext(null);
    }

    /**
     * The Session joined a JTA transaction started by the container (e.g., the EJB {@code REQUIRED} attribute).
     * It's called on every pulse while the Session is joined, so it only starts a context for a new transaction.
     */
    @Override
    public void joined() {
        if (context == null) {
            beginContext(jtaTransactionId());
        }
    }

    private void beginContext(String jtaTransactionId) {
        context = TransactionContext.begin(
            monitor,
            session.getSessionIdentifier(),
            origin(configuration.getTransactionOriginFrames(), configuration.getTransactionOriginExcludedPackages())
        );
        context.setJtaTransactionId(jtaTransactionId);
        if (session.getJdbcCoordinator().getLogicalConnection().isPhysicallyConnected()) {
            // A JDBC transaction acquires the connection in begin(), before the context was created
            context.connectionAcquired();
        }
        monitor.transactionStarted();
        LOGGER.info(
            "Transaction [{}] started by [{}] in Session [{}]{}{}",
            context.getId(),
            context.getOrigin(),
            context.getSessionId(),
            sessionMode(),
            jtaTransactionId != null ? " within JTA transaction [" + jtaTransactionId + "]" : ""
        );
        transactionCoordinator.getLocalSynchronizations().registerSynchronization(new PersistenceContextSynchronization());
    }

    @Override
    public void beforeCompletion() {
        if (context != null && configuration.isResolveDatabaseTransactionId() && !context.hasDatabaseTransactionId()) {
            resolveDatabaseTransactionId();
        }
        LockMonitor lockMonitor = monitor.getLockMonitor();
        if (context != null && lockMonitor != null) {
            // Hibernate marks the transaction for rollback if a TransactionObserver throws an exception
            try {
                Connection connection = physicalConnection();
                if (connection != null) {
                    lockMonitor.beforeCompletion(context, connection);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Could not inspect the locks of transaction [{}] before its completion", context.getId(), e);
            }
        }
    }

    @Override
    public void afterCompletion(boolean successful, boolean delayed) {
        finish(successful);
    }

    /**
     * Log the transaction summary and restore the MDC entries.
     */
    private void finish(boolean successful) {
        TransactionContext completedContext = context;
        if (completedContext == null) {
            return;
        }
        context = null;
        try {
            if (completedContext.getCommitted() == null) {
                completedContext.complete(successful);
            }
            monitor.transactionCompleted(completedContext);
            reportLocks(completedContext);
            long durationMillis = completedContext.getDurationMillis();
            long thresholdMillis = configuration.getTransactionTimeThresholdMillis();
            String outcome = completedContext.getCommitted() ? "committed" : "rolled back";
            if (durationMillis > thresholdMillis) {
                LOGGER.warn(
                    "Transaction [{}] {} after {} ms, exceeding the {} ms threshold: {}",
                    completedContext.getId(),
                    outcome,
                    durationMillis,
                    thresholdMillis,
                    completedContext.summary()
                );
            } else {
                LOGGER.info(
                    "Transaction [{}] {} after {} ms: {}",
                    completedContext.getId(),
                    outcome,
                    durationMillis,
                    completedContext.summary()
                );
            }
        } finally {
            completedContext.end();
            lastContext = completedContext;
            if (sessionClosed) {
                TransactionContext.sessionClosed(completedContext);
            }
        }
    }

    /**
     * Log the locks the transaction held and the sessions it blocked, if the locks were inspected.
     */
    private void reportLocks(TransactionContext completedContext) {
        LockMonitor lockMonitor = monitor.getLockMonitor();
        if (lockMonitor != null) {
            try {
                lockMonitor.transactionCompleted(completedContext);
            } catch (RuntimeException e) {
                LOGGER.warn("Could not report the locks of transaction [{}]", completedContext.getId(), e);
            }
        }
    }

    /* SessionEventListener */

    @Override
    public void jdbcExecuteStatementEnd() {
        afterStatementExecution();
    }

    @Override
    public void jdbcExecuteBatchEnd() {
        afterStatementExecution();
    }

    @Override
    public void flushStart() {
        flushStartNanos = System.nanoTime();
    }

    @Override
    public void flushEnd(int numberOfEntities, int numberOfCollections) {
        long flushNanos = System.nanoTime() - flushStartNanos;
        monitor.flushed(flushNanos);
        if (context != null) {
            context.flushed(flushNanos, numberOfEntities);
        }
    }

    @Override
    public void end() {
        TransactionContext activeContext = context;
        if (activeContext != null && activeContext.getCommitted() == null && jtaPlatform != null) {
            int status = jtaStatus();
            if (status == Status.STATUS_COMMITTED || status == Status.STATUS_ROLLEDBACK) {
                /*
                 * The container closes a transaction-scoped EntityManager from its own Synchronization (e.g., JBoss),
                 * which can run before the Hibernate one, so the outcome is recorded, and the persistence context
                 * printed, right now, while the Session still holds it.
                 */
                transactionCompleted(status);
            } else if (isInProgress(status)) {
                /*
                 * The Session was closed before the JTA transaction completed, so Hibernate defers the close, and
                 * still calls the completion callbacks, which log the summary.
                 */
                sessionClosed = true;
                return;
            }
        }
        if (activeContext != null) {
            if (activeContext.getCommitted() != null) {
                /*
                 * The transaction has completed, but Hibernate closes a JTA-bound (auto-close) Session before it
                 * notifies the transaction observers, so the summary is logged now.
                 */
                finish(activeContext.getCommitted());
            } else {
                context = null;
                LOGGER.warn(
                    "Session [{}] was closed while transaction [{}] started by [{}] was still active",
                    activeContext.getSessionId(),
                    activeContext.getId(),
                    activeContext.getOrigin()
                );
                monitor.transactionCompleted(activeContext);
                activeContext.end();
                lastContext = activeContext;
            }
        }
        if (lastContext != null) {
            TransactionContext.sessionClosed(lastContext);
        }
    }

    /**
     * Prints the persistence context after the commit or the rollback, but before Hibernate clears it, and
     * records the transaction outcome, as it's the first callback Hibernate calls after the completion.
     */
    private class PersistenceContextSynchronization implements Synchronization {

        @Override
        public void beforeCompletion() {
        }

        @Override
        public void afterCompletion(int status) {
            transactionCompleted(status);
        }
    }

    /**
     * Record the transaction outcome and print the persistence context.
     *
     * @param status the JTA status of the completed transaction
     */
    private void transactionCompleted(int status) {
        if (context == null || context.getCommitted() != null) {
            return;
        }
        // Hibernate turns a Synchronization failure into a LocalSynchronizationException,
        // so a monitoring issue must never escape and replace the outcome of the transaction
        try {
            // JTA reports STATUS_UNKNOWN, not STATUS_ROLLEDBACK, for the transactions that didn't commit
            boolean committed = status == Status.STATUS_COMMITTED;
            context.complete(committed);
            PersistenceContext persistenceContext = session.getPersistenceContext();
            context.persistenceContextSize(
                persistenceContext.getNumberOfManagedEntities(),
                persistenceContext.getCollectionEntries().size()
            );
            if (configuration.isLogPersistenceContext()) {
                LOGGER.info(
                    "Transaction [{}] {}: {}",
                    context.getId(),
                    committed ? "committed" : "rolled back",
                    PersistenceContextPrinter.print(session, configuration.getPersistenceContextMaxEntries())
                );
            }
        } catch (RuntimeException e) {
            LOGGER.warn("Could not print the persistence context of transaction [{}]", context.getId(), e);
        }
    }

    private int jtaStatus() {
        try {
            return jtaPlatform.getCurrentStatus();
        } catch (Exception e) {
            LOGGER.debug("Could not resolve the JTA transaction status", e);
            return Status.STATUS_UNKNOWN;
        }
    }

    private static boolean isInProgress(int status) {
        return status == Status.STATUS_ACTIVE
               || status == Status.STATUS_MARKED_ROLLBACK
               || status == Status.STATUS_PREPARING
               || status == Status.STATUS_PREPARED
               || status == Status.STATUS_COMMITTING
               || status == Status.STATUS_ROLLING_BACK;
    }

    /**
     * Resolve the identifier of the current JTA transaction, e.g., the Narayana {@code 0:ffff7f000001:...:24} Uid,
     * which the transaction manager, the XA resources, and the JMS broker logs refer to.
     */
    private String jtaTransactionId() {
        try {
            TransactionManager transactionManager = jtaPlatform.retrieveTransactionManager();
            Transaction transaction = transactionManager != null ? transactionManager.getTransaction() : null;
            if (transaction == null) {
                return "unknown";
            }
            String identifier = String.valueOf(jtaPlatform.getTransactionIdentifier(transaction));
            Matcher matcher = NARAYANA_TRANSACTION_ID.matcher(identifier);
            return matcher.find() ? matcher.group(1) : identifier;
        } catch (Exception e) {
            LOGGER.debug("Could not resolve the JTA transaction id", e);
            return "unknown";
        }
    }

    private void afterStatementExecution() {
        if (context != null && configuration.isResolveDatabaseTransactionId() && !context.hasDatabaseTransactionId()) {
            resolveDatabaseTransactionId();
        }
    }

    /**
     * Fetch the database transaction id, using the connection of the current transaction, but bypassing the
     * datasource-proxy wrapper, so the query is neither logged nor counted as an application statement.
     * <p>
     * The monitor never acquires a connection by itself: if the Session holds none, the transaction either executed
     * no statement or released the connection after it (the JTA after-statement release mode), and, in the latter
     * case, the id was already resolved after the statement execution.
     */
    private void resolveDatabaseTransactionId() {
        Connection connection = physicalConnection();
        if (connection == null) {
            return;
        }
        String query = databaseTransactionIdQuery();
        if (query == null) {
            return;
        }
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(query)) {
            if (resultSet.next()) {
                String databaseTransactionId = resultSet.getString(1);
                if (databaseTransactionId != null) {
                    context.setDatabaseTransactionId(databaseTransactionId);
                    LOGGER.debug(
                        "Transaction [{}] is running in database transaction [{}]",
                        context.getId(),
                        databaseTransactionId
                    );
                }
            }
        } catch (SQLException | RuntimeException e) {
            LOGGER.warn("Could not resolve the database transaction id, so its resolution is disabled for this Session", e);
            databaseTransactionIdQuery = null;
        }
    }

    /**
     * Get the connection the Session holds, without the datasource-proxy wrapper, so the monitor queries are
     * neither logged nor counted as application statements.
     *
     * @return the connection of the Session, or {@code null} if the Session holds none, since the monitor never
     * acquires a connection on its own
     */
    private Connection physicalConnection() {
        LogicalConnectionImplementor logicalConnection = session.getJdbcCoordinator().getLogicalConnection();
        if (!logicalConnection.isPhysicallyConnected()) {
            return null;
        }
        Connection connection = logicalConnection.getPhysicalConnection();
        if (connection instanceof ProxyJdbcObject) {
            connection = (Connection) ((ProxyJdbcObject) connection).getTarget();
        }
        return connection;
    }

    private String databaseTransactionIdQuery() {
        if (!databaseTransactionIdQueryResolved) {
            databaseTransactionIdQuery = DatabaseTransactionIdQuery.of(session.getFactory().getJdbcServices().getDialect());
            databaseTransactionIdQueryResolved = true;
        }
        return databaseTransactionIdQuery;
    }

    /**
     * Describe the flush mode and the read-only mode of the Session. A Session that joins a JTA transaction can do it
     * from its own constructor, before its fields are initialized, so the unknown values are skipped.
     */
    private String sessionMode() {
        if (!(session instanceof SessionImplementor)) {
            return " (StatelessSession)";
        }
        SessionImplementor statefulSession = (SessionImplementor) session;
        try {
            FlushMode flushMode = statefulSession.getHibernateFlushMode();
            boolean readOnly = statefulSession.isDefaultReadOnly();
            if (flushMode == null) {
                return readOnly ? " with readOnly=true" : "";
            }
            return " with flushMode=" + flushMode + (readOnly ? " and readOnly=true" : "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * Find the first stack frames that don't belong to Hibernate, the Hypersistence Optimizer Session decorator,
     * the monitor, or the JDK, which are the application methods that started the transaction, e.g.:
     * {@code ForumService.readOnlyTransaction(ForumService.java:180) <- ForumService.findPost(ForumService.java:80)}.
     * <p>
     * The frames are formatted by hand, without the class loader and module prefix that
     * {@link StackTraceElement#toString()} adds on Java 9+ in JBoss (e.g., {@code deployment.forum.war//}).
     */
    private static String origin(int frameCount, List<String> excludedPackages) {
        String origin = Arrays.stream(new Throwable().getStackTrace())
            .filter(frame -> !isInfrastructure(frame.getClassName()))
            .filter(frame -> excludedPackages.stream().noneMatch(frame.getClassName()::startsWith))
            .limit(frameCount)
            .map(frame -> frame.getClassName() + "." + frame.getMethodName()
                          + "(" + frame.getFileName() + ":" + frame.getLineNumber() + ")")
            .collect(Collectors.joining(" <- "));
        return origin.isEmpty() ? "unknown" : origin;
    }

    private static boolean isInfrastructure(String className) {
        return className.startsWith("org.hibernate.")
               || className.startsWith("io.hypersistence.optimizer.")
               || className.startsWith(MONITOR_PACKAGE)
               // JBoss EJB views and interceptors, Undertow, Narayana, Artemis (MDB deliveries)
               || className.contains("$$$view")
               || className.startsWith("org.jboss.")
               || className.startsWith("org.wildfly.")
               || className.startsWith("io.undertow.")
               || className.startsWith("com.arjuna.")
               || className.startsWith("org.apache.activemq.")
               || className.startsWith("java.")
               || className.startsWith("javax.")
               || className.startsWith("jakarta.")
               || className.startsWith("jdk.")
               || className.startsWith("sun.");
    }
}
