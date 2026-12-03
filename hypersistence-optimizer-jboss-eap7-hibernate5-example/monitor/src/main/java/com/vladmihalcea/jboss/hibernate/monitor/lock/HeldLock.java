package com.vladmihalcea.jboss.hibernate.monitor.lock;

/**
 * <code>HeldLock</code> describes the locks of the same type and mode that a transaction holds on a database object,
 * e.g., the {@code RowExclusiveLock} on the {@code post} table (PostgreSQL), or the {@code X} locks on 3 rows of the
 * {@code APP.POST} table (Db2).
 *
 * @author Vlad Mihalcea
 */
public final class HeldLock {

    /**
     * The type of the row locks, which are counted per table and mode, since a statement can lock many rows.
     */
    public static final String ROW = "row";

    /**
     * The type of the page locks, which are counted per table space and mode, like the row locks.
     */
    public static final String PAGE = "page";

    private final String type;
    private final String object;
    private final String mode;
    private final int count;

    /**
     * @param type   lock type (e.g., {@code table}, {@code row}, {@code transaction})
     * @param object locked object (e.g., the table name or the transaction id)
     * @param mode   lock mode (e.g., {@code RowExclusiveLock} on PostgreSQL, {@code IX} on Db2)
     * @param count  number of locks of this type and mode on the object
     */
    public HeldLock(String type, String object, String mode, int count) {
        this.type = type;
        this.object = object;
        this.mode = mode;
        this.count = count;
    }

    public String getType() {
        return type;
    }

    public String getObject() {
        return object;
    }

    public String getMode() {
        return mode;
    }

    public int getCount() {
        return count;
    }

    /**
     * The lock identity, without the count.
     */
    String key() {
        return type + '\u0000' + object + '\u0000' + mode;
    }

    HeldLock withCount(int count) {
        return new HeldLock(type, object, mode, count);
    }

    /**
     * Describe the lock, e.g., {@code RowExclusiveLock on table post} or {@code X on 3 rows of APP.POST}.
     */
    @Override
    public String toString() {
        StringBuilder description = new StringBuilder(mode).append(" on ");
        if (ROW.equals(type) || PAGE.equals(type)) {
            description.append(count).append(' ').append(type).append(count == 1 ? " of " : "s of ").append(object);
        } else {
            description.append(type).append(' ').append(object);
            if (count > 1) {
                description.append(" (").append(count).append(" locks)");
            }
        }
        return description.toString();
    }
}
