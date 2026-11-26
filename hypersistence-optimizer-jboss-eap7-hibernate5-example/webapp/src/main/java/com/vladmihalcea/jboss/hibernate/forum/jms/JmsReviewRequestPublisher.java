package com.vladmihalcea.jboss.hibernate.forum.jms;

import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Resource;
import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.jms.ConnectionFactory;
import javax.jms.JMSContext;
import javax.jms.Queue;

/**
 * <code>JmsReviewRequestPublisher</code> sends the review requests through the {@code java:/JmsXA} pooled connection
 * factory, whose sessions enlist in the JTA transaction of the caller ({@code MANDATORY}). Together with the XA
 * DataSource, the commit is a two-phase commit, so the post status change and the message are atomic.
 * <p>
 * The message carries the monitor {@code txId} of the producing transaction and the workflow id, so the consumer
 * logs can be linked to the producer ones.
 *
 * @author Vlad Mihalcea
 */
@Stateless
@TransactionAttribute(TransactionAttributeType.MANDATORY)
public class JmsReviewRequestPublisher implements ReviewRequestPublisher {

    private static final Logger LOGGER = LoggerFactory.getLogger(JmsReviewRequestPublisher.class);

    @Resource(lookup = "java:/JmsXA")
    private ConnectionFactory connectionFactory;

    @Resource(lookup = QUEUE)
    private Queue queue;

    @Override
    public void requestReview(Long postId, String workflowId) {
        TransactionContext transaction = TransactionContext.current();
        String transactionId = transaction != null ? transaction.getId() : null;
        try (JMSContext jmsContext = connectionFactory.createContext()) {
            jmsContext.createProducer()
                .setProperty(POST_ID, postId)
                .setProperty(WORKFLOW_ID, workflowId)
                .setProperty(TRANSACTION_ID, transactionId)
                .send(queue, "Review post " + postId);
        }
        LOGGER.info(
            "Requested the review of post [{}] through the [{}] queue, in transaction [{}] of workflow [{}]",
            postId,
            QUEUE,
            transactionId,
            workflowId
        );
    }
}
