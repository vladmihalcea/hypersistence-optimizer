package com.vladmihalcea.jboss.hibernate.monitor.statistics;

import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.transaction.TransactionContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.model.domain.NavigableRole;
import org.hibernate.stat.internal.StatisticsImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

/**
 * <code>TransactionStatistics</code> extends the Hibernate {@link StatisticsImpl}, so the SessionFactory-level
 * statistics are still collected, but it also attributes every statistics event to the Hibernate transaction
 * running on the current thread. This way, the transaction summary shows how many entities were loaded,
 * lazily fetched (N+1 query issues), inserted, updated, or deleted, how many entity queries were executed, and
 * how many times the persistence context was flushed.
 * <p>
 * It requires {@code hibernate.generate_statistics=true}, as Hibernate doesn't call the statistics callbacks
 * otherwise.
 *
 * @author Vlad Mihalcea
 */
public class TransactionStatistics extends StatisticsImpl {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransactionStatistics.class);

    private final transient HibernateMonitor monitor;

    public TransactionStatistics(SessionFactoryImplementor sessionFactory, HibernateMonitor monitor) {
        super(sessionFactory);
        this.monitor = monitor;
    }

    @Override
    public void connect() {
        super.connect();
        current(TransactionContext::connectionAcquired);
    }

    @Override
    public void loadEntity(String entityName) {
        super.loadEntity(entityName);
        current(TransactionContext::entityLoaded);
    }

    @Override
    public void fetchEntity(String entityName) {
        super.fetchEntity(entityName);
        current(TransactionContext::entityFetched);
        LOGGER.debug("Entity [{}] was fetched lazily", entityName);
    }

    @Override
    public void insertEntity(String entityName) {
        super.insertEntity(entityName);
        current(TransactionContext::entityInserted);
    }

    @Override
    public void updateEntity(String entityName) {
        super.updateEntity(entityName);
        current(TransactionContext::entityUpdated);
    }

    @Override
    public void deleteEntity(String entityName) {
        super.deleteEntity(entityName);
        current(TransactionContext::entityDeleted);
    }

    @Override
    public void optimisticFailure(String entityName) {
        super.optimisticFailure(entityName);
        current(TransactionContext::optimisticFailure);
        LOGGER.warn("Optimistic locking failure for entity [{}]", entityName);
    }

    @Override
    public void loadCollection(String role) {
        super.loadCollection(role);
        current(TransactionContext::collectionLoaded);
    }

    @Override
    public void fetchCollection(String role) {
        super.fetchCollection(role);
        current(TransactionContext::collectionFetched);
        LOGGER.debug("Collection [{}] was fetched lazily", role);
    }

    @Override
    public void updateCollection(String role) {
        super.updateCollection(role);
        current(TransactionContext::collectionUpdated);
    }

    @Override
    public void recreateCollection(String role) {
        super.recreateCollection(role);
        current(TransactionContext::collectionUpdated);
    }

    @Override
    public void removeCollection(String role) {
        super.removeCollection(role);
        current(TransactionContext::collectionUpdated);
    }

    @Override
    public void entityCacheHit(NavigableRole entityName, String regionName) {
        super.entityCacheHit(entityName, regionName);
        current(TransactionContext::cacheHit);
        LOGGER.debug("Entity [{}] was found in the [{}] second-level cache region", entityName.getFullPath(), regionName);
    }

    @Override
    public void entityCacheMiss(NavigableRole entityName, String regionName) {
        super.entityCacheMiss(entityName, regionName);
        current(TransactionContext::cacheMiss);
    }

    @Override
    public void entityCachePut(NavigableRole entityName, String regionName) {
        super.entityCachePut(entityName, regionName);
        current(TransactionContext::cachePut);
    }

    @Override
    public void collectionCacheHit(NavigableRole collectionRole, String regionName) {
        super.collectionCacheHit(collectionRole, regionName);
        current(TransactionContext::cacheHit);
    }

    @Override
    public void collectionCacheMiss(NavigableRole collectionRole, String regionName) {
        super.collectionCacheMiss(collectionRole, regionName);
        current(TransactionContext::cacheMiss);
    }

    @Override
    public void collectionCachePut(NavigableRole collectionRole, String regionName) {
        super.collectionCachePut(collectionRole, regionName);
        current(TransactionContext::cachePut);
    }

    @Override
    public void queryExecuted(String query, int rows, long time) {
        super.queryExecuted(query, rows, time);
        monitor.queryExecuted(time);
        current(TransactionContext::entityQueryExecuted);
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("Query [{}] returned {} rows in {} ms", singleLine(query), rows, time);
        }
    }

    private static String singleLine(String query) {
        return query == null ? null : query.trim().replaceAll("\\s+", " ");
    }

    private static void current(Consumer<TransactionContext> action) {
        TransactionContext context = TransactionContext.current();
        if (context != null) {
            action.accept(context);
        }
    }
}
