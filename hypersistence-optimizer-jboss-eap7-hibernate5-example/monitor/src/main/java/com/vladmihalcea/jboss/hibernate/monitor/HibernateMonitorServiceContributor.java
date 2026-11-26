package com.vladmihalcea.jboss.hibernate.monitor;

import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.service.spi.ServiceContributor;

/**
 * <code>HibernateMonitorServiceContributor</code> is discovered by Hibernate via the Java {@link java.util.ServiceLoader}
 * ({@code META-INF/services/org.hibernate.service.spi.ServiceContributor}) and registers the
 * {@link HibernateMonitorInitiator}, so the monitor needs no programmatic bootstrap changes.
 *
 * @author Vlad Mihalcea
 */
public class HibernateMonitorServiceContributor implements ServiceContributor {

    @Override
    public void contribute(StandardServiceRegistryBuilder serviceRegistryBuilder) {
        serviceRegistryBuilder.addInitiator(HibernateMonitorInitiator.INSTANCE);
    }
}
