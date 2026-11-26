package com.vladmihalcea.jboss.hibernate.monitor.connection;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;

import java.util.List;

/**
 * <code>MonitoringQueryListener</code> is a datasource-proxy listener that records the execution time of every
 * JDBC statement and attributes it to the Hibernate transaction running on the current thread.
 *
 * @author Vlad Mihalcea
 */
public class MonitoringQueryListener implements QueryExecutionListener {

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
        }
    }
}
