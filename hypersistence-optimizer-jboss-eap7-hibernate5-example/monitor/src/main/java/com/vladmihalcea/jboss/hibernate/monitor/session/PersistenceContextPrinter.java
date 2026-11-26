package com.vladmihalcea.jboss.hibernate.monitor.session;

import org.hibernate.collection.spi.PersistentCollection;
import org.hibernate.engine.internal.StatefulPersistenceContext;
import org.hibernate.engine.spi.CollectionEntry;
import org.hibernate.engine.spi.EntityEntry;
import org.hibernate.engine.spi.PersistenceContext;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.persister.collection.CollectionPersister;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.proxy.LazyInitializer;

import java.lang.reflect.Array;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;

/**
 * <code>PersistenceContextPrinter</code> renders the content of the Hibernate Session: the managed entities with
 * their status, lock mode, version and loaded state, the uninitialized proxies, and the managed collections.
 * <p>
 * It never initializes a proxy or a lazy collection, so printing the persistence context doesn't change what the
 * transaction does. Associations are rendered as {@code EntityName#id}, and other values are rendered with
 * {@link String#valueOf(Object)}, truncated to {@value #MAX_VALUE_LENGTH} characters.
 *
 * @author Vlad Mihalcea
 */
public final class PersistenceContextPrinter {

    public static final int MAX_VALUE_LENGTH = 80;

    private PersistenceContextPrinter() {
    }

    /**
     * Print the persistence context of the given Session.
     *
     * @param session    Hibernate Session
     * @param maxEntries maximum number of entities and collections to print
     * @return the persistence context description
     */
    public static String print(SharedSessionContractImplementor session, int maxEntries) {
        PersistenceContext persistenceContext = session.getPersistenceContext();
        int entityCount = persistenceContext.getNumberOfManagedEntities();
        Map<?, ?> collectionEntries = persistenceContext.getCollectionEntries();
        int collectionCount = collectionEntries.size();

        StringBuilder output = new StringBuilder()
            .append("Persistence context of Session [").append(session.getSessionIdentifier()).append("] contains ")
            .append(entityCount).append(entityCount == 1 ? " entity" : " entities").append(" and ")
            .append(collectionCount).append(collectionCount == 1 ? " collection" : " collections");
        if (persistenceContext.isDefaultReadOnly()) {
            output.append(" (read-only by default)");
        }

        int printed = 0;
        for (Map.Entry<Object, EntityEntry> entityEntry : persistenceContext.reentrantSafeEntityEntries()) {
            if (printed++ == maxEntries) {
                output.append("\n\t... ").append(entityCount - maxEntries).append(" more entities");
                break;
            }
            appendEntity(output, session, entityEntry.getValue());
        }

        int proxyCount = 0;
        for (Object proxy : proxies(persistenceContext)) {
            LazyInitializer lazyInitializer = lazyInitializer(proxy);
            if (lazyInitializer != null && lazyInitializer.isUninitialized() && proxyCount++ < maxEntries) {
                output.append("\n\t")
                    .append(jpaEntityName(lazyInitializer.getEntityName())).append('#')
                    .append(lazyInitializer.getIdentifier())
                    .append(" {uninitialized proxy}");
            }
        }

        int collectionsPrinted = 0;
        for (Map.Entry<?, ?> collectionEntry : collectionEntries.entrySet()) {
            if (collectionsPrinted++ < maxEntries) {
                appendCollection(
                    output,
                    (PersistentCollection) collectionEntry.getKey(),
                    (CollectionEntry) collectionEntry.getValue()
                );
            }
        }
        if (collectionsPrinted > maxEntries) {
            output.append("\n\t... ").append(collectionsPrinted - maxEntries).append(" more collections");
        }
        return output.toString();
    }

    /**
     * The proxies by key are only exposed by the {@link StatefulPersistenceContext} implementation in Hibernate 5.3.
     */
    private static Collection<?> proxies(PersistenceContext persistenceContext) {
        if (persistenceContext instanceof StatefulPersistenceContext) {
            Map<?, ?> proxiesByKey = ((StatefulPersistenceContext) persistenceContext).getProxiesByKey();
            if (proxiesByKey != null) {
                return proxiesByKey.values();
            }
        }
        return Collections.emptyList();
    }

    private static void appendEntity(StringBuilder output, SharedSessionContractImplementor session, EntityEntry entry) {
        EntityPersister persister = entry.getPersister();
        output.append("\n\t")
            .append(jpaEntityName(persister.getEntityName())).append('#').append(entry.getId())
            .append(" {status=").append(entry.getStatus())
            .append(", lockMode=").append(entry.getLockMode());
        if (entry.getVersion() != null) {
            output.append(", version=").append(entry.getVersion());
        }
        if (entry.isReadOnly()) {
            output.append(", readOnly");
        }
        if (!entry.isExistsInDatabase()) {
            output.append(", notInDatabase");
        }
        output.append('}');

        Object[] loadedState = entry.getLoadedState();
        if (loadedState != null) {
            String[] propertyNames = persister.getPropertyNames();
            output.append(" loadedState=[");
            for (int i = 0; i < loadedState.length && i < propertyNames.length; i++) {
                if (i > 0) {
                    output.append(", ");
                }
                output.append(propertyNames[i]).append('=').append(render(session, loadedState[i]));
            }
            output.append(']');
        }
    }

    private static void appendCollection(StringBuilder output, PersistentCollection collection, CollectionEntry entry) {
        output.append("\n\t")
            .append(role(entry)).append('#').append(entry.getKey())
            .append(" {").append(collection.wasInitialized() ? "initialized, size=" + size(collection) : "uninitialized");
        if (collection.isDirty()) {
            output.append(", dirty");
        }
        output.append('}');
    }

    private static String render(SharedSessionContractImplementor session, Object value) {
        if (value == null) {
            return "null";
        }
        LazyInitializer lazyInitializer = lazyInitializer(value);
        if (lazyInitializer != null) {
            return jpaEntityName(lazyInitializer.getEntityName()) + "#" + lazyInitializer.getIdentifier()
                   + (lazyInitializer.isUninitialized() ? " (proxy)" : "");
        }
        if (value instanceof PersistentCollection) {
            PersistentCollection collection = (PersistentCollection) value;
            return collection.wasInitialized() ? "[" + size(collection) + " elements]" : "<uninitialized>";
        }
        EntityEntry entry = session.getPersistenceContext().getEntry(value);
        if (entry != null) {
            return jpaEntityName(entry.getPersister().getEntityName()) + "#" + entry.getId();
        }
        EntityPersister persister = session.getFactory().getMetamodel().entityPersisters().get(value.getClass().getName());
        if (persister != null) {
            return jpaEntityName(persister.getEntityName()) + "#" + persister.getIdentifier(value, session) + " (unmanaged)";
        }
        if (value.getClass().isArray()) {
            return value.getClass().getComponentType().getSimpleName() + "[" + Array.getLength(value) + "]";
        }
        String text = String.valueOf(value);
        return text.length() > MAX_VALUE_LENGTH ? text.substring(0, MAX_VALUE_LENGTH) + "..." : text;
    }

    private static LazyInitializer lazyInitializer(Object value) {
        return value instanceof HibernateProxy ? ((HibernateProxy) value).getHibernateLazyInitializer() : null;
    }

    /**
     * Render the entity name as {@code Post} instead of {@code com.acme.domain.Post}, which is the default JPA
     * entity name (Hibernate 5.3 persisters don't expose the JPA entity name).
     */
    private static String jpaEntityName(String entityName) {
        int lastDot = entityName.lastIndexOf('.');
        return lastDot < 0 ? entityName : entityName.substring(lastDot + 1);
    }

    /**
     * Render the collection role as {@code Post.comments} instead of {@code com.acme.domain.Post.comments}.
     */
    private static String role(CollectionEntry entry) {
        CollectionPersister persister = entry.getLoadedPersister() != null
            ? entry.getLoadedPersister()
            : entry.getCurrentPersister();
        if (persister == null) {
            return entry.getRole();
        }
        EntityPersister owner = persister.getOwnerEntityPersister();
        String role = persister.getRole();
        return role.startsWith(owner.getEntityName() + ".")
            ? jpaEntityName(owner.getEntityName()) + role.substring(owner.getEntityName().length())
            : role;
    }

    private static int size(PersistentCollection collection) {
        if (collection instanceof Collection<?>) {
            return ((Collection<?>) collection).size();
        }
        if (collection instanceof Map<?, ?>) {
            return ((Map<?, ?>) collection).size();
        }
        return -1;
    }
}
