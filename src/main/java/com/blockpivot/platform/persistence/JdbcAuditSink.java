package com.blockpivot.platform.persistence;

import com.blockpivot.platform.audit.AuditLog;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

/**
 * Insert-only audit persistence over audit_events. No UPDATE/DELETE paths exist; callers that
 * need the in-memory prototype too can compose both. DB failures propagate (fail-closed) so the
 * request fails rather than silently dropping an audit event.
 */
public final class JdbcAuditSink {
    private static final String SQL = "INSERT INTO audit_events (id, actor_id, site_id, action, subject_type, subject_id, outcome, trace_id, safe_metadata) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)";
    private final DataSource dataSource;
    public JdbcAuditSink(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    public void append(UUID eventId,AuditLog.Entry entry) throws SQLException {
        Objects.requireNonNull(entry);
        if(entry.action()==null||entry.action().isBlank()||entry.outcome()==null||entry.outcome().isBlank()||entry.traceId()==null||entry.traceId().isBlank())throw new IllegalArgumentException("Invalid audit entry");
        UUID actorId=null,siteId=null;
        if(entry.actorId()!=null&&!entry.actorId().isBlank())actorId=parseId(entry.actorId(),"actor");
        if(entry.siteId()!=null&&!entry.siteId().isBlank())siteId=parseId(entry.siteId(),"site");
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement(SQL)){
            statement.setObject(1,eventId==null?UUID.randomUUID():eventId);
            statement.setObject(2,actorId);
            statement.setObject(3,siteId);
            statement.setString(4,entry.action());
            statement.setString(5,entry.subjectType());
            statement.setString(6,entry.subjectId());
            statement.setString(7,entry.outcome());
            statement.setString(8,entry.traceId());
            statement.setString(9,jsonMetadata(entry));
            statement.executeUpdate();
        }
    }
    private static UUID parseId(String value,String label){try{return UUID.fromString(value);}catch(RuntimeException e){throw new IllegalArgumentException("Invalid "+label+" id");}}
    private static String jsonMetadata(AuditLog.Entry entry){
        if(entry.safeMetadata()==null||entry.safeMetadata().isEmpty())return "{}";
        StringBuilder json=new StringBuilder("{");
        boolean first=true;
        for(var item:entry.safeMetadata().entrySet()){
            if(!first)json.append(',');
            first=false;
            json.append(quote(item.getKey())).append(':').append(quote(item.getValue()));
        }
        return json.append('}').toString();
    }
    private static String quote(String value){
        if(value==null)throw new IllegalArgumentException("Invalid audit metadata value");
        StringBuilder out=new StringBuilder("\"");
        for(char c:value.toCharArray()){
            if(c=='"'||c=='\\')out.append('\\').append(c);
            else if(c<0x20)throw new IllegalArgumentException("Invalid audit metadata value");
            else out.append(c);
        }
        return out.append('"').toString();
    }
}
