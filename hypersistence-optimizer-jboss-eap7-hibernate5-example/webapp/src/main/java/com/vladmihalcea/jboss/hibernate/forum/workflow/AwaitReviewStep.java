package com.vladmihalcea.jboss.hibernate.forum.workflow;

import com.vladmihalcea.jboss.hibernate.forum.command.Command;
import com.vladmihalcea.jboss.hibernate.forum.command.CommandContext;
import com.vladmihalcea.jboss.hibernate.forum.command.TransactionDefinition;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostStatus;
import org.hibernate.Session;
import org.hibernate.SessionFactory;

import java.time.Duration;

/**
 * Waits, without a transaction, until the message-driven bean has reviewed the post. Every poll reads the status
 * with an auto-commit query, so no transaction or connection is held while waiting.
 *
 * @author Vlad Mihalcea
 */
public class AwaitReviewStep implements Command {

    private static final long POLL_MILLIS = 200;

    private final Duration timeout;

    public AwaitReviewStep(Duration timeout) {
        this.timeout = timeout;
    }

    @Override
    public TransactionDefinition transaction() {
        return TransactionDefinition.NONE;
    }

    @Override
    public void execute(CommandContext context) {
        Long postId = context.require(WorkflowKeys.POST_ID, Long.class);
        SessionFactory sessionFactory = context.service(SessionFactory.class);
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            PostStatus status = readStatus(sessionFactory, postId);
            if (status == PostStatus.REVIEWED) {
                return;
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException(
                    "Post [" + postId + "] was not reviewed within " + timeout.getSeconds() + " seconds, its status is " + status
                );
            }
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private static PostStatus readStatus(SessionFactory sessionFactory, Long postId) {
        try (Session session = sessionFactory.openSession()) {
            return session.createQuery(
                    "select p.status " +
                    "from Post p " +
                    "where p.id = :id", PostStatus.class)
                .setParameter("id", postId)
                .getSingleResult();
        }
    }
}
