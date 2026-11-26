package com.vladmihalcea.jboss.hibernate.monitor.connection;

import net.ttddyy.dsproxy.listener.MethodExecutionContext;
import net.ttddyy.dsproxy.listener.MethodExecutionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * <code>JdbcTransactionMethodListener</code> logs the JDBC-level transaction boundaries
 * ({@code setAutoCommit}, {@code commit}, {@code rollback}, ...), so the log shows when the physical
 * database transaction starts and ends compared to the Hibernate transaction.
 *
 * @author Vlad Mihalcea
 */
public class JdbcTransactionMethodListener implements MethodExecutionListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(JdbcTransactionMethodListener.class);

    private static final Set<String> TRANSACTION_METHODS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "setAutoCommit",
        "commit",
        "rollback",
        "setReadOnly",
        "setTransactionIsolation",
        "setSavepoint",
        "releaseSavepoint"
    )));

    @Override
    public void beforeMethod(MethodExecutionContext executionContext) {
    }

    @Override
    public void afterMethod(MethodExecutionContext executionContext) {
        if (!LOGGER.isDebugEnabled() || !(executionContext.getTarget() instanceof Connection)) {
            return;
        }
        String methodName = executionContext.getMethod().getName();
        if (!TRANSACTION_METHODS.contains(methodName)) {
            return;
        }
        Object[] arguments = executionContext.getMethodArgs();
        String connectionId = executionContext.getConnectionInfo() != null
            ? executionContext.getConnectionInfo().getConnectionId()
            : "?";
        Throwable thrown = executionContext.getThrown();
        if (thrown == null) {
            LOGGER.debug(
                "Connection [{}] {}({}) took {} ms",
                connectionId,
                methodName,
                arguments(arguments),
                executionContext.getElapsedTime()
            );
        } else {
            LOGGER.debug(
                "Connection [{}] {}({}) failed after {} ms: {}",
                connectionId,
                methodName,
                arguments(arguments),
                executionContext.getElapsedTime(),
                thrown.toString()
            );
        }
    }

    private static String arguments(Object[] arguments) {
        if (arguments == null || arguments.length == 0) {
            return "";
        }
        String text = Arrays.toString(arguments);
        return text.substring(1, text.length() - 1);
    }
}
