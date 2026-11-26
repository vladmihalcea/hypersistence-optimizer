package com.vladmihalcea.jboss.hibernate.monitor.metric;

import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;

/**
 * <code>MetricsFactory</code> - Metrics Configuration based factory
 *
 * @author Vlad Mihalcea
 */
public interface MetricsFactory {

    /**
     * Creates a new metrics instance for the given configuration.
     *
     * @param configuration configuration
     * @return metrics instance
     */
    Metrics newInstance(MonitorConfiguration configuration);
}
