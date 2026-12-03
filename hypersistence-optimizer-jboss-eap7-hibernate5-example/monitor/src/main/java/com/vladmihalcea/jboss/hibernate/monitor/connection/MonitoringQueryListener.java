package com.vladmihalcea.jboss.hibernate.monitor.connection;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.lock.LockMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

/**
 * <code>MonitoringQueryListener</code> is a datasource-proxy listener that records the execution time and the JDBC
 * update count of every statement, and attributes them to the Hibernate transaction running on the current thread.
 * <p>
 * If the locks are inspected, it passes the Connection of every successful statement to the {@link LockMonitor}.
 * datasource-proxy gives the listener the original Statement, whose Connection is not proxied, so the inspection
 * queries are neither logged nor counted.
 *
 * @author Vlad Mihalcea
 */
public class MonitoringQueryListener implements QueryExecutionListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(MonitoringQueryListener.class);

    private final HibernateMonitor monitor;

    public MonitoringQueryListener(HibernateMonitor monitor) {
        this.monitor = monitor;
    }

    @Override
    public void beforeQuery(ExecutionInfo executionInfo, List<QueryInfo> queryInfoList) {
    }

    @Override
    public void afterQuery(ExecutionInfo executionInfo, List<QueryInfo> queryInfoList) {
        long elapsedMillis = executionInfo.getElapsedTime();
        monitor.statementExecuted(elapsedMillis);
        TransactionContext context = TransactionContext.current();
        if (context != null) {
            int statements = executionInfo.isBatch()
                ? Math.max(executionInfo.getBatchSize(), queryInfoList.size())
                : queryInfoList.size();
            context.statementExecuted(statements, elapsedMillis, executionInfo.isSuccess());
            long updateCount = UpdateCounts.total(executionInfo.getResult());
            if (updateCount >= 0) {
                context.rowsUpdated(updateCount);
            }
            LockMonitor lockMonitor = monitor.getLockMonitor();
            // A failed statement aborts a PostgreSQL transaction, so it's not inspected
            if (lockMonitor != null && executionInfo.isSuccess() && context.isOwnedBy(monitor)) {
                inspectLocks(lockMonitor, context, executionInfo, queryInfoList, updateCount >= 0);
            }
        }
    }

    private void inspectLocks(LockMonitor lockMonitor,
                              TransactionContext context,
                              ExecutionInfo executionInfo,
                              List<QueryInfo> queryInfoList,
                              boolean updateCountReported) {
        Connection connection;
        try {
            connection = executionInfo.getStatement().getConnection();
        } catch (SQLException e) {
            LOGGER.debug("Could not get the Connection of the executed statement", e);
            return;
        }
        String statement = queryInfoList.isEmpty() ? "" : queryInfoList.get(0).getQuery();
        boolean modifying = updateCountReported || isLockingQuery(statement);
        if (queryInfoList.size() > 1) {
            statement += " and " + (queryInfoList.size() - 1) + " more";
        }
        lockMonitor.statementExecuted(context, connection, statement, modifying);
    }

    /**
     * A query that locks the rows it selects, e.g., {@code SELECT ... FOR UPDATE} (PostgreSQL, Db2), or
     * {@code SELECT ... WITH RS USE AND KEEP UPDATE LOCKS} (the Hibernate 5.3 Db2 dialects).
     */
    private static boolean isLockingQuery(String statement) {
        String sql = statement.toLowerCase(Locale.ROOT);
        return sql.contains(" for update") || sql.contains(" for share") || sql.contains(" keep update locks")
               || sql.contains(" keep exclusive locks");
    }
}
