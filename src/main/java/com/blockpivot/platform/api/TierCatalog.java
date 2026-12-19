package com.blockpivot.platform.api;

import com.blockpivot.platform.security.PlatformRbac;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Read-only catalog projection; never accepts client-provided price/capability fields. */
public final class TierCatalog {
    public record Tier(UUID id,String code,String name,Set<String> capabilities,Long priceMinor,String currency,long revision,boolean active) {
        public Tier { Objects.requireNonNull(id);if(code==null||!code.matches("[a-z0-9][a-z0-9._-]{0,63}")||name==null||name.isBlank()||name.length()>128||revision<1||priceMinor!=null&&priceMinor<0||priceMinor==null&&currency!=null||priceMinor!=null&&(currency==null||!currency.matches("[A-Z]{3}")))throw new IllegalArgumentException("Invalid tier");capabilities=Set.copyOf(Objects.requireNonNull(capabilities));if(capabilities.size()>64||capabilities.stream().anyMatch(c->c==null||!c.matches("[a-z][a-z0-9._-]{0,63}")))throw new IllegalArgumentException("Invalid tier capabilities"); }
    }
    public record Snapshot(List<Tier> tiers,String etag,Instant generatedAt) { public Snapshot { tiers=List.copyOf(tiers);Objects.requireNonNull(etag);Objects.requireNonNull(generatedAt); } }
    @FunctionalInterface public interface Reader { List<Tier> activeTiers() throws Exception; }
    private final Reader reader;
    public TierCatalog(Reader reader){this.reader=Objects.requireNonNull(reader);}
    public Snapshot read(PlatformRbac.Principal principal,UUID siteId,Instant now) throws Exception {
        Objects.requireNonNull(siteId);
        PlatformRbac.require(principal,siteId,PlatformRbac.Permission.TIER_READ,now);
        return snapshot(now);
    }
    /**
     * Same snapshot for a key-authenticated machine caller. There is no session principal on that path:
     * the signature verified over the request body is the authority, and the handler has already
     * matched the body's site id and fingerprint against the key's binding. Keeping this a separate
     * method rather than accepting a null principal means the RBAC step is visibly skipped for a
     * reason, not silently bypassed.
     */
    public Snapshot readForSiteMachine(Instant now) throws Exception {
        return snapshot(now);
    }
    private Snapshot snapshot(Instant now) throws Exception {
        List<Tier> all=List.copyOf(Objects.requireNonNull(reader.activeTiers()));if(all.size()>500)throw new IllegalStateException("Tier catalog limit exceeded");
        List<Tier> sorted=all.stream().filter(Tier::active).sorted(java.util.Comparator.comparing(Tier::code)).toList();
        // The ETag must describe the whole representation: a capability or price edit that forgets to
        // bump revision would otherwise leave a cached 304 pointing at stale entitlements.
        String material=sorted.stream().map(t->t.id()+":"+t.code()+":"+t.revision()+":"+t.priceMinor()+":"+t.currency()+":"+new java.util.TreeSet<>(t.capabilities())).reduce("",(a,b)->a+"\n"+b);
        String etag="\""+com.blockpivot.platform.signature.HmacSignature.sha256Hex(material.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"\"";
        return new Snapshot(sorted,etag,now);
    }
}
