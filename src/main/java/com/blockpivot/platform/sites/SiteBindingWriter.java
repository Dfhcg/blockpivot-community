package com.blockpivot.platform.sites;

import java.time.Instant;
import java.util.UUID;

/**
 * The write side of {@code site_bindings}, kept separate from {@link JdbcSiteBindingStore} so the
 * lifecycle service can be driven by a deterministic in-memory double while production uses JDBC.
 *
 * <p>Two rules hold for every implementation and are the reason this is an interface rather than a
 * collection of public methods on the store:
 * <ul>
 *   <li><b>Creation is not an update.</b> {@link #insert} must never overwrite an existing row; the
 *       table has unique constraints on both {@code site_id} and {@code key_id}, and silently replacing
 *       a binding would move a live site's authority to a different account.</li>
 *   <li><b>Status changes are compare-and-switch.</b> {@link #switchStatus} carries the status and
 *       version the caller read, and reports how many rows moved. An unconditional {@code UPDATE ... SET
 *       status = ?} would let two operators both "succeed", with the later write deciding - and a
 *       revoked binding could be resurrected by a stale request that arrived after the revocation.</li>
 * </ul>
 *
 * <p>No method here accepts key material: the HMAC secret lives outside the database, so this interface
 * cannot store it even if a caller wanted to.
 */
public interface SiteBindingWriter {

    /** Inserts a new binding row; {@code false} when the site id or key id is already taken. */
    boolean insert(SiteBinding binding);

    /**
     * Moves one binding to {@code newStatus} only if it is still in {@code expectedStatus} at
     * {@code expectedVersion}, bumping {@code version} by one.
     *
     * <p>There is no {@code now} parameter on purpose: {@code updated_at} is stamped by the database, and
     * accepting an application timestamp that never reaches the row would suggest the caller controls it.
     *
     * @param fingerprintDigest raw 32-byte digest, or null to leave the stored value untouched
     * @param boundAt           timestamp to record as the binding moment, or null to leave it untouched
     * @return the number of rows updated: 1 means the switch happened, 0 means someone else moved first
     */
    int switchStatus(UUID siteId, String keyId, String expectedStatus, long expectedVersion,
                     String newStatus, byte[] fingerprintDigest, Instant boundAt);

    /** Reads one binding, or null when absent. */
    SiteBinding find(UUID siteId, String keyId);
}
