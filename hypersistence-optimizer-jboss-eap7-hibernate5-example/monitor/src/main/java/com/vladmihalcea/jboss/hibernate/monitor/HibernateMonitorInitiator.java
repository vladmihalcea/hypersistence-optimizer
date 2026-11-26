package com.vladmihalcea.jboss.hibernate.monitor;

import org.hibernate.boot.registry.StandardServiceInitiator;
import org.hibernate.service.spi.ServiceRegistryImplementor;

import java.util.Map;

/**
 * <code>HibernateMonitorInitiator</code> creates the {@link HibernateMonitor} service the first time
 * a monitoring component requests it from the {@code StandardServiceRegistry}.
 *
 * @author Vlad Mihalcea
 */
public class HibernateMonitorInitiator implements StandardServiceInitiator<HibernateMonitor> {

    public static final HibernateMonitorInitiator INSTANCE = new HibernateMonitorInitiator();

    @Override
    public Class<HibernateMonitor> getServiceInitiated() {
        return HibernateMonitor.class;
    }

    @Override
    public HibernateMonitor initiateService(@SuppressWarnings("rawtypes") Map configurationValues, ServiceRegistryImplementor registry) {
        return new HibernateMonitor();
    }
}
