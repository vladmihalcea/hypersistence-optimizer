package com.vladmihalcea.jboss.hibernate.forum.jms;

/**
 * <code>ReviewRequestPublisher</code> asks the reviewers, through the {@value #QUEUE} JMS queue, to review a post.
 *
 * @author Vlad Mihalcea
 */
public interface ReviewRequestPublisher {

    String QUEUE = "java:/jms/queue/PostReviewQueue";

    String POST_ID = "postId";

    String WORKFLOW_ID = "workflowId";

    String TRANSACTION_ID = "txId";

    /**
     * Send the review request in the current JTA transaction, so the message is only delivered if the transaction
     * commits.
     *
     * @param postId     the post to review
     * @param workflowId the workflow that requested the review
     */
    void requestReview(Long postId, String workflowId);
}
