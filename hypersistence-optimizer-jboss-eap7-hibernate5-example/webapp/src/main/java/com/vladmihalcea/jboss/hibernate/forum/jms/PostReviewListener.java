package com.vladmihalcea.jboss.hibernate.forum.jms;

import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.domain.AuditLog;
import com.vladmihalcea.jboss.hibernate.forum.domain.Post;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostStatus;
import com.vladmihalcea.jboss.hibernate.forum.external.HttpModerationService;
import com.vladmihalcea.jboss.hibernate.forum.external.ModerationResult;
import com.vladmihalcea.jboss.hibernate.forum.external.ModerationService;
import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import javax.ejb.ActivationConfigProperty;
import javax.ejb.MessageDriven;
import javax.jms.JMSException;
import javax.jms.Message;
import javax.jms.MessageListener;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;

/**
 * <code>PostReviewListener</code> reviews the posts requested through the {@value ReviewRequestPublisher#QUEUE}
 * queue. The container delivers every message in a new JTA transaction, which the forum-xa EntityManager joins,
 * so the review is committed together with the message acknowledgement, and a failure redelivers the message.
 *
 * @author Vlad Mihalcea
 */
@MessageDriven(activationConfig = {
    @ActivationConfigProperty(propertyName = "destinationLookup", propertyValue = ReviewRequestPublisher.QUEUE),
    @ActivationConfigProperty(propertyName = "destinationType", propertyValue = "javax.jms.Queue"),
    @ActivationConfigProperty(propertyName = "maxSession", propertyValue = "2")
})
public class PostReviewListener implements MessageListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(PostReviewListener.class);

    private final ModerationService moderationService = new HttpModerationService();

    @PersistenceContext(unitName = PersistenceUnits.XA)
    private EntityManager entityManager;

    @Override
    public void onMessage(Message message) {
        try {
            long postId = message.getLongProperty(ReviewRequestPublisher.POST_ID);
            String workflowId = message.getStringProperty(ReviewRequestPublisher.WORKFLOW_ID);
            String producerTransactionId = message.getStringProperty(ReviewRequestPublisher.TRANSACTION_ID);
            MDC.put(CommandContext.MDC_WORKFLOW_ID, workflowId);
            try {
                review(postId, workflowId, producerTransactionId);
            } finally {
                MDC.remove(CommandContext.MDC_WORKFLOW_ID);
            }
        } catch (JMSException e) {
            throw new IllegalStateException("Could not read the review request", e);
        }
    }

    private void review(long postId, String workflowId, String producerTransactionId) {
        Post post = entityManager.find(Post.class, postId);
        if (post == null) {
            LOGGER.warn("Post [{}] no longer exists, so there's nothing to review", postId);
            return;
        }
        String transactionId = TransactionContext.current() != null ? TransactionContext.current().getId() : null;
        LOGGER.info(
            "Reviewing post [{}] in transaction [{}], as requested by transaction [{}] of workflow [{}]",
            postId,
            transactionId,
            producerTransactionId,
            workflowId
        );
        ModerationResult moderation = moderationService.moderate(post.getTitle());
        post.setTitle(moderation.moderated()).setStatus(PostStatus.REVIEWED);
        entityManager.persist(
            new AuditLog()
                .setWorkflowId(workflowId)
                .setMessage(
                    "Post " + postId + " reviewed by the PostReviewListener in transaction " + transactionId
                    + ", requested by transaction " + producerTransactionId
                )
        );
    }
}
