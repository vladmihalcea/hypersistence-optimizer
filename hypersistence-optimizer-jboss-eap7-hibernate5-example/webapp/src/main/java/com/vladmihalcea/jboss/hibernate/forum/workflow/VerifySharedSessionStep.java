package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.domain.Tag;

/**
 * Checks that a previous step ran in the same transaction, since the tag it persisted is managed by the Session
 * of the current transaction.
 *
 * @author Vlad Mihalcea
 */
public class VerifySharedSessionStep implements Command {

    private final String tagName;

    public VerifySharedSessionStep(String tagName) {
        this.tagName = tagName;
    }

    @Override
    public void execute(CommandContext context) {
        Tag tag = context.require(WorkflowKeys.tag(tagName), Tag.class);
        if (!context.session().contains(tag)) {
            throw new IllegalStateException("The [" + tagName + "] tag is not managed by the current Session");
        }
    }
}
