package com.vladmihalcea.jboss.hibernate.forum.workflow;

/**
 * The {@link com.vladmihalcea.jboss.hibernate.forum.command.CommandContext} attributes the workflow steps exchange.
 *
 * @author Vlad Mihalcea
 */
public final class WorkflowKeys {

    public static final String POST_ID = "postId";

    public static final String POST = "post";

    public static final String MODERATION = "moderation";

    private WorkflowKeys() {
    }

    public static String tag(String name) {
        return "tag:" + name;
    }
}
