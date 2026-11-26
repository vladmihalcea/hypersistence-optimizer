package com.vladmihalcea.jboss.hibernate.monitor.metric;

import com.vladmihalcea.jboss.hibernate.monitor.lifecycle.LifeCycleCallback;

import java.util.function.LongSupplier;

/**
 * <code>Metrics</code> defines the basic Metrics behavior. Compared to the FlexyPool Metrics, it also
 * supports gauges, which are used to expose the Hibernate {@link org.hibernate.stat.Statistics} counters.
 *
 * @author Vlad Mihalcea
 */
public interface Metrics extends LifeCycleCallback {

    /**
     * Get histogram
     *
     * @param name histogram name
     * @return Histogram
     */
    Histogram histogram(String name);

    /**
     * Get timer
     *
     * @param name timer name
     * @return Timer
     */
    Timer timer(String name);

    /**
     * Register a gauge whose value is read every time the metrics are reported.
     * If a gauge with the same name exists already, it's replaced.
     *
     * @param name          gauge name
     * @param valueSupplier gauge value supplier
     */
    void gauge(String name, LongSupplier valueSupplier);
}
