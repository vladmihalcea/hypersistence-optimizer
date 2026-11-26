package com.vladmihalcea.jboss.hibernate.forum.external;

/**
 * @param original  the text sent to the moderation service
 * @param moderated the moderated text
 * @author Vlad Mihalcea
 */
public final class ModerationResult {

    private final String original;

    private final String moderated;

    public ModerationResult(String original, String moderated) {
        this.original = original;
        this.moderated = moderated;
    }

    public String original() {
        return original;
    }

    public String moderated() {
        return moderated;
    }

    public boolean changed() {
        return !original.equals(moderated);
    }
}
