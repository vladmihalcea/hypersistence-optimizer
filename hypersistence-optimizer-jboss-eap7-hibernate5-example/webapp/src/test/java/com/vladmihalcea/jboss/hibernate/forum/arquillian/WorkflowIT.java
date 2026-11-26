package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.jboss.arquillian.test.api.ArquillianResource;
import org.jboss.as.arquillian.api.ServerSetup;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the command workflows in JBoss, with the two DataSources, the JTA bridge, JMS, and the EJBs:
 * <ul>
 *     <li>the post moderation: a read-only transaction, an external HTTP call without transaction, and a read-write
 *     transaction, with both the resource-local (ForumDS) and the JTA (ForumXADS) strategies,</li>
 *     <li>the post review: a JMS message sent in the middle of the workflow, in the same XA transaction as the
 *     database change, processed by the message-driven bean in its own transaction,</li>
 *     <li>commands sharing a transaction, a nested transaction, and independent transactions, with both strategies.</li>
 * </ul>
 *
 * @author Vlad Mihalcea
 */
@ExtendWith(ArquillianExtension.class)
@ServerSetup(ForumServerSetupTask.class)
public class WorkflowIT {

    @Deployment(testable = false)
    public static WebArchive forum() {
        return ShrinkWrap.createFromZipFile(WebArchive.class, Path.of("target", "forum.war").toFile());
    }

    @ArquillianResource
    private URL forumUrl;

    private ForumClient client;

    private final ServerLog forumLog = ServerLog.of("forum.log");

    @BeforeEach
    public void init() {
        client = new ForumClient(forumUrl);
    }

    @Test
    public void testPostModerationWithResourceLocalTransactions() {
        assertPostModeration("local");
    }

    @Test
    public void testPostModerationWithJtaTransactions() {
        ReportLines report = assertPostModeration("jta");
        // the Sessions joined the container-managed JTA transactions
        assertTrue(report.step("FetchPostStep").contains("jtaTxId=0:"), report.toString());
        assertTrue(report.step("SavePostStep").contains("jtaTxId=0:"), report.toString());
    }

    private ReportLines assertPostModeration(String strategy) {
        Long postId = client.createPost("high-performance  java persistence spam", "Great");
        forumLog.mark();
        ForumClient.Response response = client.post("workflows/post-moderation?postId=" + postId + "&strategy=" + strategy);
        assertEquals(200, response.status(), response.body());

        ReportLines report = new ReportLines(response.body());
        assertTrue(report.step("FetchPostStep").startsWith("FetchPostStep [REQUIRED read-only] COMPLETED"), report.toString());
        assertTrue(report.step("ModerateTitleStep").endsWith("no transaction"), report.toString());
        String fetchTxId = report.transactionId("FetchPostStep");
        String saveTxId = report.transactionId("SavePostStep");
        assertNotNull(fetchTxId, report.toString());
        assertNotNull(saveTxId, report.toString());
        assertNotEquals(fetchTxId, saveTxId);

        List<String> lines = forumLog.linesSinceMark();
        String workflowMdc = "[workflowId=" + report.workflowId() + "]";
        // step 2 called the external service without a transaction, but within the workflow
        assertLine(lines, line -> line.contains("[HttpModerationService]") && line.contains(workflowMdc) && line.contains("[txId=]"));
        // step 3 issued the UPDATE in its own transaction
        assertLine(lines, line -> line.contains("[txId=" + saveTxId + "]") && line.contains("update post set"));
        assertLine(lines, line -> line.contains("Transaction [" + saveTxId + "] committed after") && line.contains("updated=1"));
        // the origin skips the command framework: the JTA Session is opened lazily by the step itself, while the
        // resource-local transaction is started by the strategy, before the step, on behalf of the workflow service
        String origin = "jta".equals(strategy) ? "FetchPostStep.execute(" : "WorkflowService.moderatePost(";
        assertLine(lines, line -> line.contains("Transaction [" + fetchTxId + "] started by [") && line.contains(origin));
        // no monitor connection borrowed after the commit of a transaction that executed no statement
        assertLine(lines, line -> line.contains("Transaction [" + fetchTxId + "] committed after"));
        assertTrue(
            lines.stream().noneMatch(line -> line.contains("TransactionReconnectionEvent") && line.contains("SessionMonitor")),
            String.join("\n", lines)
        );

        assertEquals("High-performance Java Persistence ****", client.get("api/posts/" + postId + "/title").body());
        assertEquals("MODERATED", client.get("api/posts/" + postId + "/status").body());
        return report;
    }

    @Test
    public void testPostReviewSendsJmsInTheMiddleOfTheWorkflow() {
        Long postId = client.createPost("jms   review of hibernate", "Interesting");
        forumLog.mark();
        ForumClient.Response response = client.post("workflows/post-review?postId=" + postId);
        assertEquals(200, response.status(), response.body());

        ReportLines report = new ReportLines(response.body());
        String requestTxId = report.transactionId("RequestReviewStep");
        assertNotNull(requestTxId, report.toString());
        assertNull(report.transactionId("AwaitReviewStep"), report.toString());
        // fetch, request review, and publish ran in three transactions, while the wait ran without one
        assertEquals(3, report.transactionIds().size(), report.toString());

        // the message-driven bean reviewed the post in its own JTA transaction
        assertEquals("PUBLISHED", client.get("api/posts/" + postId + "/status").body());
        assertEquals("Jms Review Of Hibernate", client.get("api/posts/" + postId + "/title").body());
        String audit = client.get("api/audit?workflowId=" + report.workflowId()).body();
        assertTrue(audit.contains("reviewed by the PostReviewListener"), audit);
        assertTrue(audit.endsWith("requested by transaction " + requestTxId), audit);

        // the producer and the consumer log lines are linked by the workflow id and the producer transaction id
        List<String> lines = forumLog.linesSinceMark();
        String workflowMdc = "[workflowId=" + report.workflowId() + "]";
        assertLine(lines, line -> line.contains("[JmsReviewRequestPublisher]") && line.contains("[txId=" + requestTxId + "]"));
        assertLine(lines, line -> line.contains("[PostReviewListener]")
                                  && line.contains(workflowMdc)
                                  && line.contains("as requested by transaction [" + requestTxId + "]"));
    }

    @Test
    public void testSharedTransactionWithResourceLocalTransactions() {
        assertSharedTransaction("local");
    }

    @Test
    public void testSharedTransactionWithJtaTransactions() {
        assertSharedTransaction("jta");
    }

    private void assertSharedTransaction(String strategy) {
        String prefix = "shared-" + strategy + "-" + System.nanoTime();
        ForumClient.Response response = client.post("workflows/shared-transaction?prefix=" + prefix + "&strategy=" + strategy);
        assertEquals(200, response.status(), response.body());

        ReportLines report = new ReportLines(response.body());
        assertEquals(1, report.transactionIds().size(), report.toString());
        assertEquals(List.of(prefix + "-1", prefix + "-2"), client.get("api/tags?prefix=" + prefix).body().lines().toList());
    }

    @Test
    public void testNestedTransactionWithResourceLocalTransactions() {
        assertNestedTransaction("local");
    }

    @Test
    public void testNestedTransactionWithJtaTransactions() {
        assertNestedTransaction("jta");
    }

    private void assertNestedTransaction(String strategy) {
        String prefix = "nested-" + strategy + "-" + System.nanoTime();
        ForumClient.Response response = client.post("workflows/nested-transaction?prefix=" + prefix + "&strategy=" + strategy);
        assertEquals(409, response.status(), response.body());

        ReportLines report = new ReportLines(response.body());
        String outerTxId = report.transactionId("OuterTransaction");
        String nestedTxId = report.transactionId("AddAuditLogStep");
        assertNotNull(outerTxId, report.toString());
        assertNotNull(nestedTxId, report.toString());
        assertNotEquals(outerTxId, nestedTxId);

        // the outer transaction was rolled back, while the nested one committed
        assertEquals("", client.get("api/tags?prefix=" + prefix).body());
        assertEquals(
            "Audit log entry of the nested transaction",
            client.get("api/audit?workflowId=" + report.workflowId()).body()
        );
    }

    @Test
    public void testIndependentTransactionsWithResourceLocalTransactions() {
        assertIndependentTransactions("local");
    }

    @Test
    public void testIndependentTransactionsWithJtaTransactions() {
        assertIndependentTransactions("jta");
    }

    private void assertIndependentTransactions(String strategy) {
        String prefix = "independent-" + strategy + "-" + System.nanoTime();
        ForumClient.Response response = client.post("workflows/independent-transactions?prefix=" + prefix + "&strategy=" + strategy);
        assertEquals(409, response.status(), response.body());

        ReportLines report = new ReportLines(response.body());
        assertEquals(3, report.transactionIds().size(), report.toString());
        assertEquals(prefix + "-first", client.get("api/tags?prefix=" + prefix).body());
        assertEquals(
            "Audit log entry of the second transaction",
            client.get("api/audit?workflowId=" + report.workflowId()).body()
        );
    }

    private static void assertLine(List<String> lines, Predicate<String> predicate) {
        assertTrue(
            lines.stream().anyMatch(predicate),
            "No matching line in:\n" + lines.stream().collect(Collectors.joining("\n"))
        );
    }
}
