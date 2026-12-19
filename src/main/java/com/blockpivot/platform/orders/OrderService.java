package com.blockpivot.platform.orders;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Order placeholder state service per phase 1 contract: manual/manual_placeholder provider only,
 * no real payment integration. Transitions are server-side and single-direction except refund from paid.
 */
public final class OrderService {
    public enum State { CREATED, PENDING, PAID, CANCELLED, REFUNDED, FAILED }
    public record Order(UUID id,UUID siteId,UUID accountId,UUID tierId,long amountMinor,String currency,State state,String providerCode,String providerRef,String idempotencyKey,long version) {
        public Order { Objects.requireNonNull(id);Objects.requireNonNull(siteId);Objects.requireNonNull(accountId);Objects.requireNonNull(tierId);
            if(amountMinor<0)throw new IllegalArgumentException("Invalid order amount");
            if(currency==null||!currency.matches("[A-Z]{3}"))throw new IllegalArgumentException("Invalid order currency");
            if(state==null)throw new IllegalArgumentException("Invalid order state");
            if(providerCode==null||providerCode.isBlank()||providerCode.length()>64)throw new IllegalArgumentException("Invalid provider code");
            if(providerRef!=null&&providerRef.length()>128)throw new IllegalArgumentException("Invalid provider ref");
            if(idempotencyKey==null||idempotencyKey.isBlank()||idempotencyKey.length()>128)throw new IllegalArgumentException("Invalid order idempotency key");
            if(version<1)throw new IllegalArgumentException("Invalid order version"); }
    }
    private static final Set<State> PAID_STATES=Set.of(State.PAID);
    private OrderService() { }
    /** Creates a placeholder order with the manual provider; caller persists atomically. */
    public static Order create(UUID orderId,UUID siteId,UUID accountId,UUID tierId,long amountMinor,String currency,String idempotencyKey,Instant now){
        Objects.requireNonNull(orderId);Objects.requireNonNull(siteId);Objects.requireNonNull(accountId);Objects.requireNonNull(tierId);
        Objects.requireNonNull(idempotencyKey);Objects.requireNonNull(now);
        if(amountMinor<0||currency==null||!currency.matches("[A-Z]{3}")||idempotencyKey.isBlank()||idempotencyKey.length()>128)throw new IllegalArgumentException("Invalid order input");
        return new Order(orderId,siteId,accountId,tierId,amountMinor,currency,State.CREATED,"manual_placeholder",null,idempotencyKey,1);
    }
    /** Applies a state transition; returns null for illegal moves (fail-closed). Version increments monotonically. */
    public static Order apply(Order current,State target,String providerRef,Instant now){
        Objects.requireNonNull(current);Objects.requireNonNull(target);Objects.requireNonNull(now);
        if(providerRef!=null&&providerRef.length()>128)return null;
        if(target==current.state())return null;
        switch(target){
            case PENDING:if(current.state()!=State.CREATED)return null;break;
            case PAID:
                if(current.state()!=State.CREATED&&current.state()!=State.PENDING)return null;
                if(providerRef==null||providerRef.isBlank())return null;
                break;
            case CANCELLED:if(current.state()==State.PAID||current.state()==State.CANCELLED||current.state()==State.REFUNDED)return null;break;
            case FAILED:if(current.state()==State.PAID||current.state()==State.CANCELLED||current.state()==State.REFUNDED||current.state()==State.FAILED)return null;break;
            case REFUNDED:if(current.state()!=State.PAID)return null;break;
            default:return null;
        }
        // A transition that carries no new provider reference (cancel, fail, refund) must keep the
        // original payment reference; dropping it would sever the link to the settled transaction
        // and make reconciliation impossible. This mirrors JdbcOrderStore.transition.
        String effectiveRef=providerRef==null?current.providerRef():providerRef;
        return new Order(current.id(),current.siteId(),current.accountId(),current.tierId(),current.amountMinor(),current.currency(),target,current.providerCode(),effectiveRef,current.idempotencyKey(),current.version()+1);
    }
    /** Only PAID orders may extend subscriptions; phase 1 contract forbids crediting unpaid/refunded orders. */
    public static boolean mayCredit(Order order){return order!=null&&PAID_STATES.contains(order.state());}
}
