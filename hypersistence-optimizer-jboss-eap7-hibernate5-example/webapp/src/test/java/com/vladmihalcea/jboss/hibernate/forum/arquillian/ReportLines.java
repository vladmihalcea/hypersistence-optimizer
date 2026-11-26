package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * <code>ReportLines</code> parses the workflow report returned by the {@code /forum/workflows/*} endpoints, e.g.:
 * <pre>
 * Workflow [post-moderation] 0SB... (jta) COMPLETED in 230 ms
 *   FetchPostStep [REQUIRED read-only] COMPLETED in 12 ms, txId=0SB..., jtaTxId=0:ffff...
 *   ModerateTitleStep [NOT_SUPPORTED] COMPLETED in 140 ms, no transaction
 * </pre>
 *
 * @author Vlad Mihalcea
 */
final class ReportLines {

    private static final Pattern WORKFLOW_ID = Pattern.compile("^Workflow \\[[^\\]]+] (\\w+) ");

    private final String report;

    ReportLines(String report) {
        this.report = report;
    }

    String workflowId() {
        Matcher matcher = WORKFLOW_ID.matcher(report);
        if (!matcher.find()) {
            fail("No workflow id in:\n" + report);
        }
        return matcher.group(1);
    }

    /**
     * @return the step line, without the indentation
     */
    String step(String name) {
        for (String line : report.lines().toList()) {
            if (line.strip().startsWith(name + " [")) {
                return line.strip();
            }
        }
        return fail("No [" + name + "] step in:\n" + report);
    }

    /**
     * @return the transaction id of the step, or {@code null} if it ran without a transaction
     */
    String transactionId(String name) {
        Matcher matcher = Pattern.compile("txId=(\\w+)").matcher(step(name));
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * @return the distinct transaction ids of all the steps
     */
    Set<String> transactionIds() {
        Set<String> transactionIds = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("[ ,]txId=(\\w+)").matcher(report);
        while (matcher.find()) {
            transactionIds.add(matcher.group(1));
        }
        return transactionIds;
    }

    List<String> lines() {
        return report.lines().toList();
    }

    @Override
    public String toString() {
        return report;
    }
}
