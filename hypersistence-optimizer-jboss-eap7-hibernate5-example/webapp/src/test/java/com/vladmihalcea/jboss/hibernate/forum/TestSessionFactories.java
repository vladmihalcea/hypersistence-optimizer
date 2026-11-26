package com.vladmihalcea.jboss.hibernate.forum;

import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorSettings;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hsqldb.jdbc.JDBCDataSource;

import javax.persistence.Persistence;
import java.util.HashMap;
import java.util.Map;

/**
 * Bootstraps the {@code forum-local} persistence unit of the same {@code META-INF/persistence.xml} JBoss deploys,
 * except for the DataSource, which is an HSQLDB in-memory database, and the second-level cache, which is disabled,
 * so the unit tests need neither JBoss nor the Infinispan cluster.
 *
 * @author Vlad Mihalcea
 */
public final class TestSessionFactories {

    private TestSessionFactories() {
    }

    public static SessionFactory local(String databaseName) {
        JDBCDataSource dataSource = new JDBCDataSource();
        dataSource.setUrl("jdbc:hsqldb:mem:" + databaseName);
        dataSource.setUser("sa");
        dataSource.setPassword("");

        Map<String, Object> settings = new HashMap<>();
        settings.put(AvailableSettings.JPA_NON_JTA_DATASOURCE, dataSource);
        settings.put(AvailableSettings.DIALECT, "org.hibernate.dialect.HSQLDialect");
        settings.put(AvailableSettings.USE_SECOND_LEVEL_CACHE, false);
        settings.put(MonitorSettings.UNIQUE_NAME, databaseName);
        settings.put(MonitorSettings.METRICS_LOG_REPORTER_MILLIS, 0);
        settings.put(MonitorSettings.METRICS_JMX_ENABLED, false);
        return Persistence
            .createEntityManagerFactory(PersistenceUnits.LOCAL, settings)
            .unwrap(SessionFactory.class);
    }
}
