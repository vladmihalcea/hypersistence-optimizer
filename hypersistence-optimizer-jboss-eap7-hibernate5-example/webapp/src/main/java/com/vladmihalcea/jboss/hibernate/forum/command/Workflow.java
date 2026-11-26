package com.vladmihalcea.jboss.hibernate.forum.command;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * <code>Workflow</code> is a named chain of commands, run one after the other, each in the transaction it declares.
 * The chain stops at the first failing step.
 *
 * @author Vlad Mihalcea
 */
public final class Workflow {

    private final String name;

    private final List<Command> steps;

    /**
     * @param name  the workflow name
     * @param steps the workflow steps
     */
    public Workflow(String name, List<Command> steps) {
        this.name = name;
        this.steps = Collections.unmodifiableList(steps);
    }

    public static Workflow of(String name, Command... steps) {
        return new Workflow(name, Arrays.asList(steps));
    }

    public String name() {
        return name;
    }

    public List<Command> steps() {
        return steps;
    }
}
