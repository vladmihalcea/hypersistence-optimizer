package com.vladmihalcea.jboss.hibernate.forum.external;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * <code>TitleModeration</code> is the moderation rule of the simulated external service: it trims the text,
 * collapses the whitespace, capitalizes every word, and masks the banned words.
 *
 * @author Vlad Mihalcea
 */
public final class TitleModeration {

    private static final Set<String> BANNED_WORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("spam", "scam")));

    private TitleModeration() {
    }

    public static String moderate(String text) {
        return Arrays.stream(text.trim().split("\\s+"))
            .filter(word -> !word.isEmpty())
            .map(TitleModeration::moderateWord)
            .collect(Collectors.joining(" "));
    }

    private static String moderateWord(String word) {
        if (BANNED_WORDS.contains(word.toLowerCase(Locale.ROOT))) {
            char[] stars = new char[word.length()];
            Arrays.fill(stars, '*');
            return new String(stars);
        }
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }
}
