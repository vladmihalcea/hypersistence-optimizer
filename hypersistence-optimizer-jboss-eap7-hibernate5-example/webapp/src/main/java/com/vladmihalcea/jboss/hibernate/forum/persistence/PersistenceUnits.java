package com.vladmihalcea.jboss.hibernate.forum.persistence;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.optimizer.TransactionEventHandler;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.config.JpaConfig;
import org.hibernate.SessionFactory;
import org.hibernate.Version;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.ejb.ConcurrencyManagement;
import javax.ejb.ConcurrencyManagementType;
import javax.ejb.Singleton;
import javax.ejb.Startup;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.persistence.EntityManagerFactory;
import javax.persistence.PersistenceUnit;

/**
 * <code>PersistenceUnits</code> gives access to the two persistence units that the JPA subsystem of JBoss EAP 7.4
 * deploys with its Hibernate ORM 5.3 ({@code META-INF/persistence.xml}):
 * <ul>
 *     <li>{@link #local()}: {@value #LOCAL}, the {@code java:jboss/datasources/ForumDS} local-tx DataSource with
 *     Hibernate resource-local (JDBC) transactions, whose boundaries the application sets (e.g., the command
 *     workflows),</li>
 *     <li>{@link #xa()}: {@value #XA}, the {@code java:jboss/datasources/ForumXADS} XA DataSource, whose
 *     EntityManagers join the JTA transactions of the container (EJB CMT, MDB deliveries), together with JMS.</li>
 * </ul>
 * Both use the Infinispan second-level cache, and each has its own Hibernate monitor. This startup Singleton starts
 * a Hypersistence Optimizer for each persistence unit when the application is deployed.
 * <p>
 * The bean-managed concurrency avoids the container write lock a Singleton takes on every method by default.
 *
 * @author Vlad Mihalcea
 */
@Singleton
@Startup
@ConcurrencyManagement(ConcurrencyManagementType.BEAN)
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class PersistenceUnits {

    private static final Logger LOGGER = LoggerFactory.getLogger(PersistenceUnits.class);

    public static final String LOCAL = "forum-local";

    public static final String XA = "forum-xa";

    @PersistenceUnit(unitName = LOCAL)
    private EntityManagerFactory localEntityManagerFactory;

    @PersistenceUnit(unitName = XA)
    private EntityManagerFactory xaEntityManagerFactory;

    private HypersistenceOptimizer localOptimizer;

    private HypersistenceOptimizer xaOptimizer;

    @PostConstruct
    public void start() {
        LOGGER.info(
            "JBoss deployed the [{}] and [{}] persistence units with Hibernate ORM {} on Java {}",
            LOCAL,
            XA,
            Version.getVersionString(),
            System.getProperty("java.version")
        );
        LOGGER.info(
            "The second-level cache region factories are [{}] for [{}] and [{}] for [{}]",
            regionFactory(local()),
            LOCAL,
            regionFactory(xa()),
            XA
        );
        clearCacheIfSchemaWasRecreated(local());
        localOptimizer = startHypersistenceOptimizer(localEntityManagerFactory);
        xaOptimizer = startHypersistenceOptimizer(xaEntityManagerFactory);
    }

    @PreDestroy
    public void stop() {
        close(xaOptimizer);
        close(localOptimizer);
    }

    public SessionFactory local() {
        return localEntityManagerFactory.unwrap(SessionFactory.class);
    }

    public SessionFactory xa() {
        return xaEntityManagerFactory.unwrap(SessionFactory.class);
    }

    public HibernateMonitor localMonitor() {
        return monitor(local());
    }

    public HibernateMonitor xaMonitor() {
        return monitor(xa());
    }

    public HypersistenceOptimizer localOptimizer() {
        return localOptimizer;
    }

    public HypersistenceOptimizer xaOptimizer() {
        return xaOptimizer;
    }

    public static HibernateMonitor monitor(SessionFactory sessionFactory) {
        return sessionFactory
            .unwrap(SessionFactoryImplementor.class)
            .getServiceRegistry()
            .requireService(HibernateMonitor.class);
    }

    /**
     * Start Hypersistence Optimizer for the given persistence unit. It scans the entity mappings and the
     * configuration right away, and its runtime checks are linked to the monitored transactions by the
     * {@link TransactionEventHandler}, which also logs the events.
     * <p>
     * The Optimizer decorates the SessionFactory when JBoss builds it (via its {@code SessionFactoryBuilderFactory}
     * service), so the runtime checks cover the container-managed EntityManagers too.
     *
     * @param entityManagerFactory EntityManagerFactory
     * @return Hypersistence Optimizer
     */
    public static HypersistenceOptimizer startHypersistenceOptimizer(EntityManagerFactory entityManagerFactory) {
        HibernateMonitor monitor = monitor(entityManagerFactory.unwrap(SessionFactory.class));
        return new HypersistenceOptimizer(
            new JpaConfig(entityManagerFactory)
                .setEventHandler(new TransactionEventHandler(monitor))
        );
    }

    /**
     * The Infinispan cluster outlives the deployment, so when the schema is recreated, its entries describe rows that
     * no longer exist, and, since the identifier sequences restart, they would be served as cache hits for the new
     * rows with the same identifiers. The same applies when the database is restored while the cache cluster runs.
     */
    private static void clearCacheIfSchemaWasRecreated(SessionFactory sessionFactory) {
        Object schemaAction = sessionFactory.getProperties().get(AvailableSettings.HBM2DDL_AUTO);
        boolean cacheEnabled = sessionFactory.getSessionFactoryOptions().isSecondLevelCacheEnabled();
        if (cacheEnabled && schemaAction != null && schemaAction.toString().startsWith("create")) {
            sessionFactory.getCache().evictAllRegions();
            LOGGER.info("The database schema was recreated ({}), so the second-level cache was cleared", schemaAction);
        }
    }

    private static String regionFactory(SessionFactory sessionFactory) {
        return sessionFactory.unwrap(SessionFactoryImplementor.class).getCache().getRegionFactory().getClass().getName();
    }

    private static void close(HypersistenceOptimizer optimizer) {
        if (optimizer != null) {
            optimizer.close();
        }
    }
}
