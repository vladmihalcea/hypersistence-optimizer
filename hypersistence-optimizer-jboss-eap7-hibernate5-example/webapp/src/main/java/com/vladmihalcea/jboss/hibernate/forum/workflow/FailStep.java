package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.AuditLog;

/**
 * Writes an audit log entry, flushes it, so the INSERT reaches the database, and then fails on purpose, so the
 * tests can check that the rollback undid the statements the transaction had already executed.
 *
 * @author Vlad Mihalcea
 */
public class FailStep implements Command {

    public static final String UNDONE_MESSAGE = "Audit log entry written before the failure";

    private final String message;

    private final TransactionDefinition transaction;

    public FailStep(String message, TransactionDefinition transaction) {
        this.message = message;
        this.transaction = transaction;
    }

    @Override
    public TransactionDefinition transaction() {
        return transaction;
    }

    @Override
    public void execute(CommandContext context) {
        context.session().persist(new AuditLog().setWorkflowId(context.getWorkflowId()).setMessage(UNDONE_MESSAGE));
        context.session().flush();
        throw new WorkflowStepException(message);
    }

    /**
     * The failure of a workflow step.
     */
    public static class WorkflowStepException extends RuntimeException {

        public WorkflowStepException(String message) {
            super(message);
        }
    }
}
