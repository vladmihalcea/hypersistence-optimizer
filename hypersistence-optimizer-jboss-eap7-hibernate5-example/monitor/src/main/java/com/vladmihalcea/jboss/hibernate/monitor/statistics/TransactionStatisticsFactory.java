package com.vladmihalcea.jboss.hibernate.monitor.statistics;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.spi.StatisticsFactory;
import org.hibernate.stat.spi.StatisticsImplementor;

/**
 * <code>TransactionStatisticsFactory</code> builds the {@link TransactionStatistics} and exposes the
 * SessionFactory statistics as Dropwizard gauges. Enable it with:
 * <pre>
 * hibernate.generate_statistics=true
 * hibernate.stats.factory=com.vladmihalcea.jboss.hibernate.monitor.statistics.TransactionStatisticsFactory
 * </pre>
 *
 * @author Vlad Mihalcea
 */
public class TransactionStatisticsFactory implements StatisticsFactory {

    @Override
    public StatisticsImplementor buildStatistics(SessionFactoryImplementor sessionFactory) {
        HibernateMonitor monitor = sessionFactory.getServiceRegistry().requireService(HibernateMonitor.class);
        TransactionStatistics statistics = new TransactionStatistics(sessionFactory, monitor);
        monitor.registerStatisticsGauges(statistics);
        return statistics;
    }
}
