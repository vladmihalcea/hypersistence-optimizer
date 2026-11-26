package com.vladmihalcea.jboss.hibernate.forum.command;

import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;

import java.util.concurrent.TimeUnit;

/**
 * <code>StepExecution</code> records the execution of a command: the transaction it declared, the transaction it
 * actually ran in (the monitor {@code txId}, the JTA and the database transaction ids), its outcome, and duration.
 * Comparing the transaction ids of the steps shows which ones shared a transaction.
 *
 * @author Vlad Mihalcea
 */
public final class StepExecution {

    public enum Outcome {
        RUNNING,
        COMPLETED,
        FAILED
    }

    private final int depth;

    private final String name;

    private final TransactionDefinition transaction;

    private final long startNanos = System.nanoTime();

    private long durationMillis;

    private Outcome outcome = Outcome.RUNNING;

    private String error;

    private String transactionId;

    private String jtaTransactionId;

    private String databaseTransactionId;

    StepExecution(int depth, String name, TransactionDefinition transaction) {
        this.depth = depth;
        this.name = name;
        this.transaction = transaction;
    }

    /**
     * Capture the transaction the command ran in. It's called at the end of the command, while the transaction is
     * still running, since a Session only joins a JTA transaction when the command uses it.
     */
    void capture(TransactionContext transactionContext) {
        if (transactionContext != null) {
            transactionId = transactionContext.getId();
            jtaTransactionId = transactionContext.getJtaTransactionId();
            databaseTransactionId = transactionContext.getDatabaseTransactionId();
        }
    }

    void completed() {
        finish(Outcome.COMPLETED);
    }

    void failed(Throwable throwable) {
        error = throwable.getClass().getSimpleName() + ": " + throwable.getMessage();
        finish(Outcome.FAILED);
    }

    private void finish(Outcome outcome) {
        this.outcome = outcome;
        this.durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    public int getDepth() {
        return depth;
    }

    public String getName() {
        return name;
    }

    public TransactionDefinition getTransaction() {
        return transaction;
    }

    public Outcome getOutcome() {
        return outcome;
    }

    public String getError() {
        return error;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public String getJtaTransactionId() {
        return jtaTransactionId;
    }

    public String getDatabaseTransactionId() {
        return databaseTransactionId;
    }

    public long getDurationMillis() {
        return durationMillis;
    }

    @Override
    public String toString() {
        StringBuilder line = new StringBuilder()
            .append(indentation(depth + 1))
            .append(name)
            .append(" [").append(transaction).append("] ")
            .append(outcome)
            .append(" in ").append(durationMillis).append(" ms, ");
        if (transactionId == null) {
            line.append("no transaction");
        } else {
            line.append("txId=").append(transactionId);
            if (jtaTransactionId != null) {
                line.append(", jtaTxId=").append(jtaTransactionId);
            }
            if (databaseTransactionId != null) {
                line.append(", dbTxId=").append(databaseTransactionId);
            }
        }
        if (error != null) {
            line.append(", error=").append(error);
        }
        return line.toString();
    }

    private static String indentation(int level) {
        StringBuilder indentation = new StringBuilder();
        for (int i = 0; i < level; i++) {
            indentation.append("  ");
        }
        return indentation.toString();
    }
}
