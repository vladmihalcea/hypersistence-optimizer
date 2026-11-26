package com.vladmihalcea.jboss.hibernate.monitor.jta;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.arjuna.ats.arjuna.common.ObjectStoreEnvironmentBean;
import com.arjuna.common.internal.util.propertyservice.BeanPopulator;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorSettings;
import com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Post;
import com.vladmihalcea.jboss.hibernate.monitor.domain.PostComment;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Tag;
import com.vladmihalcea.jboss.hibernate.monitor.statistics.TransactionStatisticsFactory;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.MonitoringTransactionCoordinatorBuilder;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.SessionMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import com.vladmihalcea.jboss.hibernate.monitor.util.LogCapture;
import com.vladmihalcea.jboss.hibernate.monitor.util.NarayanaTransactionalDataSource;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.transaction.jta.platform.internal.JBossStandAloneJtaPlatform;
import org.hibernate.stat.internal.StatisticsInitiator;
import org.hsqldb.jdbc.pool.JDBCXADataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import javax.transaction.RollbackException;
import javax.transaction.Status;
import javax.transaction.TransactionManager;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the monitor with JTA transactions: Hibernate 5.3 uses its {@link JBossStandAloneJtaPlatform} with a standalone
 * Narayana, the transaction manager of JBoss EAP 7.4, and XA connections enlisted by Narayana, so the Sessions join
 * the JTA transactions the same way they join the EJB container-managed transactions in JBoss.
 *
 * @author Vlad Mihalcea
 */
public class JtaMonitorTest {

    private static TransactionManager transactionManager;

    private SessionFactory sessionFactory;

    private LogCapture logs;

    @BeforeAll
    public static void initNarayana() {
        String objectStore = "target/narayana";
        BeanPopulator.getDefaultInstance(ObjectStoreEnvironmentBean.class).setObjectStoreDir(objectStore);
        BeanPopulator.getNamedInstance(ObjectStoreEnvironmentBean.class, "communicationStore").setObjectStoreDir(objectStore);
        BeanPopulator.getNamedInstance(ObjectStoreEnvironmentBean.class, "stateStore").setObjectStoreDir(objectStore);
        // the same singleton the JBossStandAloneJtaPlatform looks up
        transactionManager = com.arjuna.ats.jta.TransactionManager.transactionManager();
    }

    @BeforeEach
    public void init() throws SQLException {
        JDBCXADataSource xaDataSource = new JDBCXADataSource();
        xaDataSource.setUrl("jdbc:hsqldb:mem:jta");
        xaDataSource.setUser("sa");
        xaDataSource.setPassword("");

        Map<String, Object> settings = new HashMap<>();
        settings.put(AvailableSettings.CONNECTION_PROVIDER, MonitoringConnectionProvider.class.getName());
        settings.put(AvailableSettings.DATASOURCE, new NarayanaTransactionalDataSource(xaDataSource));
        settings.put(AvailableSettings.TRANSACTION_COORDINATOR_STRATEGY, MonitoringTransactionCoordinatorBuilder.class.getName());
        settings.put(MonitorSettings.TRANSACTION_COORDINATOR, "jta");
        settings.put(AvailableSettings.JTA_PLATFORM, JBossStandAloneJtaPlatform.class.getName());
        settings.put(AvailableSettings.CURRENT_SESSION_CONTEXT_CLASS, "jta");
        settings.put(AvailableSettings.GENERATE_STATISTICS, true);
        settings.put(StatisticsInitiator.STATS_BUILDER, TransactionStatisticsFactory.class.getName());
        settings.put(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        settings.put(MonitorSettings.UNIQUE_NAME, getClass().getSimpleName());
        settings.put(MonitorSettings.METRICS_LOG_REPORTER_MILLIS, 0);
        settings.put(MonitorSettings.METRICS_JMX_ENABLED, false);
        settings.put(MonitorSettings.DB_TRANSACTION_ID_RESOLVE, true);

        StandardServiceRegistry serviceRegistry = new StandardServiceRegistryBuilder()
            .applySettings(settings)
            .build();
        try {
            sessionFactory = new MetadataSources(serviceRegistry)
                .addAnnotatedClass(Post.class)
                .addAnnotatedClass(PostComment.class)
                .addAnnotatedClass(Tag.class)
                .buildMetadata()
                .buildSessionFactory();
        } catch (RuntimeException e) {
            StandardServiceRegistryBuilder.destroy(serviceRegistry);
            throw e;
        }
        logs = new LogCapture();
    }

    @AfterEach
    public void destroy() throws Exception {
        if (transactionManager.getStatus() != Status.STATUS_NO_TRANSACTION) {
            transactionManager.rollback();
        }
        if (logs != null) {
            logs.close();
        }
        if (sessionFactory != null) {
            sessionFactory.close();
        }
    }

    @Test
    public void testTheCurrentSessionJoinsTheJtaTransaction() throws Exception {
        transactionManager.begin();
        Session session = sessionFactory.getCurrentSession();
        session.persist(new Tag().setName("jta"));
        assertSame(session, sessionFactory.getCurrentSession());
        String txId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
        assertNotNull(txId);
        transactionManager.commit();

        // the JTA-bound Session is closed when the transaction completes
        assertFalse(session.isOpen());
        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));
        assertEquals(Collections.singletonList("jta"), tagNames());

        String start = single(logs.events(SessionMonitor.class, "Transaction [" + txId + "] started by")).getFormattedMessage();
        assertTrue(start.contains("within JTA transaction [0:"), start);
        assertTrue(start.contains(getClass().getName() + ".testTheCurrentSessionJoinsTheJtaTransaction"), start);
        String summary = single(logs.events(SessionMonitor.class, "Transaction [" + txId + "] committed after")).getFormattedMessage();
        assertTrue(summary.contains("inserted=1"), summary);
        assertTrue(summary.contains("jtaTxId=0:"), summary);
        // resolved right after the INSERT, since JTA releases the connection after every statement
        assertTrue(summary.matches(".*dbTxId=\\d+.*"), summary);
        assertTrue(logs.events(SessionMonitor.class, "was closed while transaction").isEmpty());
    }

    @Test
    public void testTransactionWithoutStatementsAcquiresNoConnection() throws Exception {
        transactionManager.begin();
        Session session = sessionFactory.getCurrentSession();
        // e.g., a read-only transaction served by the second-level cache
        assertTrue(session.isJoinedToTransaction());
        String txId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
        transactionManager.commit();

        // the database transaction id resolution must not borrow a connection at the end of the transaction
        String summary = single(logs.events(SessionMonitor.class, "Transaction [" + txId + "] committed after")).getFormattedMessage();
        assertTrue(summary.contains("sql=[statements=0"), summary);
        assertTrue(summary.contains("connections=0"), summary);
    }

    @Test
    public void testRollbackDiscardsTheChanges() throws Exception {
        transactionManager.begin();
        sessionFactory.getCurrentSession().persist(new Tag().setName("rolled-back"));
        sessionFactory.getCurrentSession().flush();
        String txId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
        transactionManager.rollback();

        assertEquals(Collections.emptyList(), tagNames());
        single(logs.events(SessionMonitor.class, "Transaction [" + txId + "] rolled back after"));
        String persistenceContext = single(logs.events(SessionMonitor.class, "Transaction [" + txId + "] rolled back:")).getFormattedMessage();
        assertTrue(persistenceContext.contains("name=rolled-back"), persistenceContext);
    }

    @Test
    public void testFlushFailureRollsBackTheJtaTransaction() throws Exception {
        inTransaction(() -> {
            sessionFactory.getCurrentSession().persist(new Tag().setName("duplicate"));
            return null;
        });

        transactionManager.begin();
        sessionFactory.getCurrentSession().persist(new Tag().setName("duplicate"));
        String txId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
        // the commit-time flush, run by the Hibernate synchronization, fails, so Narayana rolls back
        assertThrows(RollbackException.class, transactionManager::commit);

        assertEquals(Collections.singletonList("duplicate"), tagNames());
        String summary = single(logs.events(SessionMonitor.class, "Transaction [" + txId + "] rolled back after")).getFormattedMessage();
        assertTrue(summary.contains("failed=1"), summary);
        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));
    }

    @Test
    public void testSuspendedTransactionIsIndependentOfTheOuterOne() throws Exception {
        transactionManager.begin();
        sessionFactory.getCurrentSession().persist(new Tag().setName("outer"));
        String outerTxId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);

        // REQUIRES_NEW: the outer transaction is suspended while the inner one runs
        javax.transaction.Transaction outerTransaction = transactionManager.suspend();
        transactionManager.begin();
        Session innerSession = sessionFactory.getCurrentSession();
        innerSession.persist(new Tag().setName("inner"));
        String innerTxId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
        assertNotEquals(outerTxId, innerTxId);
        transactionManager.commit();
        transactionManager.resume(outerTransaction);

        assertEquals(outerTxId, MDC.get(TransactionContext.MDC_TRANSACTION_ID));
        assertNotSame(innerSession, sessionFactory.getCurrentSession());
        transactionManager.rollback();

        assertEquals(Collections.singletonList("inner"), tagNames());
        single(logs.events(SessionMonitor.class, "Transaction [" + innerTxId + "] committed after"));
        single(logs.events(SessionMonitor.class, "Transaction [" + outerTxId + "] rolled back after"));
    }

    @Test
    public void testRollbackOnlyTransactionIsReportedAsRolledBack() throws Exception {
        transactionManager.begin();
        sessionFactory.getCurrentSession().persist(new Tag().setName("rollback-only"));
        String txId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
        // e.g., an EJB called setRollbackOnly, or a system exception marked the container transaction
        transactionManager.setRollbackOnly();
        assertEquals(Status.STATUS_MARKED_ROLLBACK, transactionManager.getStatus());

        assertThrows(RollbackException.class, transactionManager::commit);

        assertEquals(Collections.emptyList(), tagNames());
        single(logs.events(SessionMonitor.class, "Transaction [" + txId + "] rolled back after"));
        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));
    }

    private List<String> tagNames() throws Exception {
        return inTransaction(() -> sessionFactory.getCurrentSession()
            .createQuery("select t.name from Tag t order by t.name", String.class)
            .getResultList()
        );
    }

    private <T> T inTransaction(Callable<T> callable) throws Exception {
        transactionManager.begin();
        try {
            T result = callable.call();
            transactionManager.commit();
            return result;
        } catch (Exception e) {
            if (transactionManager.getStatus() != Status.STATUS_NO_TRANSACTION) {
                transactionManager.rollback();
            }
            throw e;
        }
    }

    private static <T> T single(List<T> elements) {
        assertEquals(1, elements.size(), elements.toString());
        return elements.get(0);
    }
}
