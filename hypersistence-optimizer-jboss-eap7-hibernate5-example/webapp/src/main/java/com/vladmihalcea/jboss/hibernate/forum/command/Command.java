package com.vladmihalcea.jboss.hibernate.forum.command;

/**
 * <code>Command</code> is a step of a workflow. It gets everything it needs from the {@link CommandContext},
 * including the Hibernate Session of its transaction, and it leaves its results in the context for the next steps.
 * <p>
 * The command declares the transaction it needs through {@link #transaction()}, while the
 * {@link TransactionStrategy} of the context decides how to provide it (Hibernate resource-local transactions or
 * container-managed JTA transactions). Commands are chained by a {@link Workflow}, or grouped with
 * {@link Commands#inTransaction}, so they share the same transaction.
 *
 * @author Vlad Mihalcea
 */
public interface Command {

    /**
     * @return the command name, which the workflow report shows
     */
    default String name() {
        String simpleName = getClass().getSimpleName();
        return simpleName.isEmpty() ? getClass().getName() : simpleName;
    }

    /**
     * @return the transaction the command runs in, read-write by default
     */
    default TransactionDefinition transaction() {
        return TransactionDefinition.READ_WRITE;
    }

    /**
     * Run the command.
     *
     * @param context the context shared by the workflow steps
     */
    void execute(CommandContext context);
}
