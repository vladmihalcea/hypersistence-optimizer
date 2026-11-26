package com.vladmihalcea.jboss.hibernate.forum;

import com.codahale.metrics.MetricRegistry;
import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;
import com.vladmihalcea.jboss.hibernate.forum.service.ForumService;
import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.DropwizardMetrics;
import com.vladmihalcea.jboss.hibernate.monitor.optimizer.TransactionEventHandler;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import org.hibernate.SessionFactory;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import javax.persistence.RollbackException;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the forum scenarios with the same {@code forum-local} persistence unit used in JBoss,
 * except for the DataSource, which is an HSQLDB in-memory database instead of the JNDI one.
 *
 * @author Vlad Mihalcea
 */
public class ForumServiceTest {

    private SessionFactory sessionFactory;

    private ForumService forumService;

    private HypersistenceOptimizer hypersistenceOptimizer;

    @BeforeEach
    public void init() {
        sessionFactory = TestSessionFactories.local("forum-test");
        hypersistenceOptimizer = PersistenceUnits.startHypersistenceOptimizer(sessionFactory);
        forumService = new ForumService(sessionFactory);
    }

    @AfterEach
    public void destroy() {
        if (hypersistenceOptimizer != null) {
            hypersistenceOptimizer.close();
        }
        if (sessionFactory != null) {
            sessionFactory.close();
        }
    }

    @Test
    public void testForumScenarios() {
        Long postId = forumService.createPost(
            "High-Performance Java Persistence",
            List.of("Excellent", "Must read"),
            List.of("java", "hibernate")
        );
        String post = forumService.findPost(postId);
        assertTrue(post.contains("title=High-Performance Java Persistence"), post);
        assertEquals(2, post.split("comment \\[").length - 1, post);
        assertEquals(2, post.split("tag \\[").length - 1, post);

        forumService.updatePostTitle(postId, "High-Performance Java Persistence, 2nd edition");
        post = forumService.findPost(postId);
        assertTrue(post.contains("title=High-Performance Java Persistence, 2nd edition, version=1"), post);

        forumService.createPost("Hypersistence Optimizer", List.of("Great tool"), List.of("hibernate"));
        assertEquals(3, forumService.findAllCommentsWithPostTitle().size());
        assertEquals(1, forumService.findPostTitles(1).size());

        // the JPA-bootstrapped SessionFactory wraps the commit-time flush failure into a RollbackException
        RollbackException rollback = assertThrows(RollbackException.class, () -> forumService.createTag("java"));
        assertInstanceOf(ConstraintViolationException.class, rollback.getCause().getCause());
        assertEquals(2L, forumService.slowTransaction(10));

        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));

        MetricRegistry metricRegistry = ((DropwizardMetrics) PersistenceUnits.monitor(sessionFactory).getMetrics())
            .getMetricRegistry();
        assertEquals(9, metricRegistry.timer(HibernateMonitor.TRANSACTION_MILLIS).getCount());
        assertEquals(8L, metricRegistry.getGauges().get("hibernate.successfulTransactionCount").getValue());

        List<String> optimizerEvents = hypersistenceOptimizer.getEvents().stream()
            .map(event -> event.getClass().getSimpleName())
            .collect(Collectors.toList());
        assertTrue(optimizerEvents.contains("SchemaGenerationEvent"), optimizerEvents.toString());
        assertTrue(optimizerEvents.contains("NPlusOneQueryEntityFetchingEvent"), optimizerEvents.toString());
        assertTrue(optimizerEvents.contains("PaginationWithoutOrderByEvent"), optimizerEvents.toString());
        assertEquals(
            (long) optimizerEvents.size(),
            metricRegistry.getGauges().get(TransactionEventHandler.METRIC_PREFIX + "eventCount").getValue()
        );
    }
}
