package com.vladmihalcea.jboss.hibernate.forum.service;

import com.vladmihalcea.jboss.hibernate.forum.domain.AuditLog;
import com.vladmihalcea.jboss.hibernate.forum.domain.Post;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostComment;
import com.vladmihalcea.jboss.hibernate.forum.domain.PostStatus;
import com.vladmihalcea.jboss.hibernate.forum.domain.Tag;
import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;
import com.vladmihalcea.jboss.hibernate.forum.persistence.ResourceLocalTransactions;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.ejb.EJB;
import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * <code>ForumService</code> runs the transaction scenarios that the Hibernate monitor is meant to reveal, using the
 * local transaction SessionFactory.
 * <p>
 * It's an EJB that doesn't support JTA transactions ({@code NOT_SUPPORTED}), so its methods run without a container
 * transaction, and they demarcate the Hibernate resource-local (JDBC) transactions of the ForumDS local-tx DataSource
 * themselves, through the {@code forum-local} ({@code RESOURCE_LOCAL}) persistence unit.
 *
 * @author Vlad Mihalcea
 */
@Stateless
@TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
public class ForumService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ForumService.class);

    private SessionFactory sessionFactory;

    public ForumService() {
    }

    public ForumService(SessionFactory sessionFactory) {
        this.sessionFactory = sessionFactory;
    }

    @EJB
    public void setPersistenceUnits(PersistenceUnits persistenceUnits) {
        this.sessionFactory = persistenceUnits.local();
    }

    /**
     * Load the post with {@code Session.find}, which checks the second-level cache before querying the database.
     */
    public String findPostTitle(Long id) {
        return readOnlyTransaction(session -> {
            Post post = session.find(Post.class, id);
            return post != null ? post.getTitle() : null;
        });
    }

    public PostStatus findPostStatus(Long id) {
        return readOnlyTransaction(session -> {
            Post post = session.find(Post.class, id);
            return post != null ? post.getStatus() : null;
        });
    }

    public List<String> findTagNames(String prefix) {
        return readOnlyTransaction(session -> session.createQuery("select t.name "
                    + "from Tag t "
                    + "where t.name like :prefix "
                    + "order by t.name", String.class)
            .setParameter("prefix", prefix + "%")
            .getResultList()
        );
    }

    public List<String> findAuditMessages(String workflowId) {
        return readOnlyTransaction(session -> session.createQuery("select a.message "
                    + "from AuditLog a "
                    + "where a.workflowId = :workflowId "
                    + "order by a.id", String.class)
            .setParameter("workflowId", workflowId)
            .getResultList()
        );
    }

    /**
     * Evict all the entries of the second-level cache, which is shared by both SessionFactories.
     */
    public void evictSecondLevelCache() {
        sessionFactory.getCache().evictAllRegions();
        LOGGER.info("Evicted the second-level cache regions");
    }

    /**
     * Read-write transaction: the Post INSERT, the batched PostComment INSERTs, and the Tag lookup query.
     */
    public Long createPost(String title, List<String> reviews, List<String> tagNames) {
        return ResourceLocalTransactions.fromTransaction(sessionFactory, session -> {
            Post post = new Post().setTitle(title);
            reviews.forEach(review -> post.addComment(new PostComment().setReview(review)));

            List<Tag> existingTags = tagNames.isEmpty() ? Collections.<Tag>emptyList() : session.createQuery("select t "
                        + "from Tag t "
                        + "where t.name in :names", Tag.class)
                .setParameter("names", tagNames)
                .getResultList();
            for (String tagName : tagNames) {
                Tag tag = existingTags.stream()
                    .filter(existingTag -> existingTag.getName().equals(tagName))
                    .findFirst()
                    .orElseGet(() -> {
                        Tag newTag = new Tag().setName(tagName);
                        session.persist(newTag);
                        return newTag;
                    });
                post.addTag(tag);
            }
            session.persist(post);
            LOGGER.info("Creating post [{}] with {} comments and {} tags", title, reviews.size(), tagNames.size());
            return post.getId();
        });
    }

    /**
     * Read-only transaction (read-only entities, FlushMode.MANUAL) that fetches the post comments and tags
     * using two queries to avoid the Cartesian product of joining two collections.
     */
    public String findPost(Long id) {
        return readOnlyTransaction(session -> {
            Post post = session.createQuery("select p "
                        + "from Post p "
                        + "left join fetch p.comments "
                        + "where p.id = :id", Post.class)
                .setParameter("id", id)
                .uniqueResult();
            if (post == null) {
                return null;
            }
            session.createQuery("select p "
                        + "from Post p "
                        + "left join fetch p.tags "
                        + "where p = :post", Post.class)
                .setParameter("post", post)
                .getSingleResult();
            return describe(post);
        });
    }

    /**
     * Read-write transaction: the dirty checking mechanism issues the UPDATE at flush time.
     */
    public void updatePostTitle(Long id, String title) {
        ResourceLocalTransactions.inTransaction(sessionFactory, session -> {
            Post post = session.find(Post.class, id);
            if (post == null) {
                throw new IllegalArgumentException("Post [" + id + "] not found");
            }
            post.setTitle(title);
        });
    }

    /**
     * N+1 query issue: the PostComment query doesn't fetch the LAZY post association, so every
     * {@code comment.getPost().getTitle()} call triggers a secondary query.
     */
    public List<String> findAllCommentsWithPostTitle() {
        return readOnlyTransaction(session -> session.createQuery("select pc "
                        + "from PostComment pc "
                        + "order by pc.id", PostComment.class)
            .getResultList()
            .stream()
            .map(comment -> comment.getPost().getTitle() + ": " + comment.getReview())
            .collect(Collectors.toList())
        );
    }

    /**
     * Pagination without ORDER BY, on purpose: the database may return any rows, which Hypersistence Optimizer
     * reports with the PaginationWithoutOrderByEvent while the transaction is running.
     */
    public List<String> findPostTitles(int maxResults) {
        return readOnlyTransaction(session -> session.createQuery("select p "
                        + "from Post p", Post.class)
            .setMaxResults(maxResults)
            .getResultList()
            .stream()
            .map(Post::getTitle)
            .collect(Collectors.toList())
        );
    }

    /**
     * Fails at flush time if a Tag with the same name exists already, so the transaction is rolled back.
     */
    public Long createTag(String name) {
        return ResourceLocalTransactions.fromTransaction(sessionFactory, session -> {
            Tag tag = new Tag().setName(name);
            session.persist(tag);
            return tag.getId();
        });
    }

    /**
     * A transaction that runs longer than the {@code hibernate.monitor.transaction.time_threshold_millis}.
     */
    public long slowTransaction(long sleepMillis) {
        return ResourceLocalTransactions.fromTransaction(sessionFactory, session -> {
            long postCount = session.createQuery("select count(p) "
                        + "from Post p", Long.class)
                .getSingleResult();
            try {
                Thread.sleep(sleepMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return postCount;
        });
    }

    /**
     * Read-only transaction: read-only entities and FlushMode.MANUAL, and a read-only JDBC Connection.
     */
    private <T> T readOnlyTransaction(Function<Session, T> function) {
        return ResourceLocalTransactions.fromReadOnlyTransaction(sessionFactory, function);
    }

    private static String describe(Post post) {
        StringBuilder description = new StringBuilder()
            .append("Post [id=").append(post.getId())
            .append(", title=").append(post.getTitle())
            .append(", version=").append(post.getVersion())
            .append("]");
        for (PostComment comment : post.getComments()) {
            description.append("\n  comment [id=").append(comment.getId()).append("] ").append(comment.getReview());
        }
        for (Tag tag : post.getTags()) {
            description.append("\n  tag [id=").append(tag.getId()).append("] ").append(tag.getName());
        }
        return description.toString();
    }
}
