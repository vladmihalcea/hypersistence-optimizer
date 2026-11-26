package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.Post;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostStatus;
import com.vladmihalcea.jboss.hibernate.forum.jms.ReviewRequestPublisher;

/**
 * Changes the post status and sends the JMS review request in the same JTA transaction, so the database change and
 * the message are committed atomically (two-phase commit between the XA DataSource and the JMS broker).
 *
 * @author Vlad Mihalcea
 */
public class RequestReviewStep implements Command {

    @Override
    public TransactionDefinition transaction() {
        return TransactionDefinition.READ_WRITE;
    }

    @Override
    public void execute(CommandContext context) {
        Long postId = context.require(WorkflowKeys.POST_ID, Long.class);
        Post post = context.session().find(Post.class, postId);
        post.setStatus(PostStatus.REVIEW_REQUESTED);
        context.service(ReviewRequestPublisher.class).requestReview(postId, context.getWorkflowId());
    }
}
