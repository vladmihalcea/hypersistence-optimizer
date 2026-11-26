package com.vladmihalcea.jboss.hibernate.forum.domain;

/**
 * The workflow states of a {@link Post}.
 *
 * @author Vlad Mihalcea
 */
public enum PostStatus {
    DRAFT,
    MODERATED,
    REVIEW_REQUESTED,
    REVIEWED,
    PUBLISHED
}
