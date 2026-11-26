package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.Post;

/**
 * Step 1: fetch the post in a read-only transaction. Once the transaction ends, the post is detached, so the next
 * steps can change it without holding a transaction.
 *
 * @author Vlad Mihalcea
 */
public class FetchPostStep implements Command {

    @Override
    public TransactionDefinition transaction() {
        return TransactionDefinition.READ_ONLY;
    }

    @Override
    public void execute(CommandContext context) {
        Long postId = context.require(WorkflowKeys.POST_ID, Long.class);
        Post post = context.session().find(Post.class, postId);
        if (post == null) {
            throw new IllegalArgumentException("Post [" + postId + "] not found");
        }
        context.put(WorkflowKeys.POST, post);
    }
}
