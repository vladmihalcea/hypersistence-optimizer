package com.vladmihalcea.jboss.hibernate.monitor.connection;

import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.logging.DefaultQueryLogEntryCreator;

import java.util.List;

/**
 * <code>MonitoringQueryLogEntryCreator</code> adds the JDBC update count to the datasource-proxy SQL log line, right
 * after the execution outcome, e.g.: {@code Time:1, Success:True, UpdateCount:1, Type:Prepared, ...}, or
 * {@code UpdateCount:[1, 1, 1]} for a batch.
 *
 * @author Vlad Mihalcea
 */
public class MonitoringQueryLogEntryCreator extends DefaultQueryLogEntryCreator {

    @Override
    protected void writeResultEntry(StringBuilder sb, ExecutionInfo execInfo, List<QueryInfo> queryInfoList) {
        super.writeResultEntry(sb, execInfo, queryInfoList);
        String updateCount = UpdateCounts.describe(execInfo.getResult());
        if (updateCount != null) {
            sb.append("UpdateCount:").append(updateCount).append(", ");
        }
    }
}
