package com.blockpivot.platform.persistence;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Minimal {@link DataSource} over {@link DriverManager}, so the platform can boot without pulling in a
 * connection-pool dependency.
 *
 * <p><b>Credential handling limitation, stated plainly:</b> {@code DriverManager} exposes only
 * {@code getConnection(String, String, String)} - there is no {@code char[]} overload - so the password
 * necessarily exists as an immutable {@link String} that cannot be zeroed and may be interned by the
 * driver. This seam is therefore acceptable for bring-up and tests, and a production deployment should
 * substitute a pooled, KMS-backed {@link DataSource}. {@link #close()} drops the reference so the
 * password stops being reachable from this object, which is the only mitigation available here.
 */
public final class DriverManagerDataSource implements DataSource, AutoCloseable {
    private final String url;
    private final String user;
    private volatile String password;
    private volatile boolean closed;

    public DriverManagerDataSource(String url, String user, String password) {
        this.url = Objects.requireNonNull(url, "url");
        this.user = Objects.requireNonNull(user, "user");
        this.password = Objects.requireNonNull(password, "password");
    }

    @Override
    public Connection getConnection() throws SQLException {
        String secret = password;
        if (closed || secret == null) throw new SQLException("data source is closed");
        return DriverManager.getConnection(url, user, secret);
    }

    @Override
    public Connection getConnection(String username, String secret) throws SQLException {
        if (closed) throw new SQLException("data source is closed");
        return DriverManager.getConnection(url, username, secret);
    }

    /** Drops the cached credential. Idempotent; the data source refuses connections afterwards. */
    @Override
    public void close() {
        closed = true;
        password = null;
    }

    public boolean isClosed() { return closed; }

    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) return iface.cast(this);
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override public boolean isWrapperFor(Class<?> iface) { return iface.isInstance(this); }
    @Override public PrintWriter getLogWriter() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setLogWriter(PrintWriter out) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setLoginTimeout(int seconds) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public int getLoginTimeout() { return 0; }
    @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
}
