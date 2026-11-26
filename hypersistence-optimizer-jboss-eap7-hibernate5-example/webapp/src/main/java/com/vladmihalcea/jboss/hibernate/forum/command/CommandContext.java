package com.vladmihalcea.jboss.hibernate.forum.command;

import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import io.hypersistence.tsid.TSID;
import org.hibernate.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * <code>CommandContext</code> is passed to every command of a workflow. It carries:
 * <ul>
 *     <li>the workflow data the commands exchange (e.g., the entity fetched by a step and saved by a later one),</li>
 *     <li>the services the commands use (e.g., the external moderation service, the JMS publisher),</li>
 *     <li>the Session of the transaction the current command runs in, provided by the {@link TransactionStrategy},</li>
 *     <li>the execution record of every command, with the transaction it ran in.</li>
 * </ul>
 * While the workflow runs, the {@value #MDC_WORKFLOW_ID} MDC entry links the log lines of all its transactions.
 * <p>
 * A context belongs to a single workflow run, so it's not thread-safe.
 *
 * @author Vlad Mihalcea
 */
public class CommandContext {

    private static final Logger LOGGER = LoggerFactory.getLogger(CommandContext.class);

    public static final String MDC_WORKFLOW_ID = "workflowId";

    private final String workflowId = TSID.Factory.getTsid().toString();

    private final TransactionStrategy transactionStrategy;

    private final Map<String, Object> attributes = new LinkedHashMap<>();

    private final Map<Class<?>, Object> services = new HashMap<>();

    private final Deque<TransactionScope> scopes = new ArrayDeque<>();

    private final List<StepExecution> executions = new ArrayList<>();

    private int depth;

    public CommandContext(TransactionStrategy transactionStrategy) {
        this.transactionStrategy = transactionStrategy;
    }

    public String getWorkflowId() {
        return workflowId;
    }

    public TransactionStrategy getTransactionStrategy() {
        return transactionStrategy;
    }

    /* Workflow data */

    public CommandContext put(String key, Object value) {
        attributes.put(key, value);
        return this;
    }

    public <T> T get(String key, Class<T> type) {
        return type.cast(attributes.get(key));
    }

    public <T> T require(String key, Class<T> type) {
        T value = get(key, type);
        if (value == null) {
            throw new IllegalStateException("The [" + key + "] attribute is missing from the workflow context");
        }
        return value;
    }

    /* Services */

    public <T> CommandContext withService(Class<T> type, T service) {
        services.put(type, service);
        return this;
    }

    public <T> T service(Class<T> type) {
        Object service = services.get(type);
        if (service == null) {
            throw new IllegalStateException("The [" + type.getSimpleName() + "] service is missing from the workflow context");
        }
        return type.cast(service);
    }

    /* Transactions */

    /**
     * @return the Session of the transaction the current command runs in
     * @throws IllegalStateException if the command runs without a transaction
     */
    public Session session() {
        TransactionScope scope = scopes.peek();
        if (scope == null || !scope.isTransactional()) {
            throw new IllegalStateException("The current command runs without a transaction, so it cannot use a Session");
        }
        return scope.session();
    }

    /**
     * @return whether the current command runs in a transaction
     */
    public boolean inTransaction() {
        TransactionScope scope = scopes.peek();
        return scope != null && scope.isTransactional();
    }

    /**
     * Run the work in the given scope. The transaction strategies call it once the transaction is set up.
     *
     * @param scope the scope of the work
     * @param work  the command execution
     */
    public void withScope(TransactionScope scope, Runnable work) {
        scopes.push(scope);
        try {
            work.run();
        } finally {
            scopes.pop();
        }
    }

    /* Execution */

    /**
     * Run a command in the transaction it declares, and record its execution.
     *
     * @param command the command to run
     */
    public void run(Command command) {
        StepExecution execution = new StepExecution(depth, command.name(), command.transaction());
        executions.add(execution);
        depth++;
        try {
            transactionStrategy.execute(command.transaction(), this, () -> {
                try {
                    command.execute(this);
                } finally {
                    execution.capture(TransactionContext.current());
                }
            });
            execution.completed();
        } catch (RuntimeException e) {
            execution.failed(e);
            throw e;
        } finally {
            depth--;
        }
    }

    /**
     * Run the workflow steps, one after the other, until one of them fails.
     *
     * @param workflow the workflow to run
     * @return the workflow report, which also describes the failure, if any
     */
    public WorkflowReport runWorkflow(Workflow workflow) {
        String previousWorkflowId = MDC.get(MDC_WORKFLOW_ID);
        MDC.put(MDC_WORKFLOW_ID, workflowId);
        long startNanos = System.nanoTime();
        String error = null;
        try {
            LOGGER.info("Workflow [{}] {} started with the {} transaction strategy", workflow.name(), workflowId, transactionStrategy.name());
            for (Command step : workflow.steps()) {
                run(step);
            }
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        WorkflowReport report = new WorkflowReport(
            workflow.name(),
            workflowId,
            transactionStrategy.name(),
            error == null,
            error,
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos),
            new ArrayList<>(executions)
        );
        try {
            if (report.succeeded()) {
                LOGGER.info("{}", report);
            } else {
                LOGGER.warn("{}", report);
            }
        } finally {
            if (previousWorkflowId != null) {
                MDC.put(MDC_WORKFLOW_ID, previousWorkflowId);
            } else {
                MDC.remove(MDC_WORKFLOW_ID);
            }
        }
        return report;
    }
}
