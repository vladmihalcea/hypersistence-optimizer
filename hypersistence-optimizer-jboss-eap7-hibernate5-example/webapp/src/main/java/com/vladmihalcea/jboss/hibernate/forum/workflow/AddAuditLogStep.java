package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.AuditLog;

/**
 * Persists an audit log entry, typically in a nested ({@code REQUIRES_NEW}) transaction, so the entry survives
 * the rollback of the outer transaction.
 *
 * @author Vlad Mihalcea
 */
public class AddAuditLogStep implements Command {

    private final String message;

    private final TransactionDefinition transaction;

    public AddAuditLogStep(String message, TransactionDefinition transaction) {
        this.message = message;
        this.transaction = transaction;
    }

    @Override
    public TransactionDefinition transaction() {
        return transaction;
    }

    @Override
    public void execute(CommandContext context) {
        context.session().persist(new AuditLog().setWorkflowId(context.getWorkflowId()).setMessage(message));
    }
}
