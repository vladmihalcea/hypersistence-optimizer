package com.vladmihalcea.jboss.hibernate.monitor.connection;

import java.util.Arrays;

/**
 * <code>UpdateCounts</code> reads the JDBC update counts from the result of a statement execution, as datasource-proxy
 * captures it: an {@code Integer} or a {@code Long} for {@code executeUpdate} and {@code executeLargeUpdate}, and an
 * {@code int[]} or a {@code long[]} for {@code executeBatch} and {@code executeLargeBatch}. The {@code executeQuery} and
 * {@code execute} results have no update count.
 *
 * @author Vlad Mihalcea
 */
final class UpdateCounts {

    private UpdateCounts() {
    }

    /**
     * Describe the update counts of a statement execution.
     *
     * @param result the value returned by the execute method
     * @return the update count (e.g., {@code 1}), the batch update counts (e.g., {@code [1, 1, 1]}), or
     * {@code null} if the execution has no update count
     */
    static String describe(Object result) {
        if (result instanceof Integer || result instanceof Long) {
            return result.toString();
        }
        if (result instanceof int[]) {
            return Arrays.toString((int[]) result);
        }
        if (result instanceof long[]) {
            return Arrays.toString((long[]) result);
        }
        return null;
    }

    /**
     * Count the rows a statement execution changed.
     *
     * @param result the value returned by the execute method
     * @return the number of changed rows, or {@code -1} if the execution has no update count. A batch counts the
     * rows of its statements that reported a count, not the {@code SUCCESS_NO_INFO} ones.
     */
    static long total(Object result) {
        if (result instanceof Integer || result instanceof Long) {
            return Math.max(0, ((Number) result).longValue());
        }
        if (result instanceof int[]) {
            return Arrays.stream((int[]) result).filter(count -> count > 0).asLongStream().sum();
        }
        if (result instanceof long[]) {
            return Arrays.stream((long[]) result).filter(count -> count > 0).sum();
        }
        return -1;
    }
}
