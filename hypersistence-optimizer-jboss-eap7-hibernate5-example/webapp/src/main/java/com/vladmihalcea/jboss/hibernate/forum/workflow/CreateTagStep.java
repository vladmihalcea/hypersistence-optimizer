package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.domain.Tag;

/**
 * Persists a tag in the transaction of the step.
 *
 * @author Vlad Mihalcea
 */
public class CreateTagStep implements Command {

    private final String tagName;

    public CreateTagStep(String tagName) {
        this.tagName = tagName;
    }

    @Override
    public String name() {
        return "CreateTag[" + tagName + "]";
    }

    @Override
    public void execute(CommandContext context) {
        Tag tag = new Tag().setName(tagName);
        context.session().persist(tag);
        context.put(WorkflowKeys.tag(tagName), tag);
    }
}
