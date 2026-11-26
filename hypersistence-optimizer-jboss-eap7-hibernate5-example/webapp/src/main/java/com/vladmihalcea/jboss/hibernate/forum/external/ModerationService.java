package com.vladmihalcea.jboss.hibernate.forum.external;

/**
 * <code>ModerationService</code> is the external service that moderates the post titles. It's a remote call, so
 * the workflows call it without holding a transaction or a database connection.
 *
 * @author Vlad Mihalcea
 */
public interface ModerationService {

    /**
     * @param text the text to moderate
     * @return the moderated text
     */
    ModerationResult moderate(String text);
}
