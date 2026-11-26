package com.vladmihalcea.jboss.hibernate.forum.command;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * <code>WorkflowReport</code> describes a workflow run: every step, with the transaction it ran in, and the outcome.
 *
 * @author Vlad Mihalcea
 */
public final class WorkflowReport {

    private final String workflow;
    private final String workflowId;
    private final String strategy;
    private final boolean succeeded;
    private final String error;
    private final long durationMillis;
    private final List<StepExecution> steps;

    public WorkflowReport(String workflow,
                          String workflowId,
                          String strategy,
                          boolean succeeded,
                          String error,
                          long durationMillis,
                          List<StepExecution> steps) {
        this.workflow = workflow;
        this.workflowId = workflowId;
        this.strategy = strategy;
        this.succeeded = succeeded;
        this.error = error;
        this.durationMillis = durationMillis;
        this.steps = Collections.unmodifiableList(steps);
    }

    public String workflow() {
        return workflow;
    }

    public String workflowId() {
        return workflowId;
    }

    public String strategy() {
        return strategy;
    }

    public boolean succeeded() {
        return succeeded;
    }

    public String error() {
        return error;
    }

    public long durationMillis() {
        return durationMillis;
    }

    public List<StepExecution> steps() {
        return steps;
    }

    /**
     * @param stepName the step name
     * @return the first execution of the given step
     */
    public StepExecution step(String stepName) {
        return steps.stream()
            .filter(step -> step.getName().equals(stepName))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("The [" + stepName + "] step was not executed: " + this));
    }

    /**
     * @return the distinct transaction ids of the steps, in execution order
     */
    public List<String> transactionIds() {
        return steps.stream()
            .map(StepExecution::getTransactionId)
            .filter(Objects::nonNull)
            .distinct()
            .collect(Collectors.toList());
    }

    @Override
    public String toString() {
        StringBuilder report = new StringBuilder()
            .append("Workflow [").append(workflow).append("] ")
            .append(workflowId)
            .append(" (").append(strategy).append(") ")
            .append(succeeded ? "COMPLETED" : "FAILED")
            .append(" in ").append(durationMillis).append(" ms");
        if (error != null) {
            report.append(": ").append(error);
        }
        for (StepExecution step : steps) {
            report.append('\n').append(step);
        }
        return report.toString();
    }
}
