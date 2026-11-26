package com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.Slf4jReporter;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/**
 * <code>Slf4jMetricReporter</code> - Slf4j Metric Reporter
 *
 * @author Vlad Mihalcea
 */
public class Slf4jMetricReporter implements MetricsLifeCycleCallback {

    private static final Logger LOGGER = LoggerFactory.getLogger(DropwizardMetrics.class);

    private Slf4jReporter slf4jReporter;

    private long metricLogReporterMillis;

    /**
     * Create a Log Reporter and activate it if the metricLogReporterMillis property is greater than zero.
     *
     * @param configuration  configuration
     * @param metricRegistry metric registry
     * @return {@link Slf4jMetricReporter}
     */
    @Override
    public Slf4jMetricReporter init(MonitorConfiguration configuration, MetricRegistry metricRegistry) {
        metricLogReporterMillis = configuration.getMetricLogReporterMillis();
        if (metricLogReporterMillis > 0) {
            this.slf4jReporter = Slf4jReporter
                .forRegistry(metricRegistry)
                .outputTo(LOGGER)
                .convertDurationsTo(TimeUnit.MILLISECONDS)
                .convertRatesTo(TimeUnit.SECONDS)
                .build();
        }
        return this;
    }

    /**
     * Start Log Reporter
     */
    @Override
    public void start() {
        if (slf4jReporter != null) {
            slf4jReporter.start(metricLogReporterMillis, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Stop Log Reporter
     */
    @Override
    public void stop() {
        if (slf4jReporter != null) {
            slf4jReporter.stop();
        }
    }
}
