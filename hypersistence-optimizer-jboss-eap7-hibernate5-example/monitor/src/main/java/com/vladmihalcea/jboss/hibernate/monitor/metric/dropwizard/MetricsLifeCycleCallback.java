package com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard;

import com.codahale.metrics.MetricRegistry;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;
import com.vladmihalcea.jboss.hibernate.monitor.lifecycle.LifeCycleCallback;

/**
 * <code>MetricsLifeCycleCallback</code> allows you to add lifecycle event handlers
 * to Dropwizard Metrics.
 *
 * @author Vlad Mihalcea
 */
public interface MetricsLifeCycleCallback extends LifeCycleCallback {

    /**
     * Init callback for the given metric registry.
     *
     * @param configuration  configuration
     * @param metricRegistry metric registry
     * @return MetricsLifeCycleCallback
     */
    MetricsLifeCycleCallback init(MonitorConfiguration configuration, MetricRegistry metricRegistry);
}
