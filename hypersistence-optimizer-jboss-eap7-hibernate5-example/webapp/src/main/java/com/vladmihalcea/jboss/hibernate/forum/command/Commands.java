package com.vladmihalcea.jboss.hibernate.forum.command;

import java.util.Arrays;
import java.util.List;

/**
 * <code>Commands</code> composes commands.
 *
 * @author Vlad Mihalcea
 */
public final class Commands {

    private Commands() {
    }

    /**
     * Run the given commands in the transaction described by the definition. The {@code REQUIRED} commands share
     * that transaction, and its Session, while the {@code REQUIRES_NEW} ones run in a nested transaction.
     *
     * @param name       the name of the composite command
     * @param definition the transaction of the composite command
     * @param commands   the commands to run, in order
     * @return the composite command
     */
    public static Command inTransaction(String name, TransactionDefinition definition, Command... commands) {
        return new CompositeCommand(name, definition, Arrays.asList(commands));
    }

    private static final class CompositeCommand implements Command {

        private final String name;

        private final TransactionDefinition transaction;

        private final List<Command> commands;

        private CompositeCommand(String name, TransactionDefinition transaction, List<Command> commands) {
            this.name = name;
            this.transaction = transaction;
            this.commands = commands;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public TransactionDefinition transaction() {
            return transaction;
        }

        @Override
        public void execute(CommandContext context) {
            for (Command command : commands) {
                context.run(command);
            }
        }
    }
}
