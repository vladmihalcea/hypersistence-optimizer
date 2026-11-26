package com.vladmihalcea.jboss.hibernate.monitor.metric;

/**
 * <code>Histogram</code> defines the basic Histogram behavior.
 *
 * @author Vlad Mihalcea
 */
public interface Histogram {

    /**
     * Update the histogram with the given snapshot value
     *
     * @param value snapshot value
     */
    void update(long value);
}
