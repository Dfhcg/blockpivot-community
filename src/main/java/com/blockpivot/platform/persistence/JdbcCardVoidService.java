package com.blockpivot.platform.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Card void transaction prototype: only issued, non-expired cards can be voided; the card row is
 * locked FOR UPDATE, conditionally updated, and a card.void audit event is inserted in the same
 * transaction. Voiding never deletes card or redemption rows.
 */
public final class JdbcCardVoidService {
    private static final String LOCK_SQL="SELECT id, status, expires_at FROM cards WHERE id = ? AND site_id = ? FOR UPDATE";
    private static final String VOID_SQL="UPDATE cards SET status = 'void', updated_at = now() WHERE id = ? AND status = 'issued'";
    private static final String AUDIT_SQL="INSERT INTO audit_events (id, actor_id, site_id, action, subject_type, subject_id, outcome, trace_id, safe_metadata) VALUES (?, ?, ?, 'card.void', 'card', ?, 'ok', ?, '{}'::jsonb)";
    private final javax.sql.DataSource dataSource;
    public JdbcCardVoidService(javax.sql.DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    /** Returns true only when the card was issued (and not expired) and transitioned to void. */
    public boolean voidCard(UUID cardId,UUID siteId,UUID actorId,UUID traceId) throws SQLException {
        Objects.requireNonNull(cardId);Objects.requireNonNull(siteId);
        try(Connection connection=dataSource.getConnection()){
            boolean oldAutoCommit=connection.getAutoCommit();
            connection.setAutoCommit(false);
            try{
                try(PreparedStatement lock=connection.prepareStatement(LOCK_SQL)){
                    lock.setObject(1,cardId);lock.setObject(2,siteId);
                    try(ResultSet rows=lock.executeQuery()){
                        if(!rows.next()||!"issued".equals(rows.getString("status"))){connection.rollback();return false;}
                        Timestamp expiry=rows.getTimestamp("expires_at");
                        if(expiry!=null&&expiry.toInstant().isBefore(Instant.now())){connection.rollback();return false;}
                    }
                }
                try(PreparedStatement update=connection.prepareStatement(VOID_SQL)){
                    update.setObject(1,cardId);
                    if(update.executeUpdate()!=1){connection.rollback();return false;}
                }
                try(PreparedStatement audit=connection.prepareStatement(AUDIT_SQL)){
                    audit.setObject(1,UUID.randomUUID());audit.setObject(2,actorId);audit.setObject(3,siteId);audit.setString(4,cardId.toString());audit.setString(5,(traceId==null?UUID.randomUUID():traceId).toString());
                    if(audit.executeUpdate()!=1)throw new SQLException("Card void audit insert failed");
                }
                connection.commit();return true;
            }catch(SQLException failure){
                try{connection.rollback();}catch(SQLException rollback){failure.addSuppressed(rollback);}
                throw failure;
            }finally{
                try{connection.setAutoCommit(oldAutoCommit);}catch(SQLException ignored){/* connection is closed below */}
            }
        }
    }
}
