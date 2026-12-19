package com.blockpivot.platform.persistence;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;

/** PostgreSQL-backed cross-node nonce reservation using the api_nonces primary key. */
public final class JdbcNonceRepository {
    private final DataSource dataSource;
    public JdbcNonceRepository(DataSource dataSource) { this.dataSource = Objects.requireNonNull(dataSource); }

    /**
     * Reserves a SHA-256 nonce digest atomically. Must be called only after signature verification.
     * A uniqueness conflict is a replay; DB failures propagate so callers can fail closed.
     */
    public boolean consume(String keyId, byte[] nonceDigest, Instant expiresAt, Instant now) throws SQLException {
        if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}") || nonceDigest == null || nonceDigest.length != 32 || expiresAt == null || now == null || !expiresAt.isAfter(now)) throw new IllegalArgumentException("Invalid nonce reservation");
        String insert = "INSERT INTO api_nonces (key_id, nonce_digest, expires_at) VALUES (?, ?, ?) ON CONFLICT (key_id, nonce_digest) DO NOTHING";
        try (Connection connection = dataSource.getConnection()) {
            boolean oldAutoCommit = connection.getAutoCommit();
            try {
                connection.setAutoCommit(false);
                boolean inserted;
                try (PreparedStatement statement = connection.prepareStatement(insert)) {
                    byte[] digestCopy = nonceDigest.clone();
                    try { statement.setString(1, keyId); statement.setBytes(2, digestCopy); statement.setTimestamp(3, Timestamp.from(expiresAt)); inserted = statement.executeUpdate() == 1; }
                    finally { java.util.Arrays.fill(digestCopy, (byte) 0); }
                }
                connection.commit();
                return inserted;
            } catch (SQLException e) {
                try { connection.rollback(); } catch (SQLException rollbackFailure) { e.addSuppressed(rollbackFailure); }
                throw e;
            } finally { connection.setAutoCommit(oldAutoCommit); }
        }
    }
}
