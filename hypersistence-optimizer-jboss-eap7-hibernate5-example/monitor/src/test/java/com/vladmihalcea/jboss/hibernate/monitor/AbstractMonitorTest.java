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
import com.ibm.db2.jcc.DB2SimpleDataSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.persistence.EntityManager;
import javax.persistence.EntityManagerFactory;
import javax.persistence.EntityTransaction;
import javax.sql.DataSource;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Bootstraps a Hibernate 5.3 SessionFactory with the monitor enabled through the same settings used by the
 * JBoss application, except that the DataSource is the local PostgreSQL {@code high_performance_java_persistence}
 * database (the one the Hypersistence Optimizer test cases use) instead of the container one.
 * <p>
 * With {@code -Dmonitor.database=db2}, the DataSource is the {@code APPDB} database of the Db2 Community Edition
 * container of {@code docker-compose.yml} ({@code localhost:50000}, {@code db2inst1}/{@code admin}).
 * <p>
 * The tests use the JPA {@link EntityManager}, like the JBoss application, whose EJBs get it injected by the
 * container ({@code @PersistenceContext}), and unwrap the Hibernate {@code Session} only when they need its API. In
 * Hibernate 5.3, the {@code SessionFactory} is the {@link EntityManagerFactory}.
 *
 * @author Vlad Mihalcea
 */
public abstract class AbstractMonitorTest {

    /**
     * The database of the tests, selected by the {@code monitor.database} system property.
     */
    public enum Database {
        POSTGRESQL("org.hibernate.dialect.PostgreSQL95Dialect") {
            @Override
            public DataSource dataSource() {
                PGSimpleDataSource dataSource = new PGSimpleDataSource();
                dataSource.setDatabaseName("high_performance_java_persistence");
                dataSource.setServerName("localhost");
                dataSource.setUser("postgres");
                dataSource.setPassword("admin");
                return dataSource;
            }
        },
        DB2("org.hibernate.dialect.DB297Dialect") {
            @Override
            public DataSource dataSource() {
                DB2SimpleDataSource dataSource = new DB2SimpleDataSource();
                dataSource.setServerName("localhost");
                dataSource.setPortNumber(50000);
                dataSource.setDatabaseName("APPDB");
                dataSource.setDriverType(4);
                dataSource.setUser("db2inst1");
                dataSource.setPassword("admin");
                return dataSource;
            }
        };

        private final String dialect;

        Database(String dialect) {
            this.dialect = dialect;
        }

        public abstract DataSource dataSource();

        public String getDialect() {
            return dialect;
        }

        public static Database current() {
            return valueOf(System.getProperty("monitor.database", "postgresql").trim().toUpperCase());
        }
    }

    protected Logger LOGGER = LoggerFactory.getLogger(getClass());

    protected final Database database = Database.current();

    protected EntityManagerFactory entityManagerFactory;

    protected LogCapture logs;

    @BeforeEach
    public void init() {
        Map<String, Object> settings = new HashMap<>();
        settings.put(AvailableSettings.CONNECTION_PROVIDER, MonitoringConnectionProvider.class.getName());
        settings.put(AvailableSettings.DATASOURCE, database.dataSource());
        settings.put(AvailableSettings.DIALECT, database.getDialect());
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
