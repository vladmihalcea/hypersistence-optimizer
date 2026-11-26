package com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard;

import com.codahale.metrics.Metric;
import com.codahale.metrics.Reservoir;

/**
 * <code>ReservoirFactory</code> defines how a Dropwizard reservoir is allocated to a specific Metric.
 *
 * @author Vlad Mihalcea
 */
public interface ReservoirFactory {

    /**
     * Create new reservoir for the given metric name.
     *
     * @param metricClass metrics class
     * @param metricName  metrics name
     * @return metrics specific reservoir
     */
    Reservoir newInstance(Class<? extends Metric> metricClass, String metricName);
}
