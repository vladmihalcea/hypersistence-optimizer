package com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard;

import com.codahale.metrics.ExponentiallyDecayingReservoir;
import com.codahale.metrics.Gauge;
import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.UniformReservoir;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorConfiguration;
import com.vladmihalcea.jboss.hibernate.monitor.metric.AbstractMetrics;
import com.vladmihalcea.jboss.hibernate.monitor.metric.Histogram;
import com.vladmihalcea.jboss.hibernate.monitor.metric.MetricsFactory;
import com.vladmihalcea.jboss.hibernate.monitor.metric.Timer;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.function.LongSupplier;

/**
 * <code>DropwizardMetrics</code> extends the {@link AbstractMetrics} class and configures the Dropwizard
 * {@link MetricRegistry}. By default, the {@link com.codahale.metrics.Slf4jReporter} is used for logging metrics data.
 * If the Jmx is enabled, a {@link com.codahale.metrics.jmx.JmxReporter} will also be added.
 * <br>
 * This class implements the {@link com.vladmihalcea.jboss.hibernate.monitor.lifecycle.LifeCycleCallback} interface
 * so it can start/stop the metrics reports.
 *
 * @author Vlad Mihalcea
 */
public class DropwizardMetrics extends AbstractMetrics {

    /**
     * The ReservoirMetricsFactory takes a {@link ReservoirFactory} and supplies it to the DropwizardMetrics instance.
     */
    public static class ReservoirMetricsFactory implements MetricsFactory {

        private final ReservoirFactory reservoirFactory;

        /**
         * Init constructor
         *
         * @param reservoirFactory reservoir factory
         */
        public ReservoirMetricsFactory(ReservoirFactory reservoirFactory) {
            this.reservoirFactory = reservoirFactory;
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public DropwizardMetrics newInstance(MonitorConfiguration configuration) {
            return new DropwizardMetrics(configuration, reservoirFactory);
        }
    }

    /**
     * Singleton factory object reference
     */
    public static final MetricsFactory FACTORY = new ReservoirMetricsFactory(
        (metricClass, metricName) -> new ExponentiallyDecayingReservoir()
    );

    public static final MetricsFactory UNIFORM_RESERVOIR_FACTORY = new ReservoirMetricsFactory(
        (metricClass, metricName) -> new UniformReservoir()
    );

    private final MetricRegistry metricRegistry;

    private final ReservoirFactory reservoirFactory;

    private final Collection<MetricsLifeCycleCallback> callbacks = new LinkedHashSet<>();

    /**
     * Init constructor
     *
     * @param configuration    configuration
     * @param metricRegistry   metric registry
     * @param reservoirFactory reservoir factory
     * @param callbacks        life cycle callbacks
     */
    public DropwizardMetrics(MonitorConfiguration configuration,
                             MetricRegistry metricRegistry,
                             ReservoirFactory reservoirFactory,
                             MetricsLifeCycleCallback... callbacks) {
        super(configuration);
        this.metricRegistry = metricRegistry;
        this.reservoirFactory = reservoirFactory;
        this.callbacks.add(new Slf4jMetricReporter().init(configuration, metricRegistry));
        this.callbacks.add(new JmxMetricReporter().init(configuration, metricRegistry));
        for (MetricsLifeCycleCallback callback : callbacks) {
            this.callbacks.add(callback.init(configuration, metricRegistry));
        }
    }

    /**
     * Init constructor
     *
     * @param configuration    configuration
     * @param reservoirFactory reservoir factory
     * @param callbacks        life cycle callbacks
     */
    public DropwizardMetrics(MonitorConfiguration configuration,
                             ReservoirFactory reservoirFactory,
                             MetricsLifeCycleCallback... callbacks) {
        this(configuration, new MetricRegistry(), reservoirFactory, callbacks);
    }

    /**
     * Get the underlying Dropwizard {@link MetricRegistry}.
     *
     * @return metric registry
     */
    public MetricRegistry getMetricRegistry() {
        return metricRegistry;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Histogram histogram(String name) {
        com.codahale.metrics.Histogram histogram = new com.codahale.metrics.Histogram(
            reservoirFactory.newInstance(com.codahale.metrics.Histogram.class, name)
        );
        return new DropwizardHistogram(metricRegistry.register(name, histogram));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Timer timer(String name) {
        com.codahale.metrics.Timer timer = new com.codahale.metrics.Timer(
            reservoirFactory.newInstance(com.codahale.metrics.Timer.class, name)
        );
        return new DropwizardTimer(metricRegistry.register(name, timer));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void gauge(String name, LongSupplier valueSupplier) {
        metricRegistry.remove(name);
        metricRegistry.register(name, (Gauge<Long>) valueSupplier::getAsLong);
    }

    /**
     * Start metrics reports.
     */
    @Override
    public void start() {
        for (MetricsLifeCycleCallback callback : callbacks) {
            callback.start();
        }
    }

    /**
     * Stop metrics reports.
     */
    @Override
    public void stop() {
        for (MetricsLifeCycleCallback callback : callbacks) {
            callback.stop();
        }
    }
}
