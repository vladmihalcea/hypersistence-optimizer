package com.vladmihalcea.jboss.hibernate.monitor;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.Slf4jReporter;
import com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Post;
import com.vladmihalcea.jboss.hibernate.monitor.domain.PostComment;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Tag;
import com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.JmxMetricReporter;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.SessionMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.MDC;

import javax.management.MalformedObjectNameException;
import javax.persistence.EntityManager;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Vlad Mihalcea
 */
public class HibernateMonitorTest extends AbstractMonitorTest {

    @Override
    protected void additionalSettings(Map<String, Object> settings) {
        settings.put(MonitorSettings.TRANSACTION_TIME_THRESHOLD_MILLIS, 50);
    }

    @Test
    public void testTransactionStartAndSqlStatementsAreLinkedByTxId() {
        Long postId = doInJPA(entityManager -> {
            Post post = new Post()
                .setTitle("High-Performance Java Persistence")
                .addComment(new PostComment().setReview("Excellent"))
                .addComment(new PostComment().setReview("Must read"));
            entityManager.persist(post);
            return post.getId();
        });
        assertNotNull(postId);

        List<ILoggingEvent> startEvents = logs.events(SessionMonitor.class, "started by");
        assertEquals(1, startEvents.size());
        ILoggingEvent startEvent = startEvents.get(0);
        String txId = startEvent.getMDCPropertyMap().get(TransactionContext.MDC_TRANSACTION_ID);
        assertNotNull(txId);
        assertTrue(startEvent.getFormattedMessage().contains("Transaction [" + txId + "]"));
        // The origin is the application method that started the transaction
        assertTrue(
            startEvent.getFormattedMessage().contains(
                getClass().getName() + ".testTransactionStartAndSqlStatementsAreLinkedByTxId"
            ),
            startEvent.getFormattedMessage()
        );

        List<ILoggingEvent> sqlEvents = logs.events(MonitoringConnectionProvider.SQL_LOGGER);
        List<ILoggingEvent> insertEvents = sqlEvents.stream()
            .filter(event -> event.getFormattedMessage().contains("insert into"))
            .collect(Collectors.toList());
        // the Post INSERT and the PostComment INSERT batch
        assertEquals(2, insertEvents.size());
        for (ILoggingEvent sqlEvent : sqlEvents) {
            assertEquals(txId, sqlEvent.getMDCPropertyMap().get(TransactionContext.MDC_TRANSACTION_ID), sqlEvent.getFormattedMessage());
        }

        ILoggingEvent commitEvent = single(logs.events(SessionMonitor.class, "committed after"));
        assertEquals(txId, commitEvent.getMDCPropertyMap().get(TransactionContext.MDC_TRANSACTION_ID));
        assertTrue(commitEvent.getFormattedMessage().contains("inserted=3"), commitEvent.getFormattedMessage());

        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));

        logs.clear();
        doInJPA(entityManager -> {
            entityManager.find(Post.class, postId);
        });
        String secondTxId = single(logs.events(SessionMonitor.class, "started by"))
            .getMDCPropertyMap()
            .get(TransactionContext.MDC_TRANSACTION_ID);
        assertNotEquals(txId, secondTxId);
        ILoggingEvent selectEvent = single(
            logs.events(MonitoringConnectionProvider.SQL_LOGGER).stream()
                .filter(event -> event.getFormattedMessage().contains("from post"))
                .collect(Collectors.toList())
        );
        assertEquals(secondTxId, selectEvent.getMDCPropertyMap().get(TransactionContext.MDC_TRANSACTION_ID));
    }

    @Test
    public void testPersistenceContextIsPrintedAtCommit() {
        LOGGER.info("Create Post");
        Long postId = createPost("High-Performance Java Persistence", 2);
        logs.clear();

        ExecutorService executorService = Executors.newSingleThreadExecutor();
        Future future = executorService.submit(() -> {
            try {
                doInJPA(entityManager -> {
                    try {
                        Post post = entityManager.createQuery("""
                        select p
                        from Post p
                        join fetch p.comments
                        where p.id = :id
                        """, Post.class)
                            .setParameter("id", postId)
                            .getSingleResult();

                        if(true) {
                            throw new IllegalArgumentException("Simulated exception to test persistence context printing");
                        }

                        post.setTitle("High-Performance Java Persistence, 2nd edition");
                    } catch (IllegalArgumentException e) {
                        LOGGER.error(e.getMessage());
                    }
                });
            } catch (Exception e) {
                Thread.currentThread().interrupt();
            }
            LOGGER.info("Fetch Post");
        });
        try {
            future.get();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        } catch (ExecutionException e) {
            throw new RuntimeException(e);
        }

        LOGGER.info("Fetch Post");
        doInJPA(entityManager -> {
            try {
                Post post = entityManager.createQuery("""
                        select p
                        from Post p
                        join fetch p.comments
                        where p.id = :id
                        """, Post.class)
                    .setParameter("id", postId)
                    .getSingleResult();

                if(true) {
                    throw new IllegalArgumentException("Simulated exception to test persistence context printing");
                }

                post.setTitle("High-Performance Java Persistence, 2nd edition");
            } catch (IllegalArgumentException e) {
                LOGGER.error(e.getMessage());
            }
        });

        ILoggingEvent persistenceContextEvent = single(logs.events(SessionMonitor.class, "Persistence context of Session"));
        String persistenceContext = persistenceContextEvent.getFormattedMessage();
        assertTrue(persistenceContext.contains("contains 3 entities and 1 collection"), persistenceContext);
        assertTrue(persistenceContext.contains("Post#" + postId + " {status=MANAGED"), persistenceContext);
        assertTrue(persistenceContext.contains("title=High-Performance Java Persistence, 2nd edition"), persistenceContext);
        assertTrue(persistenceContext.contains("version=1"), persistenceContext);
        assertTrue(persistenceContext.contains("post=Post#" + postId), persistenceContext);
        assertTrue(persistenceContext.contains("Post.comments#" + postId + " {initialized, size=2}"), persistenceContext);

        ILoggingEvent commitEvent = single(logs.events(SessionMonitor.class, "committed after"));
        String summary = commitEvent.getFormattedMessage();
        assertTrue(summary.contains("entityQueries=1"), summary);
        assertTrue(summary.contains("updated=1"), summary);
        assertTrue(summary.contains("connections=1"), summary);
        assertTrue(summary.contains("persistenceContext=[entities=3, collections=1]"), summary);
    }

    @Test
    public void testScalarQueryTransactionPrintsEmptyPersistenceContext() {
        long postCount = doInJPA(entityManager -> {
            return entityManager.createQuery("""
                    select count(p)
                    from Post p
                    """, Long.class)
                .getSingleResult();
        });
        assertEquals(0, postCount);

        ILoggingEvent persistenceContextEvent = single(logs.events(SessionMonitor.class, "Persistence context of Session"));
        String persistenceContext = persistenceContextEvent.getFormattedMessage();
        assertTrue(persistenceContext.contains("contains 0 entities and 0 collections"), persistenceContext);
        assertTrue(logs.events(SessionMonitor.class, "Could not print").isEmpty());
        single(logs.events(SessionMonitor.class, "committed after"));
    }

    @Test
    public void testRollbackPrintsPersistenceContextAndRestoresMdc() {
        doInJPA(entityManager -> {
            entityManager.persist(new Tag().setName("hibernate"));
        });
        logs.clear();

        assertThrows(RuntimeException.class, () -> doInJPA(entityManager -> {
            entityManager.persist(new Tag().setName("jboss"));
            entityManager.persist(new Tag().setName("hibernate"));
        }));

        ILoggingEvent persistenceContextEvent = single(logs.events(SessionMonitor.class, "Persistence context of Session"));
        String persistenceContext = persistenceContextEvent.getFormattedMessage();
        assertTrue(persistenceContext.contains("rolled back"), persistenceContext);
        assertTrue(persistenceContext.contains("name=jboss"), persistenceContext);
        assertTrue(persistenceContext.contains("name=hibernate"), persistenceContext);

        ILoggingEvent rollbackEvent = single(logs.events(SessionMonitor.class, "rolled back after"));
        assertTrue(rollbackEvent.getFormattedMessage().contains("failed=1"), rollbackEvent.getFormattedMessage());
        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));
        assertNull(TransactionContext.current());
    }

    @Test
    public void testLazyFetchingIsReportedInTheTransactionSummary() {
        for (int i = 1; i <= 3; i++) {
            createPost("Post " + i, 1);
        }
        logs.clear();

        doInJPA(entityManager -> {
            List<PostComment> comments = entityManager.createQuery("""
                    select pc
                    from PostComment pc
                    """, PostComment.class)
                .getResultList();
            for (PostComment comment : comments) {
                // N+1 query issue
                assertNotNull(comment.getPost().getTitle());
            }
        });

        ILoggingEvent commitEvent = single(logs.events(SessionMonitor.class, "committed after"));
        String summary = commitEvent.getFormattedMessage();
        assertTrue(summary.contains("sql=[statements=4"), summary);
        assertTrue(summary.contains("entityQueries=1"), summary);
        assertTrue(summary.contains("fetched=3"), summary);
    }

    @Test
    public void testMetricsAreRecordedAndExposedViaJmx() throws MalformedObjectNameException {
        Long postId = createPost("High-Performance Java Persistence", 2);
        doInJPA(entityManager -> {
            entityManager.find(Post.class, postId);
        });
        doInJPA(entityManager -> {
            entityManager.find(Post.class, postId).setTitle("High-Performance Java Persistence, 2nd edition");
        });

        MetricRegistry metricRegistry = metricRegistry();
        assertEquals(3, metricRegistry.timer(HibernateMonitor.TRANSACTION_MILLIS).getCount());
        assertEquals(3, metricRegistry.histogram(HibernateMonitor.STATEMENTS_PER_TRANSACTION_HISTOGRAM).getCount());
        assertEquals(3, metricRegistry.histogram(HibernateMonitor.MANAGED_ENTITIES_PER_TRANSACTION_HISTOGRAM).getCount());
        assertTrue(metricRegistry.timer(HibernateMonitor.STATEMENT_EXECUTION_MILLIS).getCount() >= 5);
        assertTrue(metricRegistry.timer(HibernateMonitor.CONNECTION_LEASE_MILLIS).getCount() >= 3);
        assertTrue(metricRegistry.timer(HibernateMonitor.FLUSH_MILLIS).getCount() >= 3);
        assertEquals(3L, metricRegistry.getGauges().get("hibernate.transactionCount").getValue());
        assertEquals(3L, metricRegistry.getGauges().get("hibernate.successfulTransactionCount").getValue());
        assertEquals(1L, metricRegistry.getGauges().get("hibernate.entityUpdateCount").getValue());

        Set<ObjectName> mbeans = ManagementFactory.getPlatformMBeanServer().queryNames(
            new ObjectName(JmxMetricReporter.class.getName() + "." + getClass().getSimpleName() + ":*"),
            null
        );
        assertTrue(
            mbeans.stream().anyMatch(name -> name.toString().contains(HibernateMonitor.TRANSACTION_MILLIS)),
            mbeans.toString()
        );

        Slf4jReporter logReporter = Slf4jReporter
            .forRegistry(metricRegistry)
            .outputTo(LOGGER)
            .build();
        logReporter.report();
    }

    @Test
    public void testNestedTransactionsRestoreTheOuterTransactionMdc() {
        doInJPA(outerEntityManager -> {
            String outerTxId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
            assertNotNull(outerTxId);
            outerEntityManager.persist(new Tag().setName("outer"));

            doInJPA(innerEntityManager -> {
                String innerTxId = MDC.get(TransactionContext.MDC_TRANSACTION_ID);
                assertNotNull(innerTxId);
                assertNotEquals(outerTxId, innerTxId);
                innerEntityManager.persist(new Tag().setName("inner"));
            });

            assertEquals(outerTxId, MDC.get(TransactionContext.MDC_TRANSACTION_ID));
            assertEquals(outerTxId, TransactionContext.current().getId());
        });
        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));
        assertEquals(2, logs.events(SessionMonitor.class, "committed after").size());
    }

    @Test
    public void testDatabaseTransactionIdIsAddedToTheMdc() {
        createPost("High-Performance Java Persistence", 1);

        ILoggingEvent commitEvent = single(logs.events(SessionMonitor.class, "committed after"));
        String databaseTransactionId = commitEvent.getMDCPropertyMap().get(TransactionContext.MDC_DATABASE_TRANSACTION_ID);
        assertNotNull(databaseTransactionId, commitEvent.getFormattedMessage());
        assertTrue(commitEvent.getFormattedMessage().contains("dbTxId=" + databaseTransactionId));
        assertNull(MDC.get(TransactionContext.MDC_DATABASE_TRANSACTION_ID));
    }

    @Test
    public void testSlowTransactionIsLoggedAsWarning() {
        doInJPA(entityManager -> {
            entityManager.persist(new Tag().setName("slow"));
            sleep(100);
        });
        ILoggingEvent slowEvent = single(logs.events(SessionMonitor.class, "exceeding the 50 ms threshold"));
        assertEquals("WARN", slowEvent.getLevel().toString());
    }

    @Test
    public void testSessionClosedWhileTransactionIsActive() {
        EntityManager entityManager = entityManagerFactory.createEntityManager();
        entityManager.getTransaction().begin();
        entityManager.persist(new Tag().setName("abandoned"));
        assertNotNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));
        entityManager.close();

        assertNull(MDC.get(TransactionContext.MDC_TRANSACTION_ID));
        assertNull(TransactionContext.current());
        single(logs.events(SessionMonitor.class, "was closed while transaction"));
    }

    private Long createPost(String title, int commentCount) {
        return doInJPA(entityManager -> {
            Post post = new Post().setTitle(title);
            for (int i = 1; i <= commentCount; i++) {
                post.addComment(new PostComment().setReview("Review " + i));
            }
            entityManager.persist(post);
            return post.getId();
        });
    }

    private static <T> T single(List<T> elements) {
        assertEquals(1, elements.size(), elements.toString());
        return elements.get(0);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
