package com.blockpivot.platform.persistence;

import com.blockpivot.platform.api.TierCatalog;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * PostgreSQL-backed TierCatalog.Reader over the tiers table (active rows only).
 * Fail-closed: malformed rows throw SQLException upward rather than being silently skipped.
 * Capabilities are read from the jsonb string form; strict validation happens in the Tier record.
 */
public final class JdbcTierCatalogReader implements TierCatalog.Reader {
    private static final String SQL = "SELECT id, code, name, capabilities::text, price_minor, currency, revision, active FROM tiers WHERE active = TRUE ORDER BY code";
    private final DataSource dataSource;
    public JdbcTierCatalogReader(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    @Override public List<TierCatalog.Tier> activeTiers() throws SQLException {
        List<TierCatalog.Tier> tiers=new ArrayList<>();
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement(SQL);ResultSet rows=statement.executeQuery()){
            while(rows.next()){
                UUID id=rows.getObject("id",UUID.class);
                String code=rows.getString("code"),name=rows.getString("name"),currency=rows.getString("currency");
                long priceMinor=rows.getLong("price_minor");boolean priceNull=rows.wasNull();
                long revision=rows.getLong("revision");
                String capabilitiesJson=rows.getString("capabilities");
                tiers.add(new TierCatalog.Tier(id,code,name,parseCapabilities(capabilitiesJson),priceNull?null:priceMinor,currency,revision,true));
            }
        }
        return tiers;
    }
    /** Parses the jsonb text form ([\"a\",\"b\"]); rejects nested or non-array shapes so the Tier record can fail closed. */
    public static Set<String> parseCapabilities(String json){
        if(json==null)return Set.of();
        String trimmed=json.trim();
        if(trimmed.isEmpty()||"[]".equals(trimmed))return Set.of();
        if(trimmed.charAt(0)!='['||trimmed.charAt(trimmed.length()-1)!=']')throw new IllegalArgumentException("Invalid capabilities json");
        String inner=trimmed.substring(1,trimmed.length()-1).trim();
        if(inner.isEmpty())return Set.of();
        Set<String> out=new LinkedHashSet<>();
        // split(...,-1) keeps trailing empties so a trailing/double comma is rejected instead of
        // silently collapsing into a shorter capability set.
        for(String part:inner.split(",",-1)){
            String value=part.trim();
            if(value.length()<2||value.charAt(0)!='"'||value.charAt(value.length()-1)!='"')throw new IllegalArgumentException("Invalid capabilities element");
            String element=value.substring(1,value.length()-1);
            if(element.isEmpty())throw new IllegalArgumentException("Empty capabilities element");
            if(element.indexOf('\\')>=0||element.indexOf('"')>=0)throw new IllegalArgumentException("Invalid capabilities escape");
            out.add(element);
        }
        return out;
    }
}
