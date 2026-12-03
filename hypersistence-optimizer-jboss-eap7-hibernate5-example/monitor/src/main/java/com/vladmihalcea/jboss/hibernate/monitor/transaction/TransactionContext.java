package com.vladmihalcea.jboss.hibernate.monitor.transaction;

import com.vladmihalcea.jboss.hibernate.monitor.lock.TransactionLocks;
import io.hypersistence.tsid.TSID;
import org.slf4j.MDC;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * <code>TransactionContext</code> describes a running Hibernate transaction.
 * <p>
 * When the transaction starts, it gets a time-sorted unique identifier (TSID) that's added to the
 * {@value #MDC_TRANSACTION_ID} MDC entry, so every log line written by the current thread until the transaction
 * ends (SQL statements, Hibernate logs, application logs) is linked to the transaction. In JBoss, the SLF4J MDC is
 * backed by the JBoss LogManager MDC, so the {@code %X{txId}} pattern works for every log category.
 * <p>
 * The context is also bound to the current thread, so the JDBC listener and the Hibernate Statistics callbacks,
 * which don't know which Session they belong to, can attribute their counters to the current transaction.
 * Nested transactions (a second Session started a transaction while the first one is active on the same thread)
 * are supported: the outer context and its MDC entries are restored when the inner transaction ends.
 * <p>
 * A Hibernate Session is single-threaded, so the counters are not thread-safe on purpose.
 *
 * @author Vlad Mihalcea
 */
public final class TransactionContext {

    public static final String MDC_TRANSACTION_ID = "txId";

    public static final String MDC_DATABASE_TRANSACTION_ID = "dbTxId";

    private static final ThreadLocal<TransactionContext> CURRENT = new ThreadLocal<>();

    /*
     * The last transaction of the Session closed on the current thread, until another Session is opened on it.
     * It's a WeakReference, so a pooled JBoss worker thread doesn't keep the deployment class loader alive.
     */
    private static final ThreadLocal<WeakReference<TransactionContext>> CLOSED_SESSION = new ThreadLocal<>();

    private final String id = TSID.Factory.getTsid().toString();
    private final Object owner;
    private final UUID sessionId;
    private final String origin;
    private final long startNanos = System.nanoTime();
    private final TransactionContext previous;
    private final String previousTransactionIdMdc;
    private final String previousDatabaseTransactionIdMdc;

    private long endNanos;
    private boolean ended;
    private Boolean committed;
    private String databaseTransactionId;

    /* JDBC statements, as seen by the custom ConnectionProvider */
    private int statementCount;
    private int roundtripCount;
    private int failedStatementCount;
    private long statementMillis;
    private int updateStatementCount;
    private long updatedRowCount;

    /* The locks inspected after the statements, if enabled */
    private TransactionLocks locks;

    /* Hibernate Statistics */
    private int connectionCount;
    private int entityQueryCount;
    private int entityLoadCount;
    private int entityFetchCount;
    private int entityInsertCount;
    private int entityUpdateCount;
    private int entityDeleteCount;
    private int collectionLoadCount;
    private int collectionFetchCount;
    private int collectionUpdateCount;
    private int optimisticFailureCount;

    /* Session events */
    private int flushCount;
    private long flushNanos;
    private int flushedEntityCount;

    /* Persistence context at the end of the transaction */
    private int managedEntityCount;
    private int managedCollectionCount;

    /* Hypersistence Optimizer runtime events triggered by this transaction */
    private List<String> optimizerEvents;

    /* Second-level cache */
    private int cacheHitCount;
    private int cacheMissCount;
    private int cachePutCount;

    /* The container-managed JTA transaction the Session joined, if any */
    private String jtaTransactionId;

    private TransactionContext(Object owner, UUID sessionId, String origin, TransactionContext previous) {
        this.owner = owner;
        this.sessionId = sessionId;
        this.origin = origin;
        this.previous = previous;
        this.previousTransactionIdMdc = MDC.get(MDC_TRANSACTION_ID);
        this.previousDatabaseTransactionIdMdc = MDC.get(MDC_DATABASE_TRANSACTION_ID);
    }

    /**
     * Start a new transaction context, bind it to the current thread, and set the MDC entries.
     *
     * @param owner     the monitor of the SessionFactory that runs the transaction
     * @param sessionId the Hibernate Session identifier
     * @param origin    the application method that started the transaction
     * @return transaction context
     */
    public static TransactionContext begin(Object owner, UUID sessionId, String origin) {
        CLOSED_SESSION.remove();
        TransactionContext context = new TransactionContext(owner, sessionId, origin, CURRENT.get());
        CURRENT.set(context);
        MDC.put(MDC_TRANSACTION_ID, context.id);
        MDC.remove(MDC_DATABASE_TRANSACTION_ID);
        return context;
    }

    /**
     * Get the transaction context bound to the current thread.
     *
     * @return the current transaction context, or {@code null} if there is no running transaction
     */
    public static TransactionContext current() {
        return CURRENT.get();
    }

    /**
     * Remember the last transaction of a Session that is being closed on the current thread, as some tools
     * (e.g., the Hypersistence Optimizer N+1 query check) report their findings after the Session is closed.
     *
     * @param lastContext the last transaction of the closed Session
     */
    static void sessionClosed(TransactionContext lastContext) {
        CLOSED_SESSION.set(new WeakReference<>(lastContext));
    }

    /**
     * Forget the closed Session transaction, since a new Session is opened on the current thread.
     */
    static void sessionOpened() {
        CLOSED_SESSION.remove();
    }

    /**
     * Get the last transaction of the Session closed on the current thread, if no other Session was opened since.
     *
     * @param owner the monitor of the SessionFactory that ran the transaction
     * @return the last transaction of the closed Session, or {@code null}
     */
    public static TransactionContext closedSession(Object owner) {
        WeakReference<TransactionContext> reference = CLOSED_SESSION.get();
        TransactionContext context = reference != null ? reference.get() : null;
        return context != null && context.owner == owner ? context : null;
    }

    /**
     * Mark the transaction as completed.
     *
     * @param committed whether the transaction was committed or rolled back
     */
    void complete(boolean committed) {
        this.committed = committed;
        this.endNanos = System.nanoTime();
    }

    /**
     * Unbind the context from the current thread and restore the MDC entries of the outer transaction, if any.
     */
    void end() {
        if (ended) {
            return;
        }
        ended = true;
        if (endNanos == 0) {
            endNanos = System.nanoTime();
        }
        if (CURRENT.get() == this) {
            TransactionContext outer = previous;
            while (outer != null && outer.ended) {
                outer = outer.previous;
            }
            if (outer != null) {
                CURRENT.set(outer);
            } else {
                CURRENT.remove();
            }
            restoreMdc(MDC_TRANSACTION_ID, previousTransactionIdMdc);
            restoreMdc(MDC_DATABASE_TRANSACTION_ID, previousDatabaseTransactionIdMdc);
        }
    }

    private static void restoreMdc(String key, String value) {
        if (value != null) {
            MDC.put(key, value);
        } else {
            MDC.remove(key);
        }
    }

    public String getId() {
        return id;
    }

    public UUID getSessionId() {
        return sessionId;
    }

    public String getOrigin() {
        return origin;
    }

    public long getDurationNanos() {
        return (endNanos != 0 ? endNanos : System.nanoTime()) - startNanos;
    }

    public long getDurationMillis() {
        return TimeUnit.NANOSECONDS.toMillis(getDurationNanos());
    }

    public Boolean getCommitted() {
        return committed;
    }

    public String getDatabaseTransactionId() {
        return databaseTransactionId;
    }

    public boolean hasDatabaseTransactionId() {
        return databaseTransactionId != null;
    }

    void setDatabaseTransactionId(String databaseTransactionId) {
        this.databaseTransactionId = databaseTransactionId;
        if (CURRENT.get() == this) {
            MDC.put(MDC_DATABASE_TRANSACTION_ID, databaseTransactionId);
        }
    }

    public int getStatementCount() {
        return statementCount;
    }

    public int getRoundtripCount() {
        return roundtripCount;
    }

    public int getEntityQueryCount() {
        return entityQueryCount;
    }

    public int getConnectionCount() {
        return connectionCount;
    }

    public int getEntityLoadCount() {
        return entityLoadCount;
    }

    public int getEntityFetchCount() {
        return entityFetchCount;
    }

    public int getEntityInsertCount() {
        return entityInsertCount;
    }

    public int getEntityUpdateCount() {
        return entityUpdateCount;
    }

    public int getEntityDeleteCount() {
        return entityDeleteCount;
    }

    public int getCollectionLoadCount() {
        return collectionLoadCount;
    }

    public int getCollectionFetchCount() {
        return collectionFetchCount;
    }

    public int getFlushCount() {
        return flushCount;
    }

    public int getManagedEntityCount() {
        return managedEntityCount;
    }

    public int getManagedCollectionCount() {
        return managedCollectionCount;
    }

    /**
     * A JDBC statement execution was intercepted by the custom ConnectionProvider.
     *
     * @param statements    number of SQL statements sent (a batch counts all its statements)
     * @param elapsedMillis execution time
     * @param success       whether the execution succeeded
     */
    public void statementExecuted(int statements, long elapsedMillis, boolean success) {
        statementCount += statements;
        roundtripCount++;
        statementMillis += elapsedMillis;
        if (!success) {
            failedStatementCount++;
        }
    }

    /**
     * A DML statement (or batch) reported its JDBC update count.
     *
     * @param rowCount the number of rows the statement inserted, updated, or deleted
     */
    public void rowsUpdated(long rowCount) {
        updateStatementCount++;
        updatedRowCount += rowCount;
    }

    public long getUpdatedRowCount() {
        return updatedRowCount;
    }

    /**
     * @param owner a SessionFactory monitor
     * @return whether the transaction runs on the SessionFactory of the given monitor
     */
    public boolean isOwnedBy(Object owner) {
        return this.owner == owner;
    }

    /**
     * Get the lock inspections of this transaction, creating them on the first call.
     *
     * @return the transaction locks
     */
    public TransactionLocks getLocks() {
        if (locks == null) {
            locks = new TransactionLocks();
        }
        return locks;
    }

    public void connectionAcquired() {
        connectionCount++;
    }

    /**
     * An entity query (JPQL/HQL, Criteria, or native SQL through the Query API) was executed. Unlike the SQL
     * statements, it doesn't count the entity loads by id, the lazy fetches, or the flush statements.
     */
    public void entityQueryExecuted() {
        entityQueryCount++;
    }

    public void entityLoaded() {
        entityLoadCount++;
    }

    public void entityFetched() {
        entityFetchCount++;
    }

    public void entityInserted() {
        entityInsertCount++;
    }

    public void entityUpdated() {
        entityUpdateCount++;
    }

    public void entityDeleted() {
        entityDeleteCount++;
    }

    public void collectionLoaded() {
        collectionLoadCount++;
    }

    public void collectionFetched() {
        collectionFetchCount++;
    }

    public void collectionUpdated() {
        collectionUpdateCount++;
    }

    public void optimisticFailure() {
        optimisticFailureCount++;
    }

    void flushed(long nanos, int entities) {
        flushCount++;
        flushNanos += nanos;
        flushedEntityCount += entities;
    }

    void persistenceContextSize(int entities, int collections) {
        this.managedEntityCount = entities;
        this.managedCollectionCount = collections;
    }

    /**
     * A Hypersistence Optimizer event was triggered while this transaction was running.
     *
     * @param eventName the event type
     */
    public void optimizerEvent(String eventName) {
        if (optimizerEvents == null) {
            optimizerEvents = new ArrayList<>();
        }
        optimizerEvents.add(eventName);
    }

    public List<String> getOptimizerEvents() {
        return optimizerEvents != null ? Collections.unmodifiableList(optimizerEvents) : Collections.<String>emptyList();
    }

    public void cacheHit() {
        cacheHitCount++;
    }

    public void cacheMiss() {
        cacheMissCount++;
    }

    public void cachePut() {
        cachePutCount++;
    }

    public int getCacheHitCount() {
        return cacheHitCount;
    }

    public int getCacheMissCount() {
        return cacheMissCount;
    }

    public int getCachePutCount() {
        return cachePutCount;
    }

    public String getJtaTransactionId() {
        return jtaTransactionId;
    }

    void setJtaTransactionId(String jtaTransactionId) {
        this.jtaTransactionId = jtaTransactionId;
    }

    /**
     * Summarize what the transaction did.
     *
     * @return transaction summary
     */
    public String summary() {
        StringBuilder summary = new StringBuilder()
            .append("sql=[statements=").append(statementCount)
            .append(", roundtrips=").append(roundtripCount)
            .append(", time=").append(statementMillis).append(" ms");
        if (updateStatementCount > 0) {
            summary.append(", updatedRows=").append(updatedRowCount);
        }
        if (failedStatementCount > 0) {
            summary.append(", failed=").append(failedStatementCount);
        }
        summary
            .append("], entityQueries=").append(entityQueryCount)
            .append(", entities=[loaded=").append(entityLoadCount)
            .append(", fetched=").append(entityFetchCount)
            .append(", inserted=").append(entityInsertCount)
            .append(", updated=").append(entityUpdateCount)
            .append(", deleted=").append(entityDeleteCount)
            .append("], collections=[loaded=").append(collectionLoadCount)
            .append(", fetched=").append(collectionFetchCount)
            .append(", updated=").append(collectionUpdateCount)
            .append("], flushes=[count=").append(flushCount)
            .append(", entities=").append(flushedEntityCount)
            .append(", time=").append(TimeUnit.NANOSECONDS.toMillis(flushNanos)).append(" ms")
            .append("], connections=").append(connectionCount)
            .append(", persistenceContext=[entities=").append(managedEntityCount)
            .append(", collections=").append(managedCollectionCount)
            .append("]");
        if (optimisticFailureCount > 0) {
            summary.append(", optimisticFailures=").append(optimisticFailureCount);
        }
        if (cacheHitCount > 0 || cacheMissCount > 0 || cachePutCount > 0) {
            summary.append(", secondLevelCache=[hits=").append(cacheHitCount)
                .append(", misses=").append(cacheMissCount)
                .append(", puts=").append(cachePutCount)
                .append("]");
        }
        if (jtaTransactionId != null) {
            summary.append(", jtaTxId=").append(jtaTransactionId);
        }
        if (optimizerEvents != null) {
            summary.append(", optimizerEvents=").append(optimizerEvents);
        }
        if (databaseTransactionId != null) {
            summary.append(", dbTxId=").append(databaseTransactionId);
        }
        if (locks != null && !locks.getBlockedSessions().isEmpty()) {
            summary.append(", blockedSessions=").append(locks.getBlockedSessions().size());
        }
        return summary.toString();
    }

    @Override
    public String toString() {
        return "TransactionContext{id=" + id + ", sessionId=" + sessionId + ", origin=" + origin + "}";
    }
}
