package com.blockpivot.platform.persistence;

import com.blockpivot.platform.orders.OrderService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** JDBC persistence adapter for manual_placeholder orders; no external payment integration. */
public final class JdbcOrderStore {
    private static final String INSERT_SQL="INSERT INTO orders (id, site_id, account_id, tier_id, amount_minor, currency, status, provider_code, provider_ref, idempotency_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now()) ON CONFLICT (site_id, account_id, idempotency_key) DO NOTHING";
    private static final String FIND_IDEMPOTENT_SQL="SELECT id, site_id, account_id, tier_id, amount_minor, currency, status, provider_code, provider_ref, idempotency_key FROM orders WHERE site_id = ? AND account_id = ? AND idempotency_key = ?";
    private static final String UPDATE_STATUS_SQL="UPDATE orders SET status = ?, provider_ref = ?, updated_at = now() WHERE id = ? AND status = ?";
    private static final String FIND_ID_SQL="SELECT id, site_id, account_id, tier_id, amount_minor, currency, status, provider_code, provider_ref, idempotency_key FROM orders WHERE id = ?";
    private static final String LIST_BY_SITE_SQL="SELECT id, site_id, account_id, tier_id, amount_minor, currency, status, provider_code, provider_ref, idempotency_key FROM orders WHERE site_id = ? ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";
    /** Upper bound on a single listing so a caller cannot request an unbounded result set. */
    public static final int MAX_LIST_LIMIT=200;
    private final javax.sql.DataSource dataSource;
    public JdbcOrderStore(javax.sql.DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    /** Creates a new order or returns the existing order for the same account/site idempotency key. */
    public OrderService.Order create(UUID siteId,UUID accountId,UUID tierId,long amountMinor,String currency,String idempotencyKey) throws SQLException {
        OrderService.Order candidate=OrderService.create(UUID.randomUUID(),siteId,accountId,tierId,amountMinor,currency,idempotencyKey,Instant.now());
        try(Connection connection=dataSource.getConnection()){
            try(PreparedStatement insert=connection.prepareStatement(INSERT_SQL)){
                insert.setObject(1,candidate.id());insert.setObject(2,siteId);insert.setObject(3,accountId);insert.setObject(4,tierId);insert.setLong(5,amountMinor);insert.setString(6,currency);
                insert.setString(7,candidate.state().name().toLowerCase(java.util.Locale.ROOT));insert.setString(8,candidate.providerCode());insert.setString(9,null);insert.setString(10,idempotencyKey);
                if(insert.executeUpdate()==1)return candidate;
            }
            try(PreparedStatement select=connection.prepareStatement(FIND_IDEMPOTENT_SQL)){
                select.setObject(1,siteId);select.setObject(2,accountId);select.setString(3,idempotencyKey);
                try(ResultSet rows=select.executeQuery()){
                    if(!rows.next())throw new SQLException("Idempotent order conflict without existing row");
                    OrderService.Order existing=readOrder(rows);
                    if(!existing.tierId().equals(tierId)||existing.amountMinor()!=amountMinor||!existing.currency().equals(currency))throw new IdempotencyConflictException();
                    return existing;
                }
            }
        }
    }
    /** Transition using compare-and-set status to prevent stale writers; returns false on conflict/not-found. */
    public boolean transition(UUID orderId,OrderService.State target,String providerRef) throws SQLException {
        Objects.requireNonNull(orderId);Objects.requireNonNull(target);
        try(Connection connection=dataSource.getConnection()){
            boolean oldAutoCommit=connection.getAutoCommit();
            connection.setAutoCommit(false);
            try{
                OrderService.Order current;
                try(PreparedStatement select=connection.prepareStatement(FIND_ID_SQL)){
                    select.setObject(1,orderId);
                    try(ResultSet rows=select.executeQuery()){if(!rows.next()){connection.rollback();return false;}current=readOrder(rows);}
                }
                OrderService.Order next=OrderService.apply(current,target,providerRef,Instant.now());
                if(next==null){connection.rollback();return false;}
                // A null provider ref on later transitions (e.g. refund) must not erase the original
                // payment reference; keep the stored value unless the caller supplies a new one.
                String storedRef=next.providerRef()==null?current.providerRef():next.providerRef();
                try(PreparedStatement update=connection.prepareStatement(UPDATE_STATUS_SQL)){
                    update.setString(1,target.name().toLowerCase(java.util.Locale.ROOT));update.setString(2,storedRef);update.setObject(3,orderId);update.setString(4,current.state().name().toLowerCase(java.util.Locale.ROOT));
                    boolean changed=update.executeUpdate()==1;
                    if(changed)connection.commit();else connection.rollback();
                    return changed;
                }
            }catch(SQLException|RuntimeException failure){try{connection.rollback();}catch(SQLException rollback){failure.addSuppressed(rollback);}throw failure;}
            finally{try{connection.setAutoCommit(oldAutoCommit);}catch(SQLException ignored){/* closing the connection discards it either way */}}
        }
    }
    private static OrderService.Order readOrder(ResultSet rows)throws SQLException{
        return new OrderService.Order(rows.getObject("id",UUID.class),rows.getObject("site_id",UUID.class),rows.getObject("account_id",UUID.class),rows.getObject("tier_id",UUID.class),rows.getLong("amount_minor"),rows.getString("currency").trim(),OrderService.State.valueOf(rows.getString("status").toUpperCase(java.util.Locale.ROOT)),rows.getString("provider_code"),rows.getString("provider_ref"),rows.getString("idempotency_key"),1);
    }

    /**
     * Lists orders for one site, newest first, bounded by {@code limit}.
     *
     * <p>The site id is part of the WHERE clause rather than a post-filter: filtering in Java after
     * the query would let a caller receive rows for another site and rely on the caller to drop them,
     * and would make LIMIT count foreign rows.
     *
     * @param siteId required; a null site must never widen the query to all sites
     * @param limit  clamped to 1..{@value #MAX_LIST_LIMIT}
     * @param offset non-negative row offset for paging
     */
    public java.util.List<OrderService.Order> listBySite(UUID siteId,int limit,int offset) throws SQLException {
        Objects.requireNonNull(siteId,"siteId is required to scope an order query");
        int effectiveLimit=limit<1?1:Math.min(limit,MAX_LIST_LIMIT);
        int effectiveOffset=Math.max(0,offset);
        try(Connection connection=dataSource.getConnection();
            PreparedStatement select=connection.prepareStatement(LIST_BY_SITE_SQL)){
            select.setObject(1,siteId);
            select.setInt(2,effectiveLimit);
            select.setInt(3,effectiveOffset);
            try(ResultSet rows=select.executeQuery()){
                java.util.List<OrderService.Order> orders=new java.util.ArrayList<>();
                while(rows.next()){
                    OrderService.Order order=readOrder(rows);
                    // Defence in depth: the WHERE clause already scoped this, but a driver or a
                    // view that ignores the predicate must not leak another site's orders.
                    if(!siteId.equals(order.siteId()))continue;
                    orders.add(order);
                }
                return orders;
            }
        }
    }
    public static final class IdempotencyConflictException extends SQLException {private static final long serialVersionUID=1L;public IdempotencyConflictException(){super("Idempotency key reused with different order parameters");}}
}
