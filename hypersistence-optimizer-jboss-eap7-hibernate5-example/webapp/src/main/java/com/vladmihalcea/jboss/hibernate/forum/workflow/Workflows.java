package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Commands;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.command.Workflow;

import java.time.Duration;

/**
 * <code>Workflows</code> defines the workflows of the forum, which chain commands with different transactions.
 *
 * @author Vlad Mihalcea
 */
public final class Workflows {

    public static final String POST_MODERATION = "post-moderation";

    public static final String POST_REVIEW = "post-review";

    public static final String SHARED_TRANSACTION = "shared-transaction";

    public static final String NESTED_TRANSACTION = "nested-transaction";

    public static final String INDEPENDENT_TRANSACTIONS = "independent-transactions";

    private Workflows() {
    }

    /**
     * Fetch the post in a read-only transaction, moderate its title with the external service without a
     * transaction, and save it in a read-write transaction.
     */
    public static Workflow postModeration() {
        return Workflow.of(
            POST_MODERATION,
            new FetchPostStep(),
            new ModerateTitleStep(),
            new SavePostStep()
        );
    }

    /**
     * Fetch the post in a read-only transaction, request its review through JMS in the transaction that changes its
     * status, wait without a transaction for the message-driven bean to review it in its own transaction, and
     * publish it in a read-write transaction.
     */
    public static Workflow postReview(Duration reviewTimeout) {
        return Workflow.of(
            POST_REVIEW,
            new FetchPostStep(),
            new RequestReviewStep(),
            new AwaitReviewStep(reviewTimeout),
            new PublishPostStep()
        );
    }

    /**
     * Three commands share the same transaction, and the same Session, so the last one finds the entity the
     * first one persisted in the persistence context.
     */
    public static Workflow sharedTransaction(String tagPrefix) {
        return Workflow.of(
            SHARED_TRANSACTION,
            Commands.inTransaction(
                "SharedTransaction",
                TransactionDefinition.READ_WRITE,
                new CreateTagStep(tagPrefix + "-1"),
                new CreateTagStep(tagPrefix + "-2"),
                new VerifySharedSessionStep(tagPrefix + "-1")
            )
        );
    }

    /**
     * The outer transaction runs a nested ({@code REQUIRES_NEW}) transaction, which commits, and then fails, so
     * the outer changes are rolled back, while the nested audit log entry is kept.
     */
    public static Workflow nestedTransaction(String tagPrefix) {
        return Workflow.of(
            NESTED_TRANSACTION,
            Commands.inTransaction(
                "OuterTransaction",
                TransactionDefinition.READ_WRITE,
                new CreateTagStep(tagPrefix + "-outer"),
                new AddAuditLogStep("Audit log entry of the nested transaction", TransactionDefinition.REQUIRES_NEW),
                new FailStep("The outer transaction fails after the nested one committed", TransactionDefinition.READ_WRITE)
            )
        );
    }

    /**
     * Every step runs in its own transaction, so when the third one fails, the first two remain committed.
     */
    public static Workflow independentTransactions(String tagPrefix) {
        return Workflow.of(
            INDEPENDENT_TRANSACTIONS,
            new CreateTagStep(tagPrefix + "-first"),
            new AddAuditLogStep("Audit log entry of the second transaction", TransactionDefinition.READ_WRITE),
            new FailStep("The third transaction fails", TransactionDefinition.READ_WRITE)
        );
    }
}
