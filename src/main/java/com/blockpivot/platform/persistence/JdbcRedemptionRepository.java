package com.blockpivot.platform.persistence;

import com.blockpivot.platform.cards.CardRedemptionService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** PostgreSQL redemption transaction adapter. Requires an already-deployed schema and a real JDBC DataSource. */
public final class JdbcRedemptionRepository implements CardRedemptionService.Repository {
    private static final String IDEM_SQL = "SELECT request_hash, card_lookup_digest, outcome FROM redemptions WHERE site_id = ? AND account_id = ? AND http_idempotency_key = ?";
    private static final String CARD_SQL = "SELECT id, status, expires_at, tier_id, duration_seconds FROM cards WHERE site_id = ? AND lookup_digest = ? FOR UPDATE";
    private static final String SUBSCRIPTION_SQL = "SELECT id, status FROM subscriptions WHERE site_id = ? AND account_id = ? FOR UPDATE";
    private static final String CREATE_SUBSCRIPTION_SQL = "INSERT INTO subscriptions (id, site_id, account_id, tier_id, status, starts_at, expires_at, grace_until, version, source_order_id) VALUES (?, ?, ?, ?, 'active', now(), now() + make_interval(secs => ?), now() + make_interval(secs => ? + ?), 1, NULL) ON CONFLICT (site_id, account_id) DO NOTHING";
    private static final String EXTEND_SQL = "UPDATE subscriptions SET expires_at = GREATEST(now(), expires_at) + make_interval(secs => ?), grace_until = GREATEST(now(), expires_at) + make_interval(secs => ?), version = version + 1, status = 'active', updated_at = now() WHERE id = ? AND status IN ('active','grace','read_only','cancelled')";
    private static final String AUDIT_SQL = "INSERT INTO audit_events (id, actor_id, site_id, action, subject_type, subject_id, outcome, trace_id, safe_metadata) VALUES (?, ?, ?, 'card.redeem', 'card', ?, 'ok', ?, '{}'::jsonb)";
    private static final String REDEEM_CARD_SQL = "UPDATE cards SET status = 'redeemed', redeemed_at = now(), updated_at = now() WHERE id = ? AND status = 'issued'";
    private static final String INSERT_REDEMPTION_SQL = "INSERT INTO redemptions (id, site_id, account_id, card_id, card_lookup_digest, http_idempotency_key, request_hash, outcome) VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb) ON CONFLICT DO NOTHING";
    private static final int MAX_DURATION_SECONDS=31536000;
    private final javax.sql.DataSource dataSource;
    private final int defaultDurationSeconds;
    private final int graceSeconds;

    public JdbcRedemptionRepository(javax.sql.DataSource dataSource,int defaultDurationSeconds){
        this(dataSource,defaultDurationSeconds,0);
    }
    public JdbcRedemptionRepository(javax.sql.DataSource dataSource,int defaultDurationSeconds,int graceSeconds){
        this.dataSource=Objects.requireNonNull(dataSource);
        if(defaultDurationSeconds<1||defaultDurationSeconds>31536000||graceSeconds<0||graceSeconds>31536000)throw new IllegalArgumentException("Invalid subscription duration policy");
        this.defaultDurationSeconds=defaultDurationSeconds;this.graceSeconds=graceSeconds;
    }

    @Override public CardRedemptionService.Transaction begin() throws SQLException {
        Connection connection=dataSource.getConnection();
        boolean oldAutoCommit=connection.getAutoCommit();
        try{connection.setAutoCommit(false);}catch(SQLException failure){try{connection.close();}catch(SQLException close){failure.addSuppressed(close);}throw failure;}
        return new PgTransaction(connection,oldAutoCommit);
    }

    @Override public CardRedemptionService.Result redeem(CardRedemptionService.Transaction tx,UUID siteId,UUID accountId,byte[] lookupDigest,String idempotencyKey,byte[] requestHash) throws SQLException {
        return redeem(tx,siteId,accountId,lookupDigest,idempotencyKey,requestHash,UUID.randomUUID());
    }
    public CardRedemptionService.Result redeem(CardRedemptionService.Transaction tx,UUID siteId,UUID accountId,byte[] lookupDigest,String idempotencyKey,byte[] requestHash,UUID traceId) throws SQLException {
        if(!(tx instanceof PgTransaction ptx))throw new IllegalArgumentException("Transaction not provided by this repository");
        if(siteId==null||accountId==null||lookupDigest==null||lookupDigest.length!=32||idempotencyKey==null||requestHash==null||requestHash.length!=32)
            return CardRedemptionService.Result.UNAVAILABLE;
        Connection connection=ptx.connection;
        // Existing idempotency key replays prior outcome only for byte-identical request hash; mismatch is conflict.
        try(PreparedStatement statement=connection.prepareStatement(IDEM_SQL)){
            statement.setObject(1,siteId);statement.setObject(2,accountId);statement.setString(3,idempotencyKey);
            try(ResultSet rows=statement.executeQuery()){
                if(rows.next()){
                    byte[] priorHash=rows.getBytes("request_hash");
                    try{return java.security.MessageDigest.isEqual(priorHash,requestHash)?CardRedemptionService.Result.REPLAYED:CardRedemptionService.Result.IDEMPOTENCY_CONFLICT;}
                    finally{if(priorHash!=null)java.util.Arrays.fill(priorHash,(byte)0);}
                }
            }
        }
        UUID cardId,tierId;int cardDuration;Timestamp cardExpiry;
        try(PreparedStatement statement=connection.prepareStatement(CARD_SQL)){
            statement.setObject(1,siteId);statement.setBytes(2,lookupDigest);
            try(ResultSet rows=statement.executeQuery()){
                if(!rows.next())return CardRedemptionService.Result.UNAVAILABLE;
                if(!"issued".equals(rows.getString("status")))return CardRedemptionService.Result.UNAVAILABLE;
                cardExpiry=rows.getTimestamp("expires_at");
                if(cardExpiry!=null&&cardExpiry.toInstant().isBefore(Instant.now()))return CardRedemptionService.Result.UNAVAILABLE;
                cardId=rows.getObject("id",UUID.class);tierId=rows.getObject("tier_id",UUID.class);cardDuration=rows.getInt("duration_seconds");
                // A NULL/zero duration means a corrupt or hand-edited card row; fail closed rather than
                // silently substituting the policy default (which would grant an unintended term).
                if(cardId==null||tierId==null||cardDuration<1||cardDuration>MAX_DURATION_SECONDS)return CardRedemptionService.Result.UNAVAILABLE;
            }
        }
        UUID subscriptionId=null;String subscriptionStatus=null;
        try(PreparedStatement statement=connection.prepareStatement(SUBSCRIPTION_SQL)){
            statement.setObject(1,siteId);statement.setObject(2,accountId);
            try(ResultSet rows=statement.executeQuery()){
                if(rows.next()){subscriptionId=rows.getObject("id",UUID.class);subscriptionStatus=rows.getString("status");}
            }
        }
        if("locked".equals(subscriptionStatus))return CardRedemptionService.Result.UNAVAILABLE;
        try(PreparedStatement statement=connection.prepareStatement(REDEEM_CARD_SQL)){
            statement.setObject(1,cardId);
            if(statement.executeUpdate()!=1)return CardRedemptionService.Result.UNAVAILABLE;
        }
        try(PreparedStatement statement=connection.prepareStatement(INSERT_REDEMPTION_SQL)){
            statement.setObject(1,UUID.randomUUID());statement.setObject(2,siteId);statement.setObject(3,accountId);statement.setObject(4,cardId);
            statement.setBytes(5,lookupDigest);statement.setString(6,idempotencyKey);statement.setBytes(7,requestHash);statement.setString(8,"{\"redeemed\":true}");
            if(statement.executeUpdate()!=1){
                try(PreparedStatement replay=connection.prepareStatement(IDEM_SQL)){
                    replay.setObject(1,siteId);replay.setObject(2,accountId);replay.setString(3,idempotencyKey);
                    try(ResultSet rows=replay.executeQuery()){
                        if(rows.next()){
                            byte[] priorHash=rows.getBytes("request_hash");
                            try{return java.security.MessageDigest.isEqual(priorHash,requestHash)?CardRedemptionService.Result.REPLAYED:CardRedemptionService.Result.IDEMPOTENCY_CONFLICT;}
                            finally{if(priorHash!=null)java.util.Arrays.fill(priorHash,(byte)0);}
                        }
                    }
                }
                return CardRedemptionService.Result.IDEMPOTENCY_CONFLICT;
            }
        }
        if(subscriptionId==null){
            try(PreparedStatement statement=connection.prepareStatement(CREATE_SUBSCRIPTION_SQL)){
                UUID newId=UUID.randomUUID();statement.setObject(1,newId);statement.setObject(2,siteId);statement.setObject(3,accountId);statement.setObject(4,tierId);
                // expires_at = now()+duration; grace_until = now()+(duration+grace) so the two placeholders
                // inside make_interval must receive duration and grace, not grace twice.
                statement.setInt(5,cardDuration);statement.setInt(6,cardDuration);statement.setInt(7,graceSeconds);
                if(statement.executeUpdate()==1)subscriptionId=newId;
            }
            if(subscriptionId==null){
                try(PreparedStatement statement=connection.prepareStatement(SUBSCRIPTION_SQL)){
                    statement.setObject(1,siteId);statement.setObject(2,accountId);
                    try(ResultSet rows=statement.executeQuery()){if(rows.next()){subscriptionId=rows.getObject("id",UUID.class);subscriptionStatus=rows.getString("status");}}
                }
                if(subscriptionId==null||"locked".equals(subscriptionStatus))return CardRedemptionService.Result.UNAVAILABLE;
                // A concurrent transaction created the row after our initial read; lock-and-extend it.
                try(PreparedStatement statement=connection.prepareStatement(EXTEND_SQL)){
                    statement.setInt(1,cardDuration);statement.setInt(2,cardDuration+graceSeconds);statement.setObject(3,subscriptionId);
                    if(statement.executeUpdate()!=1)return CardRedemptionService.Result.UNAVAILABLE;
                }
            }
        }else{
            try(PreparedStatement statement=connection.prepareStatement(EXTEND_SQL)){
                statement.setInt(1,cardDuration);statement.setInt(2,cardDuration+graceSeconds);statement.setObject(3,subscriptionId);
                if(statement.executeUpdate()!=1)return CardRedemptionService.Result.UNAVAILABLE;
            }
        }
        try(PreparedStatement statement=connection.prepareStatement(AUDIT_SQL)){
            statement.setObject(1,UUID.randomUUID());statement.setObject(2,accountId);statement.setObject(3,siteId);statement.setString(4,cardId.toString());statement.setString(5,traceId.toString());
            if(statement.executeUpdate()!=1)throw new SQLException("Redemption audit insert failed");
        }
        return CardRedemptionService.Result.REDEEMED;
    }

    private static final class PgTransaction implements CardRedemptionService.Transaction {
        final Connection connection;final boolean oldAutoCommit;boolean completed;
        PgTransaction(Connection connection,boolean oldAutoCommit){this.connection=connection;this.oldAutoCommit=oldAutoCommit;}
        @Override public void commit() throws SQLException {if(completed)throw new SQLException("Transaction already completed");connection.commit();completed=true;}
        @Override public void rollback() throws SQLException {if(!completed){connection.rollback();completed=true;}}
        @Override public void close() throws SQLException {try{if(!completed)connection.rollback();}finally{try{connection.setAutoCommit(oldAutoCommit);}finally{connection.close();}}}
    }
}
