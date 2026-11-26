package com.vladmihalcea.jboss.hibernate.forum.command;

import javax.ejb.EJBException;

/**
 * <code>JtaTransactionStrategy</code> runs the commands in the JTA transactions of the container, which the
 * {@link JtaCommandExecutor} EJB demarcates with its transaction attributes ({@code REQUIRED},
 * {@code REQUIRES_NEW}, {@code NOT_SUPPORTED}).
 * <p>
 * The commands get the Session of the container-managed EntityManager bound to the current JTA transaction, so the
 * commands that share a transaction share the Session too, while a nested ({@code REQUIRES_NEW}) transaction gets
 * its own. The JTA transaction also enlists the XA DataSource and the JMS connections the commands use.
 * <p>
 * The container wraps the command failures into an {@link EJBException}, so the strategy rethrows the original
 * exception, as the resource-local strategy does.
 *
 * @author Vlad Mihalcea
 */
public class JtaTransactionStrategy implements TransactionStrategy {

    private final JtaCommandExecutor executor;

    public JtaTransactionStrategy(JtaCommandExecutor executor) {
        this.executor = executor;
    }

    @Override
    public String name() {
        return "jta";
    }

    @Override
    public void execute(TransactionDefinition definition, CommandContext context, Runnable work) {
        try {
            switch (definition.propagation()) {
                case REQUIRED:
                    // The read-only flag only applies when the command starts the transaction
                    boolean newTransaction = !context.inTransaction();
                    executor.required(context, definition.readOnly() && newTransaction, work);
                    break;
                case REQUIRES_NEW:
                    executor.requiresNew(context, definition.readOnly(), work);
                    break;
                case NOT_SUPPORTED:
                    executor.notSupported(context, work);
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported propagation: " + definition.propagation());
            }
        } catch (EJBException e) {
            throw unwrap(e);
        }
    }

    private static RuntimeException unwrap(EJBException e) {
        Throwable cause = e;
        while (cause instanceof EJBException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause instanceof RuntimeException ? (RuntimeException) cause : e;
    }
}
