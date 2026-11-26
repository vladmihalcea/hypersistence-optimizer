package com.vladmihalcea.jboss.hibernate.forum.service;

import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.JtaCommandExecutor;
import com.vladmihalcea.jboss.hibernate.forum.command.JtaTransactionStrategy;
import com.vladmihalcea.jboss.hibernate.forum.command.ResourceLocalTransactionStrategy;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionStrategy;
import com.vladmihalcea.jboss.hibernate.forum.command.Workflow;
import com.vladmihalcea.jboss.hibernate.forum.command.WorkflowReport;
import com.vladmihalcea.jboss.hibernate.forum.external.HttpModerationService;
import com.vladmihalcea.jboss.hibernate.forum.external.ModerationService;
import com.vladmihalcea.jboss.hibernate.forum.jms.ReviewRequestPublisher;
import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;
import com.vladmihalcea.jboss.hibernate.forum.workflow.WorkflowKeys;
import com.vladmihalcea.jboss.hibernate.forum.workflow.Workflows;
import org.hibernate.SessionFactory;

import javax.ejb.EJB;
import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import java.time.Duration;

/**
 * <code>WorkflowService</code> runs the command workflows. It doesn't start a JTA transaction
 * ({@code NOT_SUPPORTED}), since every command declares the transaction it needs, and the strategy provides it:
 * <ul>
 *     <li>{@value #LOCAL}: Hibernate resource-local transactions of the local SessionFactory (ForumDS),</li>
 *     <li>{@value #JTA}: container-managed JTA transactions of the XA SessionFactory (ForumXADS), which also enlist
 *     the JMS sessions, through the {@link JtaCommandExecutor} EJB.</li>
 * </ul>
 *
 * @author Vlad Mihalcea
 */
@Stateless
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class WorkflowService {

    public static final String LOCAL = "local";

    public static final String JTA = "jta";

    public static final Duration REVIEW_TIMEOUT = Duration.ofSeconds(30);

    @EJB
    private PersistenceUnits persistenceUnits;

    @EJB
    private JtaCommandExecutor jtaCommandExecutor;

    @EJB
    private ReviewRequestPublisher reviewRequestPublisher;

    private final ModerationService moderationService = new HttpModerationService();

    public WorkflowReport moderatePost(Long postId, String strategy) {
        CommandContext context = context(strategy).put(WorkflowKeys.POST_ID, postId);
        return context.runWorkflow(Workflows.postModeration());
    }

    /**
     * The review workflow sends a JMS message in the middle of its steps, so it needs the JTA strategy, which
     * commits the post status change and the message atomically.
     */
    public WorkflowReport reviewPost(Long postId) {
        CommandContext context = context(JTA).put(WorkflowKeys.POST_ID, postId);
        return context.runWorkflow(Workflows.postReview(REVIEW_TIMEOUT));
    }

    public WorkflowReport sharedTransaction(String tagPrefix, String strategy) {
        return context(strategy).runWorkflow(Workflows.sharedTransaction(tagPrefix));
    }

    public WorkflowReport nestedTransaction(String tagPrefix, String strategy) {
        return context(strategy).runWorkflow(Workflows.nestedTransaction(tagPrefix));
    }

    public WorkflowReport independentTransactions(String tagPrefix, String strategy) {
        return context(strategy).runWorkflow(Workflows.independentTransactions(tagPrefix));
    }

    public WorkflowReport run(Workflow workflow, String strategy) {
        return context(strategy).runWorkflow(workflow);
    }

    private CommandContext context(String strategy) {
        SessionFactory sessionFactory;
        TransactionStrategy transactionStrategy;
        if (JTA.equalsIgnoreCase(strategy)) {
            sessionFactory = persistenceUnits.xa();
            transactionStrategy = new JtaTransactionStrategy(jtaCommandExecutor);
        } else if (LOCAL.equalsIgnoreCase(strategy)) {
            sessionFactory = persistenceUnits.local();
            transactionStrategy = new ResourceLocalTransactionStrategy(sessionFactory);
        } else {
            throw new IllegalArgumentException("The transaction strategy must be " + LOCAL + " or " + JTA + ", not " + strategy);
        }
        return new CommandContext(transactionStrategy)
            .withService(SessionFactory.class, sessionFactory)
            .withService(ModerationService.class, moderationService)
            .withService(ReviewRequestPublisher.class, reviewRequestPublisher);
    }
}
