package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.Post;

/**
 * Step 3: save the changes of the detached post in a read-write transaction. The merge checks the {@code @Version},
 * so a concurrent change made while the post was detached fails with an optimistic locking exception.
 *
 * @author Vlad Mihalcea
 */
public class SavePostStep implements Command {

    @Override
    public TransactionDefinition transaction() {
        return TransactionDefinition.READ_WRITE;
    }

    @Override
    public void execute(CommandContext context) {
        Post post = context.require(WorkflowKeys.POST, Post.class);
        context.put(WorkflowKeys.POST, context.session().merge(post));
    }
}
