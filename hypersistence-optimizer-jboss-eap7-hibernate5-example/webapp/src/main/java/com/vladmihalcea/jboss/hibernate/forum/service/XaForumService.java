package com.vladmihalcea.jboss.hibernate.forum.service;

import com.vladmihalcea.jboss.hibernate.forum.domain.Post;
import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;

import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;

/**
 * <code>XaForumService</code> reads the posts through the {@code forum-xa} persistence unit, in the
 * container-managed JTA transaction ({@code REQUIRED}), which the transaction-scoped EntityManager joins.
 * <p>
 * The second-level cache is shared with the {@code forum-local} persistence unit through the Infinispan cluster, so
 * a post cached by one persistence unit is a cache hit for the other.
 *
 * @author Vlad Mihalcea
 */
@Stateless
@TransactionAttribute(TransactionAttributeType.REQUIRED)
public class XaForumService {

    @PersistenceContext(unitName = PersistenceUnits.XA)
    private EntityManager entityManager;

    public String findPostTitle(Long id) {
        Post post = entityManager.find(Post.class, id);
        return post != null ? post.getTitle() : null;
    }

    public void updatePostTitle(Long id, String title) {
        Post post = entityManager.find(Post.class, id);
        if (post == null) {
            throw new IllegalArgumentException("Post [" + id + "] not found");
        }
        post.setTitle(title);
    }
}
