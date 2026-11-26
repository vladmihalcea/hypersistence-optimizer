package com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.jmx.JmxReporter;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;

import java.util.concurrent.TimeUnit;

/**
 * <code>JmxMetricReporter</code> - Jmx Metric Reporter
 * <p>
 * The MBeans are registered in the platform MBeanServer, which, in JBoss, is the server MBeanServer,
 * so the metrics are visible in JConsole/VisualVM under the
 * {@code com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.JmxMetricReporter.<uniqueName>} domain.
 *
 * @author Vlad Mihalcea
 */
public class JmxMetricReporter implements MetricsLifeCycleCallback {

    private JmxReporter jmxReporter;

    /**
     * The JMX Reporter is activated only if the jmxEnabled property is set.
     *
     * @param configuration  configuration
     * @param metricRegistry metric registry
     * @return {@link JmxMetricReporter}
     */
    @Override
    public JmxMetricReporter init(MonitorConfiguration configuration, MetricRegistry metricRegistry) {
        if (configuration.isJmxEnabled()) {
            jmxReporter = JmxReporter
                .forRegistry(metricRegistry)
                .inDomain(getClass().getName() + "." + configuration.getUniqueName())
                .convertDurationsTo(TimeUnit.MILLISECONDS)
                .build();
        }
        return this;
    }

    /**
     * Start JMX Reporter
     */
    @Override
    public void start() {
        if (jmxReporter != null) {
            jmxReporter.start();
        }
    }

    /**
     * Stop JMX Reporter
     */
    @Override
    public void stop() {
        if (jmxReporter != null) {
            jmxReporter.stop();
        }
    }
}
