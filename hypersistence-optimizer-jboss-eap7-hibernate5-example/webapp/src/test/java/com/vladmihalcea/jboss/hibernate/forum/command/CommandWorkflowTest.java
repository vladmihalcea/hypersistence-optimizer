package com.vladmihalcea.jboss.hibernate.forum.command;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.vladmihalcea.jboss.hibernate.forum.TestSessionFactories;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostStatus;
import com.vladmihalcea.jboss.hibernate.forum.external.ModerationResult;
import com.vladmihalcea.jboss.hibernate.forum.external.ModerationService;
import com.vladmihalcea.jboss.hibernate.forum.external.TitleModeration;
import com.vladmihalcea.jboss.hibernate.forum.service.ForumService;
import com.vladmihalcea.jboss.hibernate.forum.workflow.WorkflowKeys;
import com.vladmihalcea.jboss.hibernate.forum.workflow.Workflows;
import com.vladmihalcea.jboss.hibernate.monitor.connection.JdbcTransactionMethodListener;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.SessionMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.util.LogCapture;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the command workflows with the resource-local transaction strategy. The JTA strategy, the JMS workflow, and
 * the Infinispan second-level cache are covered by the Arquillian tests, which run in JBoss.
 *
 * @author Vlad Mihalcea
 */
public class CommandWorkflowTest {

    private SessionFactory sessionFactory;

    private ForumService forumService;

    private LogCapture logs;

    @BeforeEach
    public void init() {
        sessionFactory = TestSessionFactories.local("command-test");
        forumService = new ForumService(sessionFactory);
        logs = new LogCapture();
    }

    @AfterEach
    public void destroy() {
        logs.close();
        sessionFactory.close();
    }

    @Test
    public void testPostModerationUsesReadOnlyNoneAndReadWriteTransactions() {
        Long postId = forumService.createPost("high-performance  java persistence spam", List.of("Great"), List.of());
        logs.clear();

        WorkflowReport report = context().put(WorkflowKeys.POST_ID, postId).runWorkflow(Workflows.postModeration());
        assertTrue(report.succeeded(), report.toString());

        StepExecution fetch = report.step("FetchPostStep");
        StepExecution moderate = report.step("ModerateTitleStep");
        StepExecution save = report.step("SavePostStep");
        assertNotNull(fetch.getTransactionId(), report.toString());
        assertNull(moderate.getTransactionId(), report.toString());
        assertNotNull(save.getTransactionId(), report.toString());
        assertNotEquals(fetch.getTransactionId(), save.getTransactionId());

        // Step 1: a read-only Session, whose JDBC Connection Hibernate sets to read-only
        assertTrue(
            message(SessionMonitor.class, "Transaction [" + fetch.getTransactionId() + "] started by")
                .contains("flushMode=MANUAL and readOnly=true")
        );
        assertFalse(logs.events(JdbcTransactionMethodListener.class, "setReadOnly(true)").isEmpty());

        // Step 3: the merge of the detached post issues the UPDATE
        assertTrue(message(SessionMonitor.class, "Transaction [" + save.getTransactionId() + "] committed after").contains("updated=1"));
        // the origin skips the command framework (origin_excluded_packages), so it shows who ran the workflow
        String saveStart = message(SessionMonitor.class, "Transaction [" + save.getTransactionId() + "] started by");
        assertTrue(saveStart.contains(getClass().getName() + ".testPostModerationUsesReadOnlyNoneAndReadWriteTransactions("), saveStart);
        assertFalse(saveStart.contains("TransactionStrategy"), saveStart);
        assertEquals("High-performance Java Persistence ****", forumService.findPostTitle(postId));
        assertEquals(PostStatus.MODERATED, forumService.findPostStatus(postId));

        // Every transaction of the workflow is linked to it through the workflowId MDC entry
        assertEquals(2, report.transactionIds().size());
        for (String txId : report.transactionIds()) {
            ILoggingEvent startEvent = logs.events(SessionMonitor.class, "Transaction [" + txId + "] started by").get(0);
            assertEquals(report.workflowId(), startEvent.getMDCPropertyMap().get(CommandContext.MDC_WORKFLOW_ID));
        }
        assertNull(MDC.get(CommandContext.MDC_WORKFLOW_ID));
    }

    @Test
    public void testCommandsShareTheSameTransaction() {
        WorkflowReport report = context().runWorkflow(Workflows.sharedTransaction("shared"));
        assertTrue(report.succeeded(), report.toString());

        // the composite command and its three children ran in a single transaction
        assertEquals(1, report.transactionIds().size(), report.toString());
        assertEquals(4, report.steps().size());
        assertEquals(List.of("shared-1", "shared-2"), forumService.findTagNames("shared"));
    }

    @Test
    public void testNestedTransactionSurvivesTheOuterRollback() {
        WorkflowReport report = context().runWorkflow(Workflows.nestedTransaction("nested"));
        assertFalse(report.succeeded(), report.toString());

        String outerTxId = report.step("OuterTransaction").getTransactionId();
        assertEquals(outerTxId, report.step("CreateTag[nested-outer]").getTransactionId());
        assertNotEquals(outerTxId, report.step("AddAuditLogStep").getTransactionId());
        assertEquals(StepExecution.Outcome.COMPLETED, report.step("AddAuditLogStep").getOutcome());
        assertEquals(StepExecution.Outcome.FAILED, report.step("FailStep").getOutcome());

        // the outer transaction was rolled back, while the nested one was committed
        assertEquals(List.of(), forumService.findTagNames("nested"));
        assertEquals(List.of("Audit log entry of the nested transaction"), forumService.findAuditMessages(report.workflowId()));
        assertFalse(logs.events(SessionMonitor.class, "Transaction [" + outerTxId + "] rolled back after").isEmpty());
    }

    @Test
    public void testEveryStepRunsInItsOwnTransaction() {
        WorkflowReport report = context().runWorkflow(Workflows.independentTransactions("independent"));
        assertFalse(report.succeeded(), report.toString());
        assertEquals(3, report.transactionIds().size(), report.toString());

        // the first two transactions committed before the third one failed
        assertEquals(List.of("independent-first"), forumService.findTagNames("independent"));
        assertEquals(List.of("Audit log entry of the second transaction"), forumService.findAuditMessages(report.workflowId()));
    }

    @Test
    public void testCommandWithoutTransactionCannotUseTheSession() {
        Command command = new Command() {
            @Override
            public TransactionDefinition transaction() {
                return TransactionDefinition.NONE;
            }

            @Override
            public void execute(CommandContext context) {
                context.session();
            }
        };
        WorkflowReport report = context().runWorkflow(Workflow.of("no-transaction", command));
        assertFalse(report.succeeded());
        assertTrue(report.error().contains("runs without a transaction"), report.error());
    }

    private CommandContext context() {
        return new CommandContext(new ResourceLocalTransactionStrategy(sessionFactory))
            .withService(SessionFactory.class, sessionFactory)
            .withService(ModerationService.class, text -> new ModerationResult(text, TitleModeration.moderate(text)));
    }

    private String message(Class<?> loggerClass, String fragment) {
        List<ILoggingEvent> events = logs.events(loggerClass, fragment);
        assertEquals(1, events.size(), events.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.joining("\n")));
        return events.get(0).getFormattedMessage();
    }
}
