package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.Post;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostStatus;
import com.vladmihalcea.jboss.hibernate.forum.external.ModerationResult;
import com.vladmihalcea.jboss.hibernate.forum.external.ModerationService;

/**
 * Step 2: call the external moderation service and change the detached post. It runs without a transaction, so
 * no database connection is held during the remote call.
 *
 * @author Vlad Mihalcea
 */
public class ModerateTitleStep implements Command {

    @Override
    public TransactionDefinition transaction() {
        return TransactionDefinition.NONE;
    }

    @Override
    public void execute(CommandContext context) {
        Post post = context.require(WorkflowKeys.POST, Post.class);
        ModerationResult moderation = context.service(ModerationService.class).moderate(post.getTitle());
        post.setTitle(moderation.moderated()).setStatus(PostStatus.MODERATED);
        context.put(WorkflowKeys.MODERATION, moderation);
    }
}
