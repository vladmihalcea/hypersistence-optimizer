package com.vladmihalcea.jboss.hibernate.forum.command;

/**
 * How a {@link Command} relates to the transaction of the command that runs it.
 * The semantics are the ones of the EJB transaction attributes.
 *
 * @author Vlad Mihalcea
 */
public enum Propagation {

    /**
     * Join the current transaction, so the command shares it, and its Session, with the other commands,
     * or start a new one if there is none.
     */
    REQUIRED,

    /**
     * Suspend the current transaction, if any, and run in a new, nested transaction, which commits or rolls back
     * independently of the outer one.
     */
    REQUIRES_NEW,

    /**
     * Suspend the current transaction, if any, and run without a transaction, e.g., to call an external service
     * without holding a database connection.
     */
    NOT_SUPPORTED
}
