package com.vladmihalcea.jboss.hibernate.monitor.util;

import com.arjuna.ats.jdbc.TransactionalDriver;

import javax.sql.DataSource;
import javax.sql.XADataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * <code>NarayanaTransactionalDataSource</code> plays the role of a JBoss XA DataSource outside the container: the
 * Narayana {@link TransactionalDriver} enlists the {@link XADataSource} connections in the current JTA transaction,
 * so the commit and the rollback really happen through the JTA transaction manager.
 *
 * @author Vlad Mihalcea
 */
public class NarayanaTransactionalDataSource implements DataSource {

    private final XADataSource xaDataSource;

    private final TransactionalDriver transactionalDriver = new TransactionalDriver();

    public NarayanaTransactionalDataSource(XADataSource xaDataSource) {
        this.xaDataSource = xaDataSource;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Properties properties = new Properties();
        properties.put(TransactionalDriver.XADataSource, xaDataSource);
        return transactionalDriver.connect(TransactionalDriver.arjunaDriver, properties);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return getConnection();
    }

    @Override
    public PrintWriter getLogWriter() {
        return null;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
    }

    @Override
    public void setLoginTimeout(int seconds) {
    }

    @Override
    public int getLoginTimeout() {
        return 0;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("Cannot unwrap to " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
