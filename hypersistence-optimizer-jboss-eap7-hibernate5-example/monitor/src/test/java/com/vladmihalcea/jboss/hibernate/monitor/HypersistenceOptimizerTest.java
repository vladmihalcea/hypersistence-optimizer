package com.vladmihalcea.jboss.hibernate.monitor;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Post;
import com.vladmihalcea.jboss.hibernate.monitor.domain.PostComment;
import com.vladmihalcea.jboss.hibernate.monitor.optimizer.TransactionEventHandler;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.SessionMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.config.JpaConfig;
import io.hypersistence.optimizer.core.event.Event;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs Hypersistence Optimizer next to the Hibernate monitor and checks that the Optimizer runtime events
 * are attributed to the transaction that triggered them.
 *
 * @author Vlad Mihalcea
 */
public class HypersistenceOptimizerTest extends AbstractMonitorTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(HypersistenceOptimizerTest.class);

    /**
     * The Hypersistence Optimizer SLF4J logger name
     */
    public static final String OPTIMIZER_LOGGER = "Hypersistence Optimizer";

    private HypersistenceOptimizer hypersistenceOptimizer;

    @BeforeEach
    public void initHypersistenceOptimizer() {
        hypersistenceOptimizer = new HypersistenceOptimizer(
            new JpaConfig(entityManagerFactory)
                .setEventHandler(new TransactionEventHandler(monitor()))
        );
    }

    @AfterEach
    public void closeHypersistenceOptimizer() {
        if (hypersistenceOptimizer != null) {
            hypersistenceOptimizer.close();
        }
    }

    @Test
    public void testMetadataScannerEvents() {
        List<String> eventTypes = eventTypes(hypersistenceOptimizer.getEvents());
        LOGGER.info("Hypersistence Optimizer metadata events: {}", eventTypes);
        assertTrue(eventTypes.contains("SchemaGenerationEvent"), eventTypes.toString());
        assertTrue(eventTypes.contains("StatisticsGenerationEvent"), eventTypes.toString());
        assertEquals(
            (long) hypersistenceOptimizer.getEvents().size(),
            metricRegistry().getGauges().get(TransactionEventHandler.METRIC_PREFIX + "eventCount").getValue()
        );
    }

    @Test
    public void testPaginationWithoutOrderByIsLinkedToTheTransaction() {
        for (int i = 1; i <= 3; i++) {
            createPost("Post " + i);
        }
        hypersistenceOptimizer.getEvents().clear();
        logs.clear();

        doInJPA(entityManager -> {
            List<Post> posts = entityManager.createQuery("""
                    select p
                    from Post p
                    """, Post.class)
                .setMaxResults(2)
                .getResultList();
            assertEquals(2, posts.size());
        });

        List<String> eventTypes = eventTypes(hypersistenceOptimizer.getEvents());
        LOGGER.info("Hypersistence Optimizer pagination events: {}", eventTypes);
        assertTrue(eventTypes.contains("PaginationWithoutOrderByEvent"), eventTypes.toString());

        String txId = txId(single(logs.events(SessionMonitor.class, "started by")));
        ILoggingEvent optimizerLogEvent = optimizerLogEvent("PaginationWithoutOrderByEvent");
        assertEquals(txId, optimizerLogEvent.getMDCPropertyMap().get(TransactionContext.MDC_TRANSACTION_ID));

        String summary = single(logs.events(SessionMonitor.class, "committed after")).getFormattedMessage();
        assertTrue(summary.contains("optimizerEvents=[PaginationWithoutOrderByEvent"), summary);
    }

    @Test
    public void testNPlusOneIsReportedByBothTheMonitorAndTheOptimizer() {
        for (int i = 1; i <= 3; i++) {
            createPost("Post " + i);
        }
        hypersistenceOptimizer.getEvents().clear();
        logs.clear();

        doInJPA(entityManager -> {
            Session session = entityManager.unwrap(Session.class);
            session.setDefaultReadOnly(true);
            session.setHibernateFlushMode(org.hibernate.FlushMode.MANUAL);
            List<PostComment> comments = entityManager.createQuery("""
                    select pc
                    from PostComment pc
                    order by pc.id
                    """, PostComment.class)
                .getResultList();
            for (PostComment comment : comments) {
                assertNotNull(comment.getPost().getTitle());
            }
        });

        List<String> eventTypes = eventTypes(hypersistenceOptimizer.getEvents());
        LOGGER.info("Hypersistence Optimizer N+1 events: {}", eventTypes);
        assertEquals(3, eventTypes.stream().filter("SecondaryQueryEntityFetchingEvent"::equals).count(), eventTypes.toString());
        assertTrue(eventTypes.contains("NPlusOneQueryEntityFetchingEvent"), eventTypes.toString());

        String txId = txId(single(logs.events(SessionMonitor.class, "started by")));

        // The secondary queries are reported while the transaction is running
        String summary = single(logs.events(SessionMonitor.class, "committed after")).getFormattedMessage();
        assertTrue(summary.contains("fetched=3"), summary);
        assertTrue(summary.contains("SecondaryQueryEntityFetchingEvent"), summary);
        assertEquals(txId, txId(optimizerLogEvent("SecondaryQueryEntityFetchingEvent")));

        // The N+1 query issue is reported after the Session is closed, but it's still linked to the transaction
        assertEquals(txId, txId(optimizerLogEvent("NPlusOneQueryEntityFetchingEvent")));
        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));

        // Once another EntityManager (Session) is opened, the closed one can no longer claim new events
        assertNotNull(TransactionContext.closedSession(monitor()));
        entityManagerFactory.createEntityManager().close();
        assertNull(TransactionContext.closedSession(monitor()));
    }

    private void createPost(String title) {
        doInJPA(entityManager -> {
            entityManager.persist(
                new Post()
                    .setTitle(title)
                    .addComment(new PostComment().setReview("Review of " + title))
            );
        });
    }

    private ILoggingEvent optimizerLogEvent(String eventType) {
        List<ILoggingEvent> events = logs.events(OPTIMIZER_LOGGER).stream()
            .filter(event -> event.getFormattedMessage().contains(eventType))
            .collect(Collectors.toList());
        assertFalse(events.isEmpty(), "No log event for " + eventType);
        return events.get(0);
    }

    private static List<String> eventTypes(List<Event> events) {
        return events.stream()
            .map(event -> event.getClass().getSimpleName())
            .collect(Collectors.toList());
    }

    private static String txId(ILoggingEvent event) {
        return event.getMDCPropertyMap().get(TransactionContext.MDC_TRANSACTION_ID);
    }

    private static <T> T single(List<T> elements) {
        assertEquals(1, elements.size(), elements.toString());
        return elements.get(0);
    }
}
