package com.vladmihalcea.jboss.hibernate.monitor.metric;

import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;

/**
 * <code>AbstractMetrics</code> implements the {@link Metrics} interface and
 * adds the Configuration property.
 *
 * @author Vlad Mihalcea
 */
public abstract class AbstractMetrics implements Metrics {

    private final MonitorConfiguration configuration;

    /**
     * Create {@link AbstractMetrics} from the given {@link MonitorConfiguration}
     *
     * @param configuration configuration
     */
    protected AbstractMetrics(MonitorConfiguration configuration) {
        this.configuration = configuration;
    }

    /**
     * Get {@link MonitorConfiguration}
     *
     * @return configuration
     */
    public MonitorConfiguration getConfiguration() {
        return configuration;
    }
}
