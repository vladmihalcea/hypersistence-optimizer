package com.vladmihalcea.jboss.hibernate.monitor.util;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * <code>LogCapture</code> records the log events, together with the MDC entries
 * that were active when each event was created.
 *
 * @author Vlad Mihalcea
 */
public class LogCapture implements AutoCloseable {

    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>() {
        @Override
        protected void append(ILoggingEvent event) {
            // Logback copies the MDC lazily, so we take the snapshot before the MDC changes
            event.prepareForDeferredProcessing();
            super.append(event);
        }
    };

    public LogCapture() {
        appender.start();
        rootLogger.addAppender(appender);
    }

    public synchronized List<ILoggingEvent> events() {
        return new ArrayList<>(appender.list);
    }

    public List<ILoggingEvent> events(String loggerName) {
        return events().stream()
            .filter(event -> event.getLoggerName().equals(loggerName))
            .collect(Collectors.toList());
    }

    public List<ILoggingEvent> events(Class<?> loggerClass, String messageFragment) {
        return events(loggerClass.getName()).stream()
            .filter(event -> event.getFormattedMessage().contains(messageFragment))
            .collect(Collectors.toList());
    }

    public synchronized void clear() {
        appender.list.clear();
    }

    @Override
    public void close() {
        rootLogger.detachAppender(appender);
        appender.stop();
    }
}
