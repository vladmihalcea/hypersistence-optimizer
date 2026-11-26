package com.vladmihalcea.jboss.hibernate.monitor.lifecycle;

/**
 * <code>LifeCycleCallback</code> defines the start and stop hooks of a monitoring component,
 * the same way FlexyPool does it.
 *
 * @author Vlad Mihalcea
 */
public interface LifeCycleCallback {

    /**
     * Start the component.
     */
    void start();

    /**
     * Stop the component.
     */
    void stop();
}
