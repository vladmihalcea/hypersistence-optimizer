package com.vladmihalcea.jboss.hibernate.monitor;

import com.codahale.metrics.MetricRegistry;
import com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Post;
import com.vladmihalcea.jboss.hibernate.monitor.domain.PostComment;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Tag;
import com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.DropwizardMetrics;
import com.vladmihalcea.jboss.hibernate.monitor.statistics.TransactionStatisticsFactory;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.MonitoringTransactionCoordinatorBuilder;
import com.vladmihalcea.jboss.hibernate.monitor.util.LogCapture;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.internal.StatisticsInitiator;
import org.postgresql.ds.PGSimpleDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.persistence.EntityManager;
import javax.persistence.EntityManagerFactory;
import javax.persistence.EntityTransaction;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Bootstraps a Hibernate 5.3 SessionFactory with the monitor enabled through the same settings used by the
 * JBoss application, except that the DataSource is the local PostgreSQL {@code high_performance_java_persistence}
 * database (the one the Hypersistence Optimizer test cases use) instead of the container one.
 * <p>
 * The tests use the JPA {@link EntityManager}, like the JBoss application, whose EJBs get it injected by the
 * container ({@code @PersistenceContext}), and unwrap the Hibernate {@code Session} only when they need its API. In
 * Hibernate 5.3, the {@code SessionFactory} is the {@link EntityManagerFactory}.
 *
 * @author Vlad Mihalcea
 */
public abstract class AbstractMonitorTest {

    protected Logger LOGGER = LoggerFactory.getLogger(getClass());

    protected EntityManagerFactory entityManagerFactory;

    protected LogCapture logs;

    @BeforeEach
    public void init() {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setDatabaseName("high_performance_java_persistence");
        dataSource.setServerName("localhost");
        dataSource.setUser("postgres");
        dataSource.setPassword("admin");

        Map<String, Object> settings = new HashMap<>();
        settings.put(AvailableSettings.CONNECTION_PROVIDER, MonitoringConnectionProvider.class.getName());
        settings.put(AvailableSettings.DATASOURCE, dataSource);
        settings.put(AvailableSettings.DIALECT, "org.hibernate.dialect.PostgreSQL95Dialect");
        settings.put(AvailableSettings.TRANSACTION_COORDINATOR_STRATEGY, MonitoringTransactionCoordinatorBuilder.class.getName());
        settings.put(AvailableSettings.GENERATE_STATISTICS, true);
        settings.put(StatisticsInitiator.STATS_BUILDER, TransactionStatisticsFactory.class.getName());
        settings.put(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        settings.put(AvailableSettings.STATEMENT_BATCH_SIZE, 5);
        settings.put(AvailableSettings.ORDER_INSERTS, true);
        settings.put(MonitorSettings.UNIQUE_NAME, getClass().getSimpleName());
        settings.put(MonitorSettings.METRICS_LOG_REPORTER_MILLIS, 0);
        settings.put(MonitorSettings.DB_TRANSACTION_ID_RESOLVE, true);
        additionalSettings(settings);

        StandardServiceRegistry serviceRegistry = new StandardServiceRegistryBuilder()
            .applySettings(settings)
            .build();
        try {
            entityManagerFactory = new MetadataSources(serviceRegistry)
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
    public void destroy() {
        if (logs != null) {
            logs.close();
        }
        if (entityManagerFactory != null) {
            entityManagerFactory.close();
        }
    }

    protected void additionalSettings(Map<String, Object> settings) {
    }

    protected <T> T doInJPA(Function<EntityManager, T> function) {
        EntityManager entityManager = entityManagerFactory.createEntityManager();
        EntityTransaction transaction = null;
        try {
            transaction = entityManager.getTransaction();
            transaction.begin();
            T result = function.apply(entityManager);
            transaction.commit();
            return result;
        } catch (RuntimeException e) {
            if (transaction != null && transaction.isActive()) {
                transaction.rollback();
            }
            throw e;
        } finally {
            entityManager.close();
        }
    }

    protected void doInJPA(Consumer<EntityManager> consumer) {
        doInJPA(entityManager -> {
            consumer.accept(entityManager);
            return null;
        });
    }

    protected HibernateMonitor monitor() {
        return entityManagerFactory
            .unwrap(SessionFactoryImplementor.class)
            .getServiceRegistry()
            .requireService(HibernateMonitor.class);
    }

    protected MetricRegistry metricRegistry() {
        return ((DropwizardMetrics) monitor().getMetrics()).getMetricRegistry();
    }
}
