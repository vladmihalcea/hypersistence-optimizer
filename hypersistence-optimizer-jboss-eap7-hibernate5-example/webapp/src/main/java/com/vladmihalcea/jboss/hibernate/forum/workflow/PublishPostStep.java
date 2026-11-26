package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.Post;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostStatus;

/**
 * Publishes a reviewed post in a read-write transaction.
 *
 * @author Vlad Mihalcea
 */
public class PublishPostStep implements Command {

    @Override
    public TransactionDefinition transaction() {
        return TransactionDefinition.READ_WRITE;
    }

    @Override
    public void execute(CommandContext context) {
        Long postId = context.require(WorkflowKeys.POST_ID, Long.class);
        Post post = context.session().find(Post.class, postId);
        if (post.getStatus() != PostStatus.REVIEWED) {
            throw new IllegalStateException("Post [" + postId + "] cannot be published while " + post.getStatus());
        }
        post.setStatus(PostStatus.PUBLISHED);
        context.put(WorkflowKeys.POST, post);
    }
}
