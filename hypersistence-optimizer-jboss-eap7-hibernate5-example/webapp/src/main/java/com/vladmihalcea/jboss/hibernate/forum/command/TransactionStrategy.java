package com.vladmihalcea.jboss.hibernate.forum.command;

/**
 * <code>TransactionStrategy</code> runs a unit of work in the transaction a command declares, and exposes the
 * transaction Session through a {@link TransactionScope} pushed on the {@link CommandContext}.
 *
 * @author Vlad Mihalcea
 * @see ResourceLocalTransactionStrategy
 * @see JtaTransactionStrategy
 */
public interface TransactionStrategy {

    /**
     * @return the strategy name, which the workflow report shows
     */
    String name();

    /**
     * Run the work in the transaction described by the definition.
     *
     * @param definition the transaction the command declares
     * @param context    the command context
     * @param work       the command execution
     */
    void execute(TransactionDefinition definition, CommandContext context, Runnable work);
}
