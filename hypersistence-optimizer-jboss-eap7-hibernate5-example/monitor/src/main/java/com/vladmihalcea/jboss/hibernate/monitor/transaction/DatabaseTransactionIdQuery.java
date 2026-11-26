package com.vladmihalcea.jboss.hibernate.monitor.transaction;

import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.HSQLDialect;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.dialect.Oracle8iDialect;
import org.hibernate.dialect.PostgreSQL81Dialect;
import org.hibernate.dialect.SQLServerDialect;

/**
 * <code>DatabaseTransactionIdQuery</code> resolves the SQL query that returns the identifier the database
 * assigned to the current transaction, so the Hibernate transaction can be linked with the database logs,
 * lock-wait reports, or {@code pg_stat_activity}.
 *
 * @author Vlad Mihalcea
 */
public final class DatabaseTransactionIdQuery {

    private DatabaseTransactionIdQuery() {
    }

    /**
     * Get the transaction id query for the given Dialect.
     *
     * @param dialect Hibernate Dialect
     * @return the transaction id query, or {@code null} if the database is not supported
     */
    public static String of(Dialect dialect) {
        if (dialect instanceof PostgreSQL81Dialect) {
            /*
             * The id is assigned by the first write, so it's null for read-only transactions.
             * txid_current_if_assigned requires PostgreSQL 10, and it's still available in PostgreSQL 17.
             */
            return "SELECT CAST(txid_current_if_assigned() AS text)";
        }
        if (dialect instanceof Oracle8iDialect) {
            return "SELECT RAWTOHEX(tx.xid) " +
                   "FROM v$transaction tx " +
                   "JOIN v$session s ON tx.addr=s.taddr " +
                   "WHERE s.sid = sys_context('userenv','sid')";
        }
        if (dialect instanceof SQLServerDialect) {
            return "SELECT CONVERT(VARCHAR, CURRENT_TRANSACTION_ID())";
        }
        // The MariaDB dialects extend the MySQL ones in Hibernate 5.3
        if (dialect instanceof MySQLDialect) {
            return "SELECT tx.trx_id " +
                   "FROM information_schema.innodb_trx tx " +
                   "WHERE tx.trx_mysql_thread_id = connection_id()";
        }
        if (dialect instanceof HSQLDialect) {
            return "VALUES (TRANSACTION_ID())";
        }
        return null;
    }
}
